package com.lingoreader.app.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import androidx.compose.runtime.Immutable
import com.google.gson.JsonObject
import com.lingoreader.app.data.model.AppLanguage
import com.lingoreader.app.data.prefs.SettingsRepository
import com.lingoreader.app.translation.LanguageSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.BreakIterator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.min

enum class PauseTier(val tailMs: Int) {
    CONTINUATION(30),
    SENTENCE(105),
    PARAGRAPH(210)
}

enum class AudiobookSleepMode(val minutes: Int, val label: String) {
    OFF(0, "不开启"),
    END_OF_CHAPTER(-1, "读完本章"),
    MIN_15(15, "15 分钟"),
    MIN_30(30, "30 分钟"),
    MIN_60(60, "60 分钟")
}

@Immutable
data class AudiobookUiState(
    val isActive: Boolean = false,
    val isPanelExpanded: Boolean = false,
    val isPlaying: Boolean = false,
    val isSynthesizing: Boolean = false,
    val bookId: String = "",
    val bookTitle: String = "",
    val bookLanguage: String = "en",
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val sentences: List<String> = emptyList(),
    val currentSentenceIndex: Int = 0,
    val speed: Float = 1.0f,
    val activeEngineBadge: String = "就绪",
    val sleepMode: AudiobookSleepMode = AudiobookSleepMode.OFF,
    val sleepRemainingSec: Int = 0,
    val preloadedAheadCount: Int = 0
) {
    val currentSentenceText: String
        get() = sentences.getOrNull(currentSentenceIndex).orEmpty()
}

private sealed class PreparedAudioSegment {
    data class FileAudio(
        val file: File,
        val applyRuntimeSpeed: Float,
        val applyRuntimePitch: Float,
        val engineBadge: String
    ) : PreparedAudioSegment()
}

private sealed class StreamEvent {
    data class PcmChunk(
        val pcm: SynthesizedPcm,
        val synthesizedOnnxSpeed: Float,
        val engineBadge: String
    ) : StreamEvent()

    data class FileSegment(val segment: PreparedAudioSegment.FileAudio) : StreamEvent()
}

private class SentenceStreamSlot(val index: Int) {
    val events = Channel<StreamEvent>(capacity = Channel.UNLIMITED)
}

/**
 * Fanqie-style zero-jank Novel Audiobook Engine with Single-Producer continuous chunk streaming
 * (6-sentence lookahead), persistent ONNX disk PCM cache, real-time 0.5x..2.5x speed control,
 * and automatic chapter progression.
 */
class NovelAudiobookPlayer(
    context: Context,
    private val settingsRepo: SettingsRepository,
    private val voiceStudio: VoiceStudioManager,
    private val sherpaEngine: SherpaOnnxEngine,
    private val scope: CoroutineScope
) {
    private val appContext = context.applicationContext
    private val ttsCacheDir = File(appContext.cacheDir, "novel_tts_cache").apply { mkdirs() }

    private val _state = MutableStateFlow(AudiobookUiState())
    val state: StateFlow<AudiobookUiState> = _state.asStateFlow()

    // Invoked on Main thread when ReaderScreen is active and current chapter finishes reading
    @Volatile
    var onRequestNextChapter: (() -> Unit)? = null

    // Invoked in background when user left ReaderScreen and audiobook finishes current chapter
    @Volatile
    var onBackgroundNextChapter: (suspend (bookId: String, nextChapterIndex: Int) -> Unit)? = null

    private var playLoopJob: Job? = null
    private var synthProducerJob: Job? = null
    private var turboPreloadJob: Job? = null
    private var idlePreloadJob: Job? = null
    private var sleepTimerJob: Job? = null

    private var nextChapterSentences: List<String> = emptyList()
    private val streamSlots = ConcurrentHashMap<Int, SentenceStreamSlot>()
    private val inFlightPreloads = ConcurrentHashMap<String, CompletableDeferred<SynthesizedPcm?>>()
    private val playbackGeneration = AtomicLong(0L)
    private val preloadGeneration = AtomicLong(0L)
    private val primarySynthDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "naidu-tts-primary").apply { priority = Thread.NORM_PRIORITY + 2 }
    }.asCoroutineDispatcher()
    private val preloadSynthDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "naidu-tts-preload").apply { priority = Thread.NORM_PRIORITY + 1 }
    }.asCoroutineDispatcher()
    private val playerLock = Any()
    private var sentencePauseTiers: List<PauseTier> = emptyList()
    private var activeAudioTrack: AudioTrack? = null
    private var activeTrackSampleRate: Int = 0
    private var activeTrackPlaybackSpeed: Float = 1.0f
    private var totalFramesWrittenToTrack: Long = 0L
    @Volatile
    private var trackNeedsWarmup: Boolean = true
    @Volatile
    private var lastPlayedOnnxSpeed: Float = 1.0f
    private var activeMediaPlayer: MediaPlayer? = null
    private var warmupJob: Job? = null

    @Volatile
    private var stopActiveOutput = false

    private var sysTts: TextToSpeech? = null
    @Volatile
    private var sysTtsReady = false
    private val utteranceWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    init {
        sysTts = TextToSpeech(appContext) { status ->
            sysTtsReady = (status == TextToSpeech.SUCCESS)
            if (sysTtsReady) {
                sysTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        utteranceId?.let { utteranceWaiters.remove(it)?.complete(true) }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        utteranceId?.let { utteranceWaiters.remove(it)?.complete(false) }
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        utteranceId?.let { utteranceWaiters.remove(it)?.complete(false) }
                    }
                })
            }
        }
        scope.launch {
            settingsRepo.settingsFlow.collect { s ->
                _state.update { it.copy(speed = s.audiobookSpeed) }
            }
        }
        scope.launch(Dispatchers.IO) {
            ttsCacheDir.listFiles()?.forEach { f ->
                if (f.isFile && (f.name.startsWith("pcm_") && (f.name.endsWith(".bin") || f.name.endsWith(".tmp")))) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    fun startOrLoadChapter(
        bookId: String,
        bookTitle: String,
        bookLanguage: String,
        chapterIndex: Int,
        chapterTitle: String,
        chapterHtml: String,
        startSentenceIndex: Int = 0,
        autoPlay: Boolean = true,
        expandPanel: Boolean = true,
        nextChapterHtml: String? = null
    ) {
        val segments = extractChapterSegments(chapterHtml)
        if (segments.isEmpty()) return

        cancelIdlePreload()
        stopPlaybackInternal(keepBackgroundPreload = false)

        val sentences = segments.map { it.text }
        sentencePauseTiers = segments.map { it.pauseTier }
        nextChapterSentences = if (!nextChapterHtml.isNullOrBlank()) {
            extractChapterSentences(nextChapterHtml)
        } else {
            emptyList()
        }
        val clampedIdx = startSentenceIndex.coerceIn(0, sentences.lastIndex)
        val curSpeed = settingsRepo.settingsFlow.value.audiobookSpeed
        val safeLang = bookLanguage.ifBlank { "en" }
        _state.update {
            it.copy(
                isActive = true,
                isPanelExpanded = expandPanel,
                isPlaying = autoPlay,
                isSynthesizing = autoPlay,
                bookId = bookId,
                bookTitle = bookTitle,
                bookLanguage = safeLang,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                sentences = sentences,
                currentSentenceIndex = clampedIdx,
                speed = curSpeed,
                preloadedAheadCount = countCachedAhead(clampedIdx, sentences, safeLang)
            )
        }

        if (autoPlay) {
            launchPlaybackFrom(clampedIdx)
        } else {
            launchTurboPreloader(clampedIdx)
        }
    }

    fun setPanelExpanded(expanded: Boolean) {
        _state.update { it.copy(isPanelExpanded = expanded) }
    }

    fun togglePlayPause() {
        val cur = _state.value
        if (!cur.isActive || cur.sentences.isEmpty()) return
        if (cur.isPlaying) {
            pause()
        } else {
            resume()
        }
    }

    fun pause() {
        stopPlaybackInternal(keepBackgroundPreload = true)
        val curIdx = _state.value.currentSentenceIndex
        _state.update { it.copy(isPlaying = false, isSynthesizing = false) }
        if (turboPreloadJob?.isActive != true) {
            launchTurboPreloader(curIdx)
        }
    }

    fun resume() {
        val cur = _state.value
        if (!cur.isActive || cur.sentences.isEmpty()) return
        if (cur.isPlaying) return
        _state.update { it.copy(isPlaying = true) }
        launchPlaybackFrom(cur.currentSentenceIndex)
    }

    fun seekToSentence(index: Int) {
        val cur = _state.value
        if (!cur.isActive || cur.sentences.isEmpty()) return
        val target = index.coerceIn(0, cur.sentences.lastIndex)
        val wasPlaying = cur.isPlaying
        stopPlaybackInternal(keepBackgroundPreload = false)
        _state.update {
            it.copy(
                currentSentenceIndex = target,
                isPlaying = wasPlaying,
                preloadedAheadCount = countCachedAhead(target, cur.sentences, cur.bookLanguage)
            )
        }
        if (wasPlaying) {
            launchPlaybackFrom(target)
        } else {
            launchTurboPreloader(target)
        }
    }

    fun skipPrevSentence() {
        seekToSentence(_state.value.currentSentenceIndex - 1)
    }

    fun skipNextSentence() {
        seekToSentence(_state.value.currentSentenceIndex + 1)
    }

    fun setSpeed(newSpeed: Float) {
        val prevSpeed = _state.value.speed
        val clamped = newSpeed.coerceIn(0.5f, 2.5f)
        _state.update { it.copy(speed = clamped) }
        scope.launch { settingsRepo.updateAudiobookSpeed(clamped) }

        val targetTrackSpeed = computeEffectiveTrackSpeed(clamped, lastPlayedOnnxSpeed)
        // Live-update active AudioTrack Sonic speed & MediaPlayer speed immediately without clearing buffered slots!
        synchronized(playerLock) {
            activeAudioTrack?.let { at ->
                applyAudioTrackSpeed(at, targetTrackSpeed)
            }
            activeMediaPlayer?.let { mp ->
                runCatching {
                    if (mp.isPlaying) {
                        val curVoice = voiceStudio.findVoiceById(settingsRepo.settingsFlow.value.activeVoiceId)
                        mp.playbackParams = mp.playbackParams
                            .setSpeed(clamped)
                            .setPitch(curVoice.pitchMultiplier.coerceIn(0.75f, 1.3f))
                    }
                }
            }
        }
        val onnxSpeedChanged = abs(
            SherpaOnnxEngine.computeSynthesisSpeed(prevSpeed) -
                SherpaOnnxEngine.computeSynthesisSpeed(clamped)
        ) > 0.01f
        if (onnxSpeedChanged && _state.value.isActive) {
            val cur = _state.value
            val nextPreloadIdx = cur.currentSentenceIndex + if (cur.isPlaying) 1 else 0
            launchTurboPreloader(nextPreloadIdx)
            _state.update {
                it.copy(preloadedAheadCount = countCachedAhead(cur.currentSentenceIndex, cur.sentences, cur.bookLanguage))
            }
        }
    }

    fun onVoiceOrModelChanged() {
        cancelIdlePreload()
        val cur = _state.value
        val wasPlaying = cur.isActive && cur.isPlaying
        stopPlaybackInternal(keepBackgroundPreload = false)
        if (wasPlaying) {
            _state.update { it.copy(isPlaying = true) }
            launchPlaybackFrom(cur.currentSentenceIndex)
        } else if (cur.isActive) {
            launchTurboPreloader(cur.currentSentenceIndex)
        }
    }

    fun setSleepTimer(mode: AudiobookSleepMode) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        if (mode == AudiobookSleepMode.OFF || mode == AudiobookSleepMode.END_OF_CHAPTER) {
            _state.update { it.copy(sleepMode = mode, sleepRemainingSec = 0) }
            return
        }
        val totalSec = mode.minutes * 60
        _state.update { it.copy(sleepMode = mode, sleepRemainingSec = totalSec) }
        sleepTimerJob = scope.launch {
            var rem = totalSec
            while (rem > 0 && isActive) {
                delay(1000L)
                if (_state.value.isPlaying) {
                    rem--
                    _state.update { it.copy(sleepRemainingSec = rem) }
                }
            }
            if (rem <= 0) {
                pause()
                _state.update { it.copy(sleepMode = AudiobookSleepMode.OFF, sleepRemainingSec = 0) }
            }
        }
    }

    fun exitAudiobook() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        cancelIdlePreload()
        stopPlaybackInternal(keepBackgroundPreload = false)
        nextChapterSentences = emptyList()
        _state.value = AudiobookUiState(speed = settingsRepo.settingsFlow.value.audiobookSpeed)
        scope.launch(preloadSynthDispatcher) {
            sherpaEngine.releasePreloadSession()
        }
    }

    fun cancelIdlePreload() {
        val wasRunning = idlePreloadJob?.isActive == true
        idlePreloadJob?.cancel()
        idlePreloadJob = null
        if (wasRunning && !_state.value.isActive) {
            preloadGeneration.incrementAndGet()
            sherpaEngine.requestAbortPreloadSynthesis()
        }
    }

    /**
     * Speculatively pre-synthesizes up to 24 sentences starting from the visible page while the user
     * is silently reading BEFORE tapping Play — so first tap is instant!
     */
    fun scheduleIdlePagePreload(
        bookLanguage: String,
        chapterHtml: String,
        nextChapterHtml: String?,
        startSentenceIndex: Int
    ) {
        if (_state.value.isActive) return
        val settings = settingsRepo.settingsFlow.value
        if (settings.remoteCloneEnabled && settings.remoteCloneApiUrl.isNotBlank()) return
        if (settings.activeOnnxModelId == VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID) return

        cancelIdlePreload()
        val lang = bookLanguage.ifBlank { "en" }
        idlePreloadJob = scope.launch(preloadSynthDispatcher) {
            delay(650L)
            if (!isActive || _state.value.isActive) return@launch

            val installed = ensureActiveOnnxInstalled() ?: return@launch
            val voice = voiceStudio.findVoiceById(settings.activeVoiceId)
            val modelDir = voiceStudio.resolveModelDirForVoice(installed, voice)
            if (sherpaEngine.supportsDualWorker) {
                sherpaEngine.warmUpPreloadWorker(modelDir)
            } else {
                sherpaEngine.warmUp(modelDir)
            }
            if (!isActive || _state.value.isActive) return@launch

            val curSents = extractChapterSentences(chapterHtml)
            val nextSents = if (!nextChapterHtml.isNullOrBlank()) {
                extractChapterSentences(nextChapterHtml).take(20)
            } else {
                emptyList()
            }
            val safeStart = startSentenceIndex.coerceIn(0, (curSents.size - 1).coerceAtLeast(0))
            val targets = ArrayList<String>(24)
            for (i in safeStart until curSents.size) {
                if (targets.size >= 24) break
                targets.add(curSents[i])
            }
            for (s in nextSents) {
                if (targets.size >= 24) break
                targets.add(s)
            }

            val pGen = preloadGeneration.incrementAndGet()
            for (text in targets) {
                if (!isActive || _state.value.isActive || preloadGeneration.get() != pGen) break
                preloadSingleSentenceToDiskCache(text, lang) {
                    isActive && !_state.value.isActive && preloadGeneration.get() == pGen
                }
            }
        }
    }

    /**
     * Background pre-warm triggered after ReaderScreen finishes initial render so tapping Play is near-instant.
     */
    fun warmUpEngineInBackground() {
        val settings = settingsRepo.settingsFlow.value
        if (settings.activeOnnxModelId == VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID) return
        if (warmupJob?.isActive == true) return
        warmupJob = scope.launch(primarySynthDispatcher) {
            val installed = ensureActiveOnnxInstalled()
            if (installed != null) {
                val voice = voiceStudio.findVoiceById(settings.activeVoiceId)
                val modelDir = voiceStudio.resolveModelDirForVoice(installed, voice)
                sherpaEngine.warmUp(modelDir)
                if (sherpaEngine.supportsDualWorker) {
                    scope.launch(preloadSynthDispatcher) {
                        sherpaEngine.warmUpPreloadWorker(modelDir)
                    }
                }
            }
        }
    }

    /**
     * Quick standalone preview in Voice Studio Screen using the same chunk-streaming + cache path.
     */
    fun previewVoiceSample(sampleText: String, langCode: String = "zh") {
        cancelIdlePreload()
        stopPlaybackInternal(keepBackgroundPreload = false)
        val genId = playbackGeneration.incrementAndGet()
        stopActiveOutput = false
        val slot = SentenceStreamSlot(-1)
        synthProducerJob = scope.launch(primarySynthDispatcher) {
            try {
                produceSentenceIntoSlot(sampleText, langCode, slot, genId)
            } finally {
                slot.events.close()
            }
        }
        playLoopJob = scope.launch(Dispatchers.IO) {
            consumeSentenceSlotBlocking(slot, PauseTier.SENTENCE, genId, isPreview = true)
            if (!stopActiveOutput && playbackGeneration.get() == genId) {
                delay(180L)
            }
            releaseAudioTrackOnly()
        }
    }

    private fun releaseAudioTrackOnly() {
        synchronized(playerLock) {
            activeAudioTrack?.let { at ->
                runCatching {
                    at.pause()
                    at.flush()
                    at.release()
                }
            }
            activeAudioTrack = null
            activeTrackSampleRate = 0
            totalFramesWrittenToTrack = 0L
            trackNeedsWarmup = true
        }
    }

    private fun clearStreamSlots() {
        val snapshot = streamSlots.values.toList()
        streamSlots.clear()
        snapshot.forEach { slot ->
            runCatching { slot.events.close() }
        }
    }

    private fun stopPlaybackInternal(keepBackgroundPreload: Boolean = false) {
        playbackGeneration.incrementAndGet()
        stopActiveOutput = true
        if (!keepBackgroundPreload) {
            preloadGeneration.incrementAndGet()
            sherpaEngine.requestAbortCurrentSynthesis()
            turboPreloadJob?.cancel()
            turboPreloadJob = null
            inFlightPreloads.values.forEach { it.complete(null) }
            inFlightPreloads.clear()
        } else {
            sherpaEngine.requestAbortPrimarySynthesis()
        }
        playLoopJob?.cancel()
        playLoopJob = null
        synthProducerJob?.cancel()
        synthProducerJob = null
        clearStreamSlots()
        synchronized(playerLock) {
            activeAudioTrack?.let { at ->
                runCatching {
                    at.pause()
                    at.flush()
                    at.release()
                }
            }
            activeAudioTrack = null
            activeTrackSampleRate = 0
            totalFramesWrittenToTrack = 0L
            trackNeedsWarmup = true
            activeMediaPlayer?.let { mp ->
                runCatching {
                    if (mp.isPlaying) mp.stop()
                    mp.release()
                }
            }
            activeMediaPlayer = null
        }
        sysTts?.stop()
    }

    private fun launchTurboPreloader(fromIndex: Int) {
        turboPreloadJob?.cancel()
        sherpaEngine.requestAbortPreloadSynthesis()
        val pGen = preloadGeneration.incrementAndGet()
        val sentences = _state.value.sentences
        val nextChSents = nextChapterSentences
        val bookLang = _state.value.bookLanguage
        if (sentences.isEmpty() && nextChSents.isEmpty()) return

        turboPreloadJob = scope.launch(preloadSynthDispatcher) {
            val settings = settingsRepo.settingsFlow.value
            if (settings.remoteCloneEnabled && settings.remoteCloneApiUrl.isNotBlank()) return@launch
            if (settings.activeOnnxModelId == VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID) return@launch

            val installed = ensureActiveOnnxInstalled() ?: return@launch
            val voice = voiceStudio.findVoiceById(settings.activeVoiceId)
            val modelDir = voiceStudio.resolveModelDirForVoice(installed, voice)
            if (sherpaEngine.supportsDualWorker) {
                sherpaEngine.warmUpPreloadWorker(modelDir)
            }

            // First preload every remaining sentence in current chapter
            for (idx in buildPreloadIndexOrder(fromIndex, sentences.size)) {
                if (!isActive || !_state.value.isActive || preloadGeneration.get() != pGen) break
                val ok = preloadSingleSentenceToDiskCache(sentences[idx], bookLang) {
                    isActive && _state.value.isActive && preloadGeneration.get() == pGen
                }
                if (ok) {
                    _state.update { cur ->
                        cur.copy(preloadedAheadCount = countCachedAhead(cur.currentSentenceIndex, cur.sentences, cur.bookLanguage))
                    }
                }
            }

            // Then pre-synthesize up to 20 sentences of the next chapter for seamless transitions
            for (nextText in nextChSents.take(20)) {
                if (!isActive || !_state.value.isActive || preloadGeneration.get() != pGen) break
                preloadSingleSentenceToDiskCache(nextText, bookLang) {
                    isActive && _state.value.isActive && preloadGeneration.get() == pGen
                }
            }
        }
    }

    private fun launchPlaybackFrom(startIndex: Int) {
        cancelIdlePreload()
        playLoopJob?.cancel()
        synthProducerJob?.cancel()
        clearStreamSlots()
        stopActiveOutput = false
        val genId = playbackGeneration.incrementAndGet()

        val sentences = _state.value.sentences
        val bookLang = _state.value.bookLanguage

        // Single Primary Producer: continuously streams chunks up to 12 sentences ahead on dedicated high-priority thread!
        synthProducerJob = scope.launch(primarySynthDispatcher) {
            var prodIdx = startIndex
            while (isActive && !stopActiveOutput && prodIdx in sentences.indices && playbackGeneration.get() == genId) {
                while (
                    isActive &&
                    !stopActiveOutput &&
                    playbackGeneration.get() == genId &&
                    (prodIdx - _state.value.currentSentenceIndex) > LOOKAHEAD_SENTENCES
                ) {
                    delay(50L)
                }
                if (!isActive || stopActiveOutput || playbackGeneration.get() != genId) break

                val curIdx = _state.value.currentSentenceIndex
                streamSlots.keys.filter { it < curIdx - 1 }.forEach { oldKey ->
                    streamSlots.remove(oldKey)?.let { oldSlot ->
                        runCatching { oldSlot.events.close() }
                    }
                }

                val slot = streamSlots.computeIfAbsent(prodIdx) { SentenceStreamSlot(prodIdx) }
                try {
                    produceSentenceIntoSlot(sentences[prodIdx], bookLang, slot, genId)
                } finally {
                    slot.events.close()
                }
                prodIdx++
            }
        }

        // Launch parallel Turbo Preloader if not already running ahead for this chapter
        if (turboPreloadJob?.isActive != true) {
            launchTurboPreloader(startIndex + 1)
        }

        // Single Consumer: reads immediately from slot channels and feeds AudioTrack continuously
        playLoopJob = scope.launch(Dispatchers.IO) {
            var idx = startIndex
            while (
                isActive &&
                _state.value.isPlaying &&
                !stopActiveOutput &&
                idx in sentences.indices &&
                playbackGeneration.get() == genId
            ) {
                _state.update {
                    it.copy(
                        currentSentenceIndex = idx,
                        preloadedAheadCount = countCachedAhead(idx, sentences, bookLang)
                    )
                }
                val pauseTier = sentencePauseTiers.getOrElse(idx) { PauseTier.SENTENCE }
                val slot = streamSlots.computeIfAbsent(idx) { SentenceStreamSlot(idx) }

                consumeSentenceSlotBlocking(slot, pauseTier, genId, isPreview = false)

                _state.update { it.copy(isSynthesizing = false) }
                streamSlots.remove(idx)?.let { finished ->
                    runCatching { finished.events.close() }
                }

                if (!isActive || !_state.value.isPlaying || stopActiveOutput || playbackGeneration.get() != genId) {
                    break
                }
                idx++
            }

            // Reached end of chapter naturally!
            if (isActive && _state.value.isPlaying && !stopActiveOutput && idx >= sentences.size && playbackGeneration.get() == genId) {
                if (_state.value.sleepMode == AudiobookSleepMode.END_OF_CHAPTER) {
                    withContext(Dispatchers.Main) {
                        pause()
                        _state.update { it.copy(sleepMode = AudiobookSleepMode.OFF) }
                    }
                } else {
                    val readerCallback = onRequestNextChapter
                    if (readerCallback != null) {
                        withContext(Dispatchers.Main) {
                            readerCallback.invoke()
                        }
                    } else {
                        val curBookId = _state.value.bookId
                        val nextIdx = _state.value.chapterIndex + 1
                        scope.launch(Dispatchers.IO) {
                            onBackgroundNextChapter?.invoke(curBookId, nextIdx)
                        }
                    }
                }
            }
        }
    }

    private fun isAudioTrackNearEmpty(sr: Int): Boolean {
        return synchronized(playerLock) {
            val track = activeAudioTrack ?: return@synchronized false
            if (track.state != AudioTrack.STATE_INITIALIZED || track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                return@synchronized false
            }
            val curHead = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }
                .getOrDefault(totalFramesWrittenToTrack)
            (totalFramesWrittenToTrack - curHead) < (sr / 10L)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun consumeSentenceSlotBlocking(
        slot: SentenceStreamSlot,
        pauseTier: PauseTier,
        genId: Long,
        isPreview: Boolean
    ) {
        if (!isPreview && slot.events.isEmpty) {
            _state.update { it.copy(isSynthesizing = true) }
        }

        var track: AudioTrack? = null
        var sr = 24000
        var speechStartFrame = 0L
        var totalSpeechFrames = 0L
        var emittedPcm = false
        var chunkOnnxSpeed = 1.0f
        val chunkShorts = 2048
        val shouldPrebuffer = !isPreview && (
            trackNeedsWarmup ||
                (slot.events.isEmpty && isAudioTrackNearEmpty(activeTrackSampleRate.coerceAtLeast(24000)))
            )
        var prebuffer: ArrayList<StreamEvent.PcmChunk>? = if (shouldPrebuffer) ArrayList(3) else null
        var bufferedSamples = 0

        fun flushPcmChunk(ev: StreamEvent.PcmChunk) {
            chunkOnnxSpeed = ev.synthesizedOnnxSpeed
            lastPlayedOnnxSpeed = chunkOnnxSpeed
            if (!emittedPcm) {
                emittedPcm = true
                if (!isPreview) {
                    _state.update { it.copy(isSynthesizing = false, activeEngineBadge = ev.engineBadge) }
                }
                sr = ev.pcm.sampleRate.coerceIn(8000, 48000)
                val created = getOrCreateAudioTrack(sr) ?: return
                track = created
                val trackSpeed = computeEffectiveTrackSpeed(
                    settingsRepo.settingsFlow.value.audiobookSpeed,
                    chunkOnnxSpeed
                )
                if (created.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    created.play()
                    trackNeedsWarmup = true
                }
                applyAudioTrackSpeed(created, trackSpeed)
                writeTrackWarmupIfNeeded(created, sr)
                speechStartFrame = synchronized(playerLock) { totalFramesWrittenToTrack }
            } else {
                track?.let { t ->
                    val liveSpeed = computeEffectiveTrackSpeed(
                        settingsRepo.settingsFlow.value.audiobookSpeed,
                        chunkOnnxSpeed
                    )
                    applyAudioTrackSpeed(t, liveSpeed)
                }
            }
            val t = track ?: return
            totalSpeechFrames += writeShortsToTrack(t, ev.pcm.samples, chunkShorts).toLong()
        }

        for (ev in slot.events) {
            if (stopActiveOutput || playbackGeneration.get() != genId) break
            when (ev) {
                is StreamEvent.PcmChunk -> {
                    val buf = prebuffer
                    if (buf != null) {
                        buf.add(ev)
                        bufferedSamples += ev.pcm.samples.size
                        if (shouldFlushPrebuffer(buf.size, bufferedSamples, ev.pcm.sampleRate)) {
                            buf.forEach { item ->
                                if (!stopActiveOutput && playbackGeneration.get() == genId) flushPcmChunk(item)
                            }
                            buf.clear()
                            prebuffer = null
                        }
                    } else {
                        flushPcmChunk(ev)
                    }
                }

                is StreamEvent.FileSegment -> {
                    prebuffer?.let { buf ->
                        if (buf.isNotEmpty()) {
                            buf.forEach { item ->
                                if (!stopActiveOutput && playbackGeneration.get() == genId) flushPcmChunk(item)
                            }
                            buf.clear()
                        }
                        prebuffer = null
                    }
                    if (!isPreview) {
                        _state.update { it.copy(isSynthesizing = false, activeEngineBadge = ev.segment.engineBadge) }
                    }
                    playAudioFileBlocking(
                        file = ev.segment.file,
                        speed = ev.segment.applyRuntimeSpeed,
                        pitch = ev.segment.applyRuntimePitch
                    )
                }
            }
        }

        prebuffer?.let { buf ->
            if (buf.isNotEmpty() && !stopActiveOutput && playbackGeneration.get() == genId) {
                buf.forEach { item ->
                    if (!stopActiveOutput && playbackGeneration.get() == genId) flushPcmChunk(item)
                }
            }
            buf.clear()
            prebuffer = null
        }

        val t = track
        if (emittedPcm && t != null && !stopActiveOutput && playbackGeneration.get() == genId && totalSpeechFrames > 0L) {
            val curSpeed = computeEffectiveTrackSpeed(
                settingsRepo.settingsFlow.value.audiobookSpeed,
                chunkOnnxSpeed
            )
            applyAudioTrackSpeed(t, curSpeed)
            appendPauseAndWaitDrain(
                track = t,
                sr = sr,
                trackSpeed = curSpeed,
                speechEndFrame = speechStartFrame + totalSpeechFrames,
                totalSpeechFrames = totalSpeechFrames,
                pauseTier = pauseTier,
                chunkShorts = chunkShorts
            )
        }
        if (!isPreview) {
            _state.update { it.copy(isSynthesizing = false) }
        }
    }

    private fun resolveSentenceLang(clean: String, bookLangCode: String): AppLanguage {
        return if (bookLangCode.isBlank() || bookLangCode == "auto") {
            LanguageSupport.detectLanguage(clean, AppLanguage.ZH)
        } else {
            val pref = AppLanguage.fromCode(bookLangCode)
            val auto = LanguageSupport.detectLanguage(clean, pref)
            if (auto in listOf(AppLanguage.ZH, AppLanguage.JA, AppLanguage.KO, AppLanguage.RU)) auto else pref
        }
    }

    /**
     * 4-Stage Resilient Synthesis Producer:
     * 1. Remote High-Fidelity Zero-Shot Cloning (CosyVoice2 / GPT-SoVITS / OpenAI Speech)
     * 2. On-Device Sherpa-ONNX with Disk PCM Cache + Instant Chunk Streaming
     * 2.5 Explicit System Zero-Latency Engine (`SYSTEM_LIGHT_ENGINE_ID`) -> direct offline System TTS (0 HTTP wait)
     * 3. Cached Multi-Language Neural Cloud Voice + Cloned Timbre Pitch Adaptation
     * 4. Offline Android System TextToSpeech Fallback
     */
    private suspend fun produceSentenceIntoSlot(
        sentence: String,
        bookLangCode: String,
        slot: SentenceStreamSlot,
        genId: Long
    ) {
        val clean = sentence.trim()
        if (clean.isEmpty() || stopActiveOutput || playbackGeneration.get() != genId) return

        val settings = settingsRepo.settingsFlow.value
        val voice = voiceStudio.findVoiceById(settings.activeVoiceId)
        val speed = settings.audiobookSpeed.coerceIn(0.5f, 2.5f)
        val detectedLang = resolveSentenceLang(clean, bookLangCode)

        // Stage 1: Remote High-Fidelity Zero-Shot Voice Cloning
        if (settings.remoteCloneEnabled && settings.remoteCloneApiUrl.isNotBlank()) {
            synthesizeViaRemoteCloneApi(
                text = clean,
                lang = detectedLang,
                voice = voice,
                speed = speed,
                apiUrl = settings.remoteCloneApiUrl,
                apiKey = settings.remoteCloneApiKey,
                model = settings.remoteCloneModel
            )?.let { file ->
                slot.events.trySend(
                    StreamEvent.FileSegment(
                        PreparedAudioSegment.FileAudio(
                            file = file,
                            applyRuntimeSpeed = 1.0f,
                            applyRuntimePitch = 1.0f,
                            engineBadge = "远端零样本克隆"
                        )
                    )
                )
                return
            }
        }

        // Stage 2: Local On-Device Sherpa-ONNX with Disk PCM Cache + In-Flight Dedup + Chunk Streaming
        if (settings.activeOnnxModelId != VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID) {
            val installedOnnx = ensureActiveOnnxInstalled()
            val containsCjk = clean.any { it.code in 0x4E00..0x9FFF }
            val skipBundledForForeignText = installedOnnx?.isBundled == true &&
                detectedLang != AppLanguage.ZH && !containsCjk

            if (installedOnnx != null && !skipBundledForForeignText) {
                val refWav = voice.wavPath.takeIf { it.isNotBlank() }?.let { File(it) }
                val normalizedForOnnx = normalizeTextForTts(clean)
                if (normalizedForOnnx.any { it.isLetterOrDigit() }) {
                    val onnxSpeed = SherpaOnnxEngine.computeSynthesisSpeed(speed)
                    val shortVoice = voice.name.substringBefore(" ·")
                    val badge = when {
                        installedOnnx.supportsZeroShotCloning && refWav?.exists() == true ->
                            "离线真克隆 · $shortVoice"
                        installedOnnx.isBundled ->
                            "极速 AI · $shortVoice"
                        else ->
                            "极速 ONNX · ${installedOnnx.name.take(10)}"
                    }

                    val cacheKey = computeCacheKeyForOnnx(installedOnnx.id, voice.id, onnxSpeed, normalizedForOnnx)
                    val cacheFile = File(ttsCacheDir, "pcm2_$cacheKey.bin")

                    // Step A: Disk PCM Cache Hit (< 2ms)
                    val cachedPcm = if (cacheFile.exists() && cacheFile.length() >= 6L) {
                        runCatching { decodePcmCacheBytes(cacheFile.readBytes()) }.getOrNull()
                    } else null
                    if (cachedPcm != null) {
                        slot.events.trySend(
                            StreamEvent.PcmChunk(
                                pcm = cachedPcm,
                                synthesizedOnnxSpeed = onnxSpeed,
                                engineBadge = badge
                            )
                        )
                        return
                    }

                    // Step B: In-Flight Preload Deduplication (avoid duplicate synthesis when Worker 1 is already busy on it)
                    val inflight = inFlightPreloads[cacheKey]
                    if (inflight != null) {
                        val inflightPcm = runCatching { inflight.await() }.getOrNull()
                        if (stopActiveOutput || playbackGeneration.get() != genId) return
                        if (inflightPcm != null && inflightPcm.samples.isNotEmpty()) {
                            slot.events.trySend(
                                StreamEvent.PcmChunk(
                                    pcm = inflightPcm,
                                    synthesizedOnnxSpeed = onnxSpeed,
                                    engineBadge = badge
                                )
                            )
                            return
                        }
                    }

                    // Step C: Stream on Primary Worker and persist to disk cache
                    val collectedChunks = ArrayList<SynthesizedPcm>(6)
                    var emittedAny = false
                    val resolvedModelDir = voiceStudio.resolveModelDirForVoice(installedOnnx, voice)
                    val completedCleanly = sherpaEngine.synthesizeStreaming(
                        modelDir = resolvedModelDir,
                        text = normalizedForOnnx,
                        speed = speed,
                        speakerId = voice.kokoroSpeakerId,
                        voiceProfile = voice,
                        detectedLangCode = detectedLang.code,
                        referenceWavFile = refWav,
                        referencePromptText = voice.promptText
                    ) { chunk ->
                        if (stopActiveOutput || playbackGeneration.get() != genId) {
                            false
                        } else {
                            emittedAny = true
                            collectedChunks.add(chunk)
                            slot.events.trySend(
                                StreamEvent.PcmChunk(
                                    pcm = chunk,
                                    synthesizedOnnxSpeed = onnxSpeed,
                                    engineBadge = badge
                                )
                            ).isSuccess
                        }
                    }

                    if (completedCleanly && !stopActiveOutput && playbackGeneration.get() == genId && collectedChunks.isNotEmpty()) {
                        val totalSamples = collectedChunks.sumOf { it.samples.size }
                        if (totalSamples > 0) {
                            val merged = ShortArray(totalSamples)
                            var off = 0
                            for (c in collectedChunks) {
                                c.samples.copyInto(merged, off)
                                off += c.samples.size
                            }
                            val sr = collectedChunks.first().sampleRate
                            runCatching {
                                val tmp = File(ttsCacheDir, "pcm2_$cacheKey.tmp")
                                tmp.writeBytes(encodePcmCacheBytes(SynthesizedPcm(merged, sr)))
                                tmp.renameTo(cacheFile)
                                pruneTtsCache()
                            }
                        }
                    }
                    if (emittedAny) return
                }
            }
        } else {
            // Stage 2.5: Explicit System Zero-Latency Mode -> bypass cloud HTTP completely!
            synthesizeViaOfflineSystemTts(clean, detectedLang)?.let { wav ->
                slot.events.trySend(
                    StreamEvent.FileSegment(
                        PreparedAudioSegment.FileAudio(
                            file = wav,
                            applyRuntimeSpeed = speed,
                            applyRuntimePitch = voice.pitchMultiplier,
                            engineBadge = "系统零延迟语音"
                        )
                    )
                )
            }
            return
        }

        // Stage 3: Instant Out-of-the-Box Neural Stream + Cloned Acoustic Pitch/Timbre Adaptation
        downloadCachedNeuralMp3(clean, detectedLang)?.let { mp3 ->
            val badge = if (!voice.isBuiltIn) "声纹韵律适配 · ${voice.name}" else "多语自然原声"
            slot.events.trySend(
                StreamEvent.FileSegment(
                    PreparedAudioSegment.FileAudio(
                        file = mp3,
                        applyRuntimeSpeed = speed,
                        applyRuntimePitch = voice.pitchMultiplier,
                        engineBadge = badge
                    )
                )
            )
            return
        }

        // Stage 4: 100% Offline Android System TextToSpeech -> WAV File
        synthesizeViaOfflineSystemTts(clean, detectedLang)?.let { wav ->
            slot.events.trySend(
                StreamEvent.FileSegment(
                    PreparedAudioSegment.FileAudio(
                        file = wav,
                        applyRuntimeSpeed = speed,
                        applyRuntimePitch = voice.pitchMultiplier,
                        engineBadge = "离线系统引擎"
                    )
                )
            )
        }
    }

    private fun getOrCreateAudioTrack(sampleRate: Int): AudioTrack? {
        synchronized(playerLock) {
            val existing = activeAudioTrack
            if (existing != null && activeTrackSampleRate == sampleRate &&
                existing.state == AudioTrack.STATE_INITIALIZED
            ) {
                return existing
            }
            existing?.let { at ->
                runCatching {
                    at.pause()
                    at.flush()
                    at.release()
                }
            }
            activeAudioTrack = null
            activeTrackSampleRate = 0
            totalFramesWrittenToTrack = 0L
            trackNeedsWarmup = true

            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val bufBytes = maxOf(minBuf * 4, sampleRate * 2 * 2)

            val created = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return null

            activeAudioTrack = created
            activeTrackSampleRate = sampleRate
            activeTrackPlaybackSpeed = 1.0f
            totalFramesWrittenToTrack = 0L
            trackNeedsWarmup = true
            return created
        }
    }

    private fun applyAudioTrackSpeed(track: AudioTrack, trackSpeed: Float) {
        val safeSpeed = trackSpeed.coerceIn(0.5f, 2.25f)
        if (abs(activeTrackPlaybackSpeed - safeSpeed) < 0.01f) return
        runCatching {
            track.playbackParams = track.playbackParams.setSpeed(safeSpeed).setPitch(1.0f)
            activeTrackPlaybackSpeed = safeSpeed
        }
    }

    private fun writeTrackWarmupIfNeeded(track: AudioTrack, sr: Int) {
        val needWarm = synchronized(playerLock) {
            val w = trackNeedsWarmup
            trackNeedsWarmup = false
            w
        }
        if (needWarm && !stopActiveOutput) {
            val warmFrames = (sr * 35 / 1000).coerceAtLeast(256)
            val warmBuf = ShortArray(warmFrames)
            val w = track.write(warmBuf, 0, warmFrames)
            if (w > 0) {
                synchronized(playerLock) { totalFramesWrittenToTrack += w.toLong() }
            }
        }
    }

    private fun writeShortsToTrack(track: AudioTrack, samples: ShortArray, chunkShorts: Int): Int {
        var offset = 0
        while (offset < samples.size && !stopActiveOutput) {
            val toWrite = min(chunkShorts, samples.size - offset)
            val written = track.write(samples, offset, toWrite)
            if (written <= 0) break
            offset += written
            synchronized(playerLock) { totalFramesWrittenToTrack += written.toLong() }
        }
        return offset
    }

    private fun appendPauseAndWaitDrain(
        track: AudioTrack,
        sr: Int,
        trackSpeed: Float,
        speechEndFrame: Long,
        totalSpeechFrames: Long,
        pauseTier: PauseTier,
        chunkShorts: Int
    ) {
        val padFrames = (sr * pauseTier.tailMs / 1000.0 * trackSpeed.toDouble()).toInt().coerceAtLeast(sr * 30 / 1000)
        val silencePad = ShortArray(padFrames)
        var padOff = 0
        while (padOff < padFrames && !stopActiveOutput) {
            val n = min(chunkShorts, padFrames - padOff)
            val w = track.write(silencePad, padOff, n)
            if (w <= 0) break
            padOff += w
            synchronized(playerLock) { totalFramesWrittenToTrack += w.toLong() }
        }

        val safeWaitTarget = (speechEndFrame - sr / 50).coerceAtLeast(0L)
        val maxWaitMs = ((totalSpeechFrames * 1000.0) / (sr * trackSpeed.coerceAtLeast(0.5f))).toLong() +
            pauseTier.tailMs + 1400L
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (!stopActiveOutput && System.currentTimeMillis() < deadline) {
            val curHead = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(safeWaitTarget)
            if (curHead >= safeWaitTarget) break
            Thread.sleep(10L)
        }
    }

    private suspend fun playAudioFileBlocking(file: File, speed: Float, pitch: Float) {
        if (!file.exists() || file.length() < 256L) return
        val done = CompletableDeferred<Unit>()
        val mp = MediaPlayer()

        val started = withContext(Dispatchers.Main) {
            runCatching {
                synchronized(playerLock) {
                    activeMediaPlayer = mp
                }
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                mp.setDataSource(file.absolutePath)
                mp.setOnCompletionListener { done.complete(Unit) }
                mp.setOnErrorListener { _, _, _ ->
                    done.complete(Unit)
                    true
                }
                mp.prepare()
                runCatching {
                    val safeSpd = speed.coerceIn(0.5f, 2.5f)
                    val safePitch = pitch.coerceIn(0.75f, 1.3f)
                    mp.playbackParams = mp.playbackParams.setSpeed(safeSpd).setPitch(safePitch)
                }
                mp.start()
                true
            }.getOrDefault(false)
        }

        if (!started) {
            runCatching { mp.release() }
            return
        }

        try {
            done.await()
            if (!stopActiveOutput) delay(110L)
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            synchronized(playerLock) {
                if (activeMediaPlayer === mp) activeMediaPlayer = null
            }
            runCatching {
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        }
    }

    private fun synthesizeViaRemoteCloneApi(
        text: String,
        lang: AppLanguage,
        voice: VoiceProfile,
        speed: Float,
        apiUrl: String,
        apiKey: String,
        model: String
    ): File? {
        return runCatching {
            val base = apiUrl.trim().trimEnd('/')
            val out = File(ttsCacheDir, "rem_${sha1("${voice.id}:$speed:$text")}.mp3")
            if (out.exists() && out.length() > 512L) return@runCatching out

            // Mode A: Local LAN GPT-SoVITS endpoint (typically port 9880 or /tts)
            if (base.contains(":9880") || base.endsWith("/tts")) {
                val endpoint = if (base.endsWith("/tts")) base else "$base/tts"
                val payload = JsonObject().apply {
                    addProperty("text", text)
                    addProperty("text_lang", lang.code)
                    addProperty("speed_factor", speed)
                    if (voice.wavPath.isNotBlank()) {
                        addProperty("ref_audio_path", voice.wavPath)
                        addProperty("prompt_text", voice.promptText)
                        addProperty("prompt_lang", if (voice.language == "auto") lang.code else voice.language)
                    }
                }
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 6000
                    readTimeout = 20000
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                try {
                    conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                    if (conn.responseCode !in 200..299) return@runCatching null
                    conn.inputStream.use { input -> FileOutputStream(out).use { input.copyTo(it) } }
                    return@runCatching out.takeIf { it.length() > 512L }
                } finally {
                    conn.disconnect()
                }
            }

            // Mode B: OpenAI / SiliconFlow CosyVoice2 compatible `/audio/speech` with inline base64 reference audio!
            val speechUrl = if (base.endsWith("/audio/speech")) base else "$base/audio/speech"
            val payload = JsonObject().apply {
                addProperty("model", model.ifBlank { "FunAudioLLM/CosyVoice2-0.5B" })
                addProperty("input", text)
                addProperty("speed", speed)
                addProperty("response_format", "mp3")
                val wavFile = File(voice.wavPath)
                if (!voice.isBuiltIn && wavFile.exists() && wavFile.length() < 4_000_000L) {
                    val b64 = Base64.encodeToString(wavFile.readBytes(), Base64.NO_WRAP)
                    val refArray = com.google.gson.JsonArray()
                    val refObj = JsonObject().apply {
                        addProperty("audio", "data:audio/wav;base64,$b64")
                        addProperty(
                            "text",
                            voice.promptText.ifBlank { "春风拂过山岗，书页在阳光下轻轻翻动。" }
                        )
                    }
                    refArray.add(refObj)
                    add("references", refArray)
                    addProperty("voice", "")
                } else {
                    addProperty("voice", "FunAudioLLM/CosyVoice2-0.5B:alex")
                }
            }

            val conn = (URL(speechUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8000
                readTimeout = 25000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                if (apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $apiKey")
                }
            }
            try {
                conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode !in 200..299) return@runCatching null
                conn.inputStream.use { input -> FileOutputStream(out).use { input.copyTo(it) } }
                out.takeIf { it.length() > 512L }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun downloadCachedNeuralMp3(text: String, lang: AppLanguage): File? {
        return runCatching {
            val clipped = text.take(240)
            val key = sha1("neu_${lang.code}_$clipped")
            val cached = File(ttsCacheDir, "$key.mp3")
            if (cached.exists() && cached.length() > 512L) return@runCatching cached

            val enc = URLEncoder.encode(clipped, "UTF-8")
            val urlStr = when (lang) {
                AppLanguage.EN -> "https://dict.youdao.com/dictvoice?audio=$enc&type=2"
                AppLanguage.IT -> "https://translate.googleapis.com/translate_tts?ie=UTF-8&client=tw-ob&tl=it&q=$enc"
                else -> "https://dict.youdao.com/dictvoice?audio=$enc&le=${lang.youdaoCode}"
            }
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 9000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"
                )
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                if (conn.contentType.orEmpty().contains("text/html", true)) return@runCatching null
                val tmp = File(ttsCacheDir, "$key.tmp")
                conn.inputStream.use { input -> FileOutputStream(tmp).use { input.copyTo(it) } }
                if (tmp.length() < 512L) {
                    tmp.delete()
                    return@runCatching null
                }
                tmp.renameTo(cached)
                pruneTtsCache()
                cached
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private suspend fun synthesizeViaOfflineSystemTts(text: String, lang: AppLanguage): File? {
        val engine = sysTts ?: return null
        if (!sysTtsReady) return null
        val locale = when (lang) {
            AppLanguage.ZH -> Locale.SIMPLIFIED_CHINESE
            AppLanguage.JA -> Locale.JAPAN
            AppLanguage.KO -> Locale.KOREA
            AppLanguage.DE -> Locale.GERMANY
            AppLanguage.FR -> Locale.FRANCE
            AppLanguage.IT -> Locale.ITALY
            AppLanguage.EN -> Locale.US
            else -> Locale.forLanguageTag(lang.bcp47)
        }
        engine.setLanguage(locale)
        engine.setSpeechRate(1.0f)
        engine.setPitch(1.0f)

        val uttId = "utt_${System.nanoTime()}"
        val outWav = File(ttsCacheDir, "sys_${sha1("${lang.code}:$text")}.wav")
        if (outWav.exists() && outWav.length() > 512L) return outWav

        val waiter = CompletableDeferred<Boolean>()
        utteranceWaiters[uttId] = waiter
        val code = engine.synthesizeToFile(text, null, outWav, uttId)
        if (code != TextToSpeech.SUCCESS) {
            utteranceWaiters.remove(uttId)
            return null
        }
        val ok = runCatching { waiter.await() }.getOrDefault(false)
        return if (ok && outWav.exists() && outWav.length() > 512L) outWav else null
    }

    private suspend fun ensureActiveOnnxInstalled(): InstalledOnnxModel? {
        val activeId = settingsRepo.settingsFlow.value.activeOnnxModelId
        if (activeId == VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID) return null
        var installed = voiceStudio.findInstalledModelById(activeId)
        if (installed == null) {
            if (voiceStudio.ensureBuiltinStudioModelReady() != null) {
                voiceStudio.scanInstalledOnnxModels()
                installed = voiceStudio.findInstalledModelById(activeId)
            }
        }
        return installed
    }

    private fun computeCacheKeyForOnnx(
        modelId: String,
        voiceId: String,
        onnxSpeed: Float,
        normalizedText: String
    ): String {
        return sha1("$modelId:$voiceId:${"%.2f".format(onnxSpeed)}:$normalizedText")
    }

    private fun countCachedAhead(
        currentIndex: Int,
        sentences: List<String>,
        bookLangCode: String
    ): Int {
        if (sentences.isEmpty()) return 0
        val settings = settingsRepo.settingsFlow.value
        if (settings.activeOnnxModelId == VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID) return 0
        val installedOnnx = voiceStudio.findInstalledModelById(settings.activeOnnxModelId) ?: return 0
        val voice = voiceStudio.findVoiceById(settings.activeVoiceId)
        val onnxSpeed = SherpaOnnxEngine.computeSynthesisSpeed(settings.audiobookSpeed)
        val start = (currentIndex + 1).coerceAtLeast(0)
        val scanEnd = min(sentences.size, start + 60)
        var count = 0
        for (i in start until scanEnd) {
            val clean = sentences[i].trim()
            if (clean.isEmpty()) {
                count++
                continue
            }
            val detectedLang = resolveSentenceLang(clean, bookLangCode)
            val containsCjk = clean.any { it.code in 0x4E00..0x9FFF }
            if (installedOnnx.isBundled && detectedLang != AppLanguage.ZH && !containsCjk) break
            val norm = normalizeTextForTts(clean)
            if (!norm.any { it.isLetterOrDigit() }) {
                count++
                continue
            }
            val key = computeCacheKeyForOnnx(installedOnnx.id, voice.id, onnxSpeed, norm)
            val cacheFile = File(ttsCacheDir, "pcm2_$key.bin")
            if (cacheFile.exists() && cacheFile.length() >= 6L) {
                count++
            } else {
                break
            }
        }
        return count
    }

    private suspend fun preloadSingleSentenceToDiskCache(
        sentence: String,
        bookLangCode: String,
        isStillValid: () -> Boolean
    ): Boolean {
        if (!isStillValid()) return false
        val clean = sentence.trim()
        if (clean.isEmpty()) return false

        val settings = settingsRepo.settingsFlow.value
        if (settings.remoteCloneEnabled && settings.remoteCloneApiUrl.isNotBlank()) return false
        if (settings.activeOnnxModelId == VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID) return false

        val installedOnnx = ensureActiveOnnxInstalled() ?: return false
        val detectedLang = resolveSentenceLang(clean, bookLangCode)
        val containsCjk = clean.any { it.code in 0x4E00..0x9FFF }
        if (installedOnnx.isBundled && detectedLang != AppLanguage.ZH && !containsCjk) return false

        val normalizedForOnnx = normalizeTextForTts(clean)
        if (!normalizedForOnnx.any { it.isLetterOrDigit() }) return false

        val voice = voiceStudio.findVoiceById(settings.activeVoiceId)
        val speed = settings.audiobookSpeed.coerceIn(0.5f, 2.5f)
        val onnxSpeed = SherpaOnnxEngine.computeSynthesisSpeed(speed)
        val cacheKey = computeCacheKeyForOnnx(installedOnnx.id, voice.id, onnxSpeed, normalizedForOnnx)
        val cacheFile = File(ttsCacheDir, "pcm2_$cacheKey.bin")
        if (cacheFile.exists() && cacheFile.length() >= 6L) return true

        val deferred = CompletableDeferred<SynthesizedPcm?>()
        if (inFlightPreloads.putIfAbsent(cacheKey, deferred) != null) {
            return false
        }

        return try {
            if (!isStillValid()) {
                deferred.complete(null)
                return false
            }
            val refWav = voice.wavPath.takeIf { it.isNotBlank() }?.let { File(it) }
            val resolvedModelDir = voiceStudio.resolveModelDirForVoice(installedOnnx, voice)
            val pcm = sherpaEngine.synthesizeForPreload(
                modelDir = resolvedModelDir,
                text = normalizedForOnnx,
                speed = speed,
                speakerId = voice.kokoroSpeakerId,
                voiceProfile = voice,
                detectedLangCode = detectedLang.code,
                referenceWavFile = refWav,
                referencePromptText = voice.promptText
            )
            if (!isStillValid() || pcm == null || pcm.samples.isEmpty()) {
                deferred.complete(null)
                false
            } else {
                runCatching {
                    val tmp = File(ttsCacheDir, "pcm2_$cacheKey.tmp")
                    tmp.writeBytes(encodePcmCacheBytes(pcm))
                    tmp.renameTo(cacheFile)
                    pruneTtsCache()
                }
                deferred.complete(pcm)
                true
            }
        } catch (t: Throwable) {
            deferred.complete(null)
            false
        } finally {
            inFlightPreloads.remove(cacheKey, deferred)
        }
    }

    private fun pruneTtsCache() {
        val files = ttsCacheDir.listFiles()?.filter { it.isFile } ?: return
        var sum = files.sumOf { it.length() }
        val cap = 180L * 1024L * 1024L
        if (sum <= cap) return
        for (f in files.sortedBy { it.lastModified() }) {
            val l = f.length()
            if (f.delete()) sum -= l
            if (sum <= cap * 0.7) break
        }
    }

    private fun sha1(s: String): String {
        val b = MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
        return b.joinToString("") { "%02x".format(it) }.take(20)
    }

    companion object {
        private const val LOOKAHEAD_SENTENCES = 12
        data class ChapterTtsSegment(val text: String, val pauseTier: PauseTier)

        private val KNOWN_SPOKEN_EN_WORDS = setOf(
            "AI", "APP", "VIP", "OK", "BOSS", "PK", "HP", "MP", "QQ", "PC", "CEO", "CPU", "GPU",
            "LV", "DNA", "ICU", "KTV", "PDF", "TXT", "UI", "NPC", "BGM", "BUG", "PPT", "WIFI",
            "USB", "PS", "ID", "IP", "TV", "MV", "DJ", "KO", "GO", "BMW"
        )
        private val UPPER_ACRONYM_RE = Regex("(?<![A-Za-z])([A-Z]{2,5})(?![A-Za-z])")
        private val PERCENT_RE = Regex("(\\d+(?:\\.\\d+)?)%")
        private val CELSIUS_RE = Regex("(\\d+(?:\\.\\d+)?)℃")
        private val NUM_RANGE_RE = Regex("(\\d+(?:\\.\\d+)?)\\s*[-~～]\\s*(\\d+(?:\\.\\d+)?)")
        private val PAUSE_PUNCT_RE = Regex("(?:——|—|--|……|…|\\.\\.\\.|[～~])")
        private val MID_DOT_RE = Regex("[·•]")
        private val SILENT_WRAPPER_RE = Regex("[《》“”‘’「」『』【】（）()\\[\\]<>★☆*#_]")
        private val DUP_COMMA_RE = Regex("(?:[，,]\\s*){2,}")
        private val DUP_PERIOD_RE = Regex("[。\\.]{2,}")
        private val LEADING_PUNCT_RE = Regex("^[，,。\\.；;：:、\\s]+")
        private val TRAILING_END_PUNCT_RE = Regex(".*[。！？!?；;，,]$")
        private val BLOCK_BREAK_RE = Regex("(?i)</?(?:p|div|h[1-6]|li|blockquote|pre|tr|br|hr)[^>]*>")
        private val RUBY_RT_RE = Regex("(?is)<r[tp][^>]*>.*?</r[tp]>")
        private val SCRIPT_STYLE_RE = Regex("(?is)<(?:script|style)[^>]*>.*?</(?:script|style)>")
        private val ANY_TAG_RE = Regex("<[^>]+>")
        private val DEC_HTML_ENTITY_RE = Regex("&#(\\d+);")
        private val HEX_HTML_ENTITY_RE = Regex("&#[xX]([0-9a-fA-F]+);")
        private val WHITESPACE_AND_IDEOGRAPHIC_RE = Regex("[\\s\\u00A0\\u3000]+")
        private val SENTENCE_SPLIT_RE = Regex("(?<=[。！？!?][\"'”’」』）)]{0,2})\\s*(?![\"'”’」』）)])|(?<=\\.[\"'”’)]{1,2})\\s+|(?<=\\.)\\s+(?=[A-ZА-ЯЁ\"'“‘¡¿])")
        private val LATIN_ABBREV_END_RE = Regex(".*\\b(?:Mr|Mrs|Ms|Dr|Prof|St)\\.$", RegexOption.IGNORE_CASE)
        private val CLAUSE_BREAK_SPLIT_RE = Regex("(?<=[；;：:，,])\\s*")
        private val CLAUSE_PUNCT_WITH_TAIL_RE = Regex("(?<=[，,；;：:。！？!?])")
        private val LEADING_CONJUNCTIONS = listOf(
            "而且", "但是", "不过", "然而", "可是", "因为", "所以", "如果", "虽然",
            "并且", "同时", "随后", "突然", "忽然", "只要", "只有", "于是", "竟然", "居然",
            "却", "便", "并", "而", "向", "从", "把", "被", "在"
        )
        private val TRAILING_PARTICLES = setOf('的', '了', '着', '过', '时', '后', '前', '中', '上', '下', '里')

        fun computeTrackSpeedForOnnx(requestedSpeed: Float): Float {
            val safeReq = requestedSpeed.coerceIn(0.5f, 2.5f)
            val onnxSpeed = SherpaOnnxEngine.computeSynthesisSpeed(safeReq)
            return computeEffectiveTrackSpeed(safeReq, onnxSpeed)
        }

        fun shouldFlushPrebuffer(bufferedChunks: Int, bufferedSamples: Int, sampleRate: Int): Boolean {
            val sr = sampleRate.coerceAtLeast(8000)
            return bufferedChunks >= 2 || bufferedSamples >= (sr * 22 / 10)
        }

        fun buildPreloadIndexOrder(startIdx: Int, totalSentences: Int): List<Int> {
            if (totalSentences <= 0) return emptyList()
            val clamped = startIdx.coerceIn(0, totalSentences)
            return if (clamped >= totalSentences) emptyList() else (clamped until totalSentences).toList()
        }

        fun computeEffectiveTrackSpeed(requestedSpeed: Float, synthesizedOnnxSpeed: Float): Float {
            val safeReq = requestedSpeed.coerceIn(0.5f, 2.5f)
            val safeOnnx = synthesizedOnnxSpeed.coerceIn(0.5f, 2.0f)
            return (safeReq / safeOnnx).coerceIn(0.5f, 2.25f)
        }

        fun encodePcmCacheBytes(pcm: SynthesizedPcm): ByteArray {
            val sr = pcm.sampleRate
            val out = ByteArray(4 + pcm.samples.size * 2)
            out[0] = (sr and 0xFF).toByte()
            out[1] = ((sr ushr 8) and 0xFF).toByte()
            out[2] = ((sr ushr 16) and 0xFF).toByte()
            out[3] = ((sr ushr 24) and 0xFF).toByte()
            for (i in pcm.samples.indices) {
                val v = pcm.samples[i].toInt()
                out[4 + i * 2] = (v and 0xFF).toByte()
                out[5 + i * 2] = ((v ushr 8) and 0xFF).toByte()
            }
            return out
        }

        fun decodePcmCacheBytes(bytes: ByteArray): SynthesizedPcm? {
            if (bytes.size < 6 || (bytes.size - 4) % 2 != 0) return null
            val sr = (bytes[0].toInt() and 0xFF) or
                ((bytes[1].toInt() and 0xFF) shl 8) or
                ((bytes[2].toInt() and 0xFF) shl 16) or
                ((bytes[3].toInt() and 0xFF) shl 24)
            if (sr !in 8000..48000) return null
            val count = (bytes.size - 4) / 2
            val samples = ShortArray(count)
            for (i in 0 until count) {
                val lo = bytes[4 + i * 2].toInt() and 0xFF
                val hi = bytes[5 + i * 2].toInt()
                samples[i] = ((hi shl 8) or lo).toShort()
            }
            return SynthesizedPcm(samples = samples, sampleRate = sr)
        }

        private fun cjkWordBoundaries(text: String): Set<Int> {
            val iter = BreakIterator.getWordInstance(Locale.SIMPLIFIED_CHINESE)
            iter.setText(text)
            val bounds = HashSet<Int>(text.length)
            var pos = iter.first()
            while (pos != BreakIterator.DONE) {
                bounds.add(pos)
                pos = iter.next()
            }
            return bounds
        }

        /**
         * Sherpa-ONNX C++ hard-chops unpunctuated Chinese clauses > 20 characters right at char #20,
         * which splits words in half (e.g. "散发|着"). Inserting subtle commas strictly at Chinese word /
         * grammatical phrase boundaries keeps every clause <= 19 CJK chars and 100% word-intact!
         */
        fun insertNaturalClauseBreaks(text: String): String {
            val parts = CLAUSE_PUNCT_WITH_TAIL_RE.split(text)
            if (parts.isEmpty()) return text
            val out = StringBuilder(text.length + 8)
            for (rawPart in parts) {
                if (rawPart.isEmpty()) continue
                out.append(breakLongChineseClauseNaturally(rawPart))
            }
            return out.toString()
        }

        private fun breakLongChineseClauseNaturally(clause: String): String {
            val lastCh = clause.lastOrNull()
            val trailingPunct = if (lastCh != null &&
                lastCh in charArrayOf('，', ',', '；', ';', '：', ':', '。', '！', '？', '!', '?')
            ) {
                lastCh.toString()
            } else {
                ""
            }
            val body = if (trailingPunct.isNotEmpty()) clause.dropLast(1) else clause
            val cjkCount = body.count { it.code in 0x4E00..0x9FFF }
            if (cjkCount <= 19) return clause

            // Map cumulative CJK count per index so cut <= 19 CJK chars and leaves >= 5 chars remaining
            val bounds = cjkWordBoundaries(body)
            val hasInteriorBounds = bounds.any { it in 1 until body.length }
            var maxCut = body.length - 5
            var seenCjk = 0
            for (i in body.indices) {
                if (body[i].code in 0x4E00..0x9FFF) {
                    seenCjk++
                    if (seenCjk > 19) {
                        maxCut = min(maxCut, i)
                        break
                    }
                }
            }
            val minCut = 7.coerceAtMost(maxCut)
            if (maxCut <= minCut) return clause
            val target = min(14, maxCut - 1).coerceIn(minCut, maxCut)

            var bestCut = -1
            var bestScore = Int.MAX_VALUE

            // Priority 1: Cut right BEFORE natural Chinese clause conjunctions/prepositions at a word boundary
            for (conj in LEADING_CONJUNCTIONS) {
                var searchFrom = minCut
                while (searchFrom <= maxCut - conj.length) {
                    val idx = body.indexOf(conj, searchFrom)
                    if (idx < 0 || idx > maxCut) break
                    val okBoundary = !hasInteriorBounds || (idx in bounds)
                    if (idx in minCut..maxCut && okBoundary) {
                        val score = abs(idx - target) - (if (conj.length >= 2) 4 else 0)
                        if (score < bestScore) {
                            bestScore = score
                            bestCut = idx
                        }
                    }
                    searchFrom = idx + 1
                }
            }

            // Priority 2: Cut right AFTER phrase-closing particles (的/了/着/时/后...) at a word boundary
            if (bestCut < 0) {
                for (i in minCut..maxCut) {
                    val prevCh = body[i - 1]
                    val okBoundary = !hasInteriorBounds || (i in bounds)
                    if (prevCh in TRAILING_PARTICLES && okBoundary) {
                        val dist = abs(i - target)
                        if (dist < bestScore) {
                            bestScore = dist
                            bestCut = i
                        }
                    }
                }
            }

            // Priority 3: Nearest Chinese dictionary word boundary in [minCut..maxCut] (or target if stripped ICU)
            if (bestCut < 0) {
                if (hasInteriorBounds) {
                    for (b in bounds) {
                        if (b in minCut..maxCut) {
                            val dist = abs(b - target)
                            if (dist < bestScore) {
                                bestScore = dist
                                bestCut = b
                            }
                        }
                    }
                } else {
                    bestCut = target
                }
            }

            if (bestCut <= 0 || bestCut >= body.length) return clause
            val head = body.substring(0, bestCut).trimEnd()
            val tail = body.substring(bestCut).trimStart() + trailingPunct
            return "$head，${breakLongChineseClauseNaturally(tail)}"
        }

        fun normalizeTextForTts(text: String): String {
            var s = PERCENT_RE.replace(text) { m -> "百分之${m.groupValues[1]}" }
            s = CELSIUS_RE.replace(s) { m -> "${m.groupValues[1]}摄氏度" }
            s = NUM_RANGE_RE.replace(s) { m -> "${m.groupValues[1]}到${m.groupValues[2]}" }
            s = PAUSE_PUNCT_RE.replace(s, "，")
            s = MID_DOT_RE.replace(s, " ")
            s = SILENT_WRAPPER_RE.replace(s, "")
            s = UPPER_ACRONYM_RE.replace(s) { m ->
                val tok = m.groupValues[1]
                if (tok in KNOWN_SPOKEN_EN_WORDS) tok else tok.toCharArray().joinToString(" ")
            }
            s = DUP_COMMA_RE.replace(s, "，")
            s = DUP_PERIOD_RE.replace(s, "。")
            s = s.replace(Regex("\\s+"), " ").trim()
            s = LEADING_PUNCT_RE.replace(s, "").trim()
            if (s.isNotEmpty() && s.last() == '，') {
                s = s.dropLast(1).trim()
            }
            if (s.length >= 4 && !TRAILING_END_PUNCT_RE.matches(s) && s.any { it.code in 0x4E00..0x9FFF }) {
                s += "。"
            }
            return insertNaturalClauseBreaks(s)
        }

        /**
         * Splits chapter HTML into crisp, natural-prosody segments with per-segment pause tiers.
         */
        fun extractChapterSegments(html: String): List<ChapterTtsSegment> {
            if (html.isBlank()) return emptyList()
            val noRuby = RUBY_RT_RE.replace(SCRIPT_STYLE_RE.replace(html, " "), "")
            val withNewlines = BLOCK_BREAK_RE.replace(noRuby, "\n")
            val decodedNamed = ANY_TAG_RE.replace(withNewlines, "")
                .replace("&nbsp;", " ")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'")
                .replace("&ldquo;", "“")
                .replace("&rdquo;", "”")
                .replace("&lsquo;", "‘")
                .replace("&rsquo;", "’")
                .replace("&mdash;", "—")
                .replace("&ndash;", "–")
                .replace("&hellip;", "…")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
            val decodedDec = DEC_HTML_ENTITY_RE.replace(decodedNamed) { m ->
                val cp = m.groupValues[1].toIntOrNull()
                if (cp != null && cp in 1..0x10FFFF) String(Character.toChars(cp)) else m.value
            }
            val decoded = HEX_HTML_ENTITY_RE.replace(decodedDec) { m ->
                val cp = m.groupValues[1].toIntOrNull(16)
                if (cp != null && cp in 1..0x10FFFF) String(Character.toChars(cp)) else m.value
            }

            val out = ArrayList<ChapterTtsSegment>(128)
            for (para in decoded.lines()) {
                val cleanPara = para.replace(WHITESPACE_AND_IDEOGRAPHIC_RE, " ").trim()
                if (cleanPara.isEmpty()) continue
                if (!cleanPara.any { it.isLetterOrDigit() }) continue

                val pieces = SENTENCE_SPLIT_RE.split(cleanPara)
                val paraSegments = ArrayList<ChapterTtsSegment>(pieces.size.coerceAtLeast(1))
                var pending = ""
                for (rawPiece in pieces) {
                    val p = rawPiece.trim()
                    if (p.isEmpty()) continue
                    pending = if (pending.isEmpty()) p else "$pending $p"
                    if (!LATIN_ABBREV_END_RE.matches(pending)) {
                        appendChunked(paraSegments, pending)
                        pending = ""
                    }
                }
                if (pending.isNotEmpty()) {
                    appendChunked(paraSegments, pending)
                }
                if (paraSegments.isNotEmpty()) {
                    // Upgrade final segment of paragraph to PARAGRAPH pause tier
                    val lastIdx = paraSegments.lastIndex
                    paraSegments[lastIdx] = paraSegments[lastIdx].copy(pauseTier = PauseTier.PARAGRAPH)
                    out.addAll(paraSegments)
                }
            }
            return out
        }

        /**
         * Splits chapter HTML into crisp, natural-length sentences matching visual reading order.
         */
        fun extractChapterSentences(html: String): List<String> {
            return extractChapterSegments(html).map { it.text }
        }

        private fun appendChunked(dest: MutableList<ChapterTtsSegment>, text: String) {
            val isCjk = text.count { it.code in 0x4E00..0x9FFF } >= 4
            val maxLen = if (isCjk) 58 else 180
            if (text.length <= maxLen) {
                dest.add(ChapterTtsSegment(text, PauseTier.SENTENCE))
                return
            }

            // Only split long run-on sentences at major clause boundaries, preserving balanced prosody
            val subParts = text.split(CLAUSE_BREAK_SPLIT_RE).map { it.trim() }.filter { it.isNotEmpty() }
            val rawChunks = ArrayList<String>(4)
            val buf = StringBuilder()

            fun flushRaw(part: String) {
                val cleanPart = part.trim()
                if (cleanPart.isEmpty()) return
                if (!isCjk || cleanPart.length <= 68) {
                    rawChunks.add(cleanPart)
                } else {
                    val bounds = cjkWordBoundaries(cleanPart)
                    var start = 0
                    while (start < cleanPart.length) {
                        val idealEnd = min(cleanPart.length, start + 52)
                        val cut = if (idealEnd >= cleanPart.length) {
                            cleanPart.length
                        } else {
                            bounds.filter { it in (start + 18)..(start + 64) && it <= cleanPart.length }
                                .minByOrNull { abs(it - idealEnd) } ?: idealEnd
                        }
                        rawChunks.add(cleanPart.substring(start, cut))
                        start = cut
                    }
                }
            }

            for (sp in subParts) {
                if (buf.length + sp.length > maxLen && buf.isNotEmpty()) {
                    flushRaw(buf.toString())
                    buf.clear()
                }
                if (buf.isNotEmpty() && !isCjk && sp.firstOrNull()?.code?.let { it < 128 } == true) {
                    buf.append(' ')
                }
                buf.append(sp)
            }
            if (buf.isNotEmpty()) flushRaw(buf.toString())

            // Merge tiny < 8 char orphan tail fragment into previous chunk if total stays <= 96 chars
            if (rawChunks.size >= 2 && rawChunks.last().length < 8 &&
                rawChunks[rawChunks.size - 2].length + rawChunks.last().length <= 96
            ) {
                val tail = rawChunks.removeAt(rawChunks.lastIndex)
                val sep = if (!isCjk) " " else ""
                rawChunks[rawChunks.lastIndex] = rawChunks.last() + sep + tail
            }

            for (i in rawChunks.indices) {
                val tier = if (i < rawChunks.lastIndex) PauseTier.CONTINUATION else PauseTier.SENTENCE
                dest.add(ChapterTtsSegment(rawChunks[i], tier))
            }
        }

        /**
         * Resolves the exact sentence index matching the current visible page anchor (never blindly falling back to 0 on later pages).
         */
        fun findSentenceIndexForPageAnchor(
            sentences: List<String>,
            snippet: String,
            charOffset: Int,
            totalChars: Int,
            fallbackRatio: Float
        ): Int {
            if (sentences.isEmpty()) return 0

            fun normAnchorText(s: String): String {
                return s.replace(Regex("[\\s\"'“”‘’「」『』《》【】（）()\\[\\]]+"), "")
            }

            val normSents = ArrayList<String>(sentences.size)
            val sentStartOffsets = IntArray(sentences.size)
            var running = 0
            for (i in sentences.indices) {
                sentStartOffsets[i] = running
                val n = normAnchorText(sentences[i])
                normSents.add(n)
                running += n.length
            }
            val effectiveSentTotal = running.coerceAtLeast(1)

            // Convert HTML charOffset into normalized-sentence offset space
            val approxTargetCharOffset = when {
                charOffset >= 0 && totalChars > 0 ->
                    ((charOffset.toDouble() / totalChars.toDouble()) * effectiveSentTotal.toDouble()).toInt()
                else ->
                    (fallbackRatio.coerceIn(0f, 1f) * effectiveSentTotal.toFloat()).toInt()
            }

            val normSnippet = normAnchorText(snippet)
            if (normSnippet.length >= 3) {
                val firstClause = normSnippet.split(Regex("[。！？!?，,；;：:]"), limit = 2).firstOrNull().orEmpty()
                val probes = linkedSetOf<String>()
                if (firstClause.length >= 4) probes.add(firstClause.take(24))
                if (normSnippet.length >= 18) probes.add(normSnippet.take(18))
                if (normSnippet.length >= 10) probes.add(normSnippet.take(10))
                if (normSnippet.length >= 6) probes.add(normSnippet.take(6))
                probes.add(normSnippet.take(4))

                for (probe in probes) {
                    if (probe.length < 3) continue
                    val matches = ArrayList<Int>(4)
                    for (i in normSents.indices) {
                        val ns = normSents[i]
                        if (ns.contains(probe) || (ns.length >= 3 && probe.contains(ns))) {
                            matches.add(i)
                        }
                    }
                    if (matches.isNotEmpty()) {
                        // Disambiguate repeated lines using closest chapter character offset
                        return matches.minByOrNull { idx ->
                            kotlin.math.abs(sentStartOffsets[idx] - approxTargetCharOffset)
                        } ?: matches.first()
                    }
                }
            }

            // Proportional fallback by charOffset / page ratio (never reset page 2+ back to sentence 0)
            var bestIdx = 0
            for (i in sentStartOffsets.indices) {
                if (sentStartOffsets[i] <= approxTargetCharOffset) {
                    bestIdx = i
                } else {
                    break
                }
            }
            return bestIdx.coerceIn(0, sentences.lastIndex)
        }
    }
}
