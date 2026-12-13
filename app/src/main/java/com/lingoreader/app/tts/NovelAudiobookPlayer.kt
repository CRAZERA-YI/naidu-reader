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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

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
    val sleepRemainingSec: Int = 0
) {
    val currentSentenceText: String
        get() = sentences.getOrNull(currentSentenceIndex).orEmpty()
}

private sealed class PreparedAudioSegment {
    data class Pcm(val pcm: SynthesizedPcm, val engineBadge: String) : PreparedAudioSegment()
    data class FileAudio(
        val file: File,
        val applyRuntimeSpeed: Float,
        val applyRuntimePitch: Float,
        val engineBadge: String
    ) : PreparedAudioSegment()
}

/**
 * Fanqie-style zero-jank Novel Audiobook Engine with Producer-Consumer lookahead pre-synthesis (N+1, N+2),
 * real-time 0.5x..2.5x speed control, custom cloned voice conditioning, and automatic chapter progression.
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

    // Invoked on Main thread when current chapter finishes reading and sleepMode != END_OF_CHAPTER
    @Volatile
    var onRequestNextChapter: (() -> Unit)? = null

    private var playLoopJob: Job? = null
    private var prefetchJob: Job? = null
    private var sleepTimerJob: Job? = null

    private val prefetchCache = ConcurrentHashMap<Int, PreparedAudioSegment>()
    private val playerLock = Any()
    private var activeAudioTrack: AudioTrack? = null
    private var activeMediaPlayer: MediaPlayer? = null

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
        expandPanel: Boolean = true
    ) {
        val sentences = extractChapterSentences(chapterHtml)
        if (sentences.isEmpty()) return

        stopPlaybackInternal()
        prefetchCache.clear()

        val clampedIdx = startSentenceIndex.coerceIn(0, sentences.lastIndex)
        val curSpeed = settingsRepo.settingsFlow.value.audiobookSpeed
        _state.update {
            it.copy(
                isActive = true,
                isPanelExpanded = expandPanel,
                isPlaying = autoPlay,
                isSynthesizing = autoPlay,
                bookId = bookId,
                bookTitle = bookTitle,
                bookLanguage = bookLanguage.ifBlank { "en" },
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                sentences = sentences,
                currentSentenceIndex = clampedIdx,
                speed = curSpeed
            )
        }

        if (autoPlay) {
            launchPlaybackFrom(clampedIdx)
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
        stopPlaybackInternal()
        _state.update { it.copy(isPlaying = false, isSynthesizing = false) }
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
        stopPlaybackInternal()
        _state.update { it.copy(currentSentenceIndex = target, isPlaying = wasPlaying) }
        if (wasPlaying) {
            launchPlaybackFrom(target)
        }
    }

    fun skipPrevSentence() {
        seekToSentence(_state.value.currentSentenceIndex - 1)
    }

    fun skipNextSentence() {
        seekToSentence(_state.value.currentSentenceIndex + 1)
    }

    fun setSpeed(newSpeed: Float) {
        val clamped = newSpeed.coerceIn(0.5f, 2.5f)
        _state.update { it.copy(speed = clamped) }
        scope.launch { settingsRepo.updateAudiobookSpeed(clamped) }

        // Live-update MediaPlayer speed immediately without interrupting current sentence!
        synchronized(playerLock) {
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
        // Flush future prefetched ONNX PCM segments so N+1 uses the new speed
        val curIdx = _state.value.currentSentenceIndex
        prefetchCache.keys.filter { it > curIdx }.forEach { prefetchCache.remove(it) }
    }

    fun onVoiceOrModelChanged() {
        prefetchCache.clear()
        if (_state.value.isActive && _state.value.isPlaying) {
            val idx = _state.value.currentSentenceIndex
            stopPlaybackInternal()
            _state.update { it.copy(isPlaying = true) }
            launchPlaybackFrom(idx)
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
        stopPlaybackInternal()
        prefetchCache.clear()
        _state.value = AudiobookUiState(speed = settingsRepo.settingsFlow.value.audiobookSpeed)
    }

    /**
     * Quick standalone preview in Voice Studio Screen to audition any cloned voice or ONNX model!
     */
    fun previewVoiceSample(sampleText: String, langCode: String = "zh") {
        stopPlaybackInternal()
        prefetchCache.clear()
        playLoopJob = scope.launch(Dispatchers.IO) {
            val seg = synthesizeSingleSentence(sampleText, langCode) ?: return@launch
            playPreparedSegmentBlocking(seg)
        }
    }

    private fun stopPlaybackInternal() {
        stopActiveOutput = true
        sherpaEngine.requestAbortCurrentSynthesis()
        playLoopJob?.cancel()
        playLoopJob = null
        prefetchJob?.cancel()
        prefetchJob = null
        synchronized(playerLock) {
            activeAudioTrack?.let { at ->
                runCatching {
                    at.pause()
                    at.flush()
                    at.release()
                }
            }
            activeAudioTrack = null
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

    private fun launchPlaybackFrom(startIndex: Int) {
        playLoopJob?.cancel()
        prefetchJob?.cancel()
        stopActiveOutput = false

        val sentences = _state.value.sentences
        val bookLang = _state.value.bookLanguage

        // Producer coroutine: always stays 2 sentences ahead of currentSentenceIndex!
        prefetchJob = scope.launch(Dispatchers.IO) {
            while (isActive && _state.value.isPlaying) {
                val baseIdx = _state.value.currentSentenceIndex
                // Evict old played segments to keep RAM tiny
                prefetchCache.keys.filter { it < baseIdx - 1 }.forEach { prefetchCache.remove(it) }

                var prefetchedAny = false
                for (lookahead in 1..2) {
                    val targetIdx = baseIdx + lookahead
                    if (targetIdx in sentences.indices && !prefetchCache.containsKey(targetIdx)) {
                        val seg = synthesizeSingleSentence(sentences[targetIdx], bookLang)
                        if (seg != null && isActive) {
                            prefetchCache[targetIdx] = seg
                            prefetchedAny = true
                        }
                        break
                    }
                }
                if (!prefetchedAny) {
                    delay(120L)
                }
            }
        }

        // Consumer coroutine: plays sentence N immediately from prefetchCache (or synthesizes N on first frame)
        playLoopJob = scope.launch(Dispatchers.IO) {
            var idx = startIndex
            while (isActive && _state.value.isPlaying && idx in sentences.indices) {
                _state.update { it.copy(currentSentenceIndex = idx) }

                val cached = prefetchCache.remove(idx)
                val segment = if (cached != null) {
                    _state.update { it.copy(isSynthesizing = false, activeEngineBadge = cached.badge) }
                    cached
                } else {
                    _state.update { it.copy(isSynthesizing = true) }
                    val built = synthesizeSingleSentence(sentences[idx], bookLang)
                    _state.update {
                        it.copy(
                            isSynthesizing = false,
                            activeEngineBadge = built?.badge ?: "离线系统语音"
                        )
                    }
                    built
                }

                if (!isActive || !_state.value.isPlaying) break

                if (segment != null) {
                    playPreparedSegmentBlocking(segment)
                }

                if (!isActive || !_state.value.isPlaying || stopActiveOutput) break
                idx++
            }

            // Reached end of chapter naturally!
            if (isActive && _state.value.isPlaying && idx >= sentences.size) {
                if (_state.value.sleepMode == AudiobookSleepMode.END_OF_CHAPTER) {
                    withContext(Dispatchers.Main) {
                        pause()
                        _state.update { it.copy(sleepMode = AudiobookSleepMode.OFF) }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        onRequestNextChapter?.invoke()
                    }
                }
            }
        }
    }

    private val PreparedAudioSegment.badge: String
        get() = when (this) {
            is PreparedAudioSegment.Pcm -> engineBadge
            is PreparedAudioSegment.FileAudio -> engineBadge
        }

    /**
     * 4-Stage Resilient Synthesis Waterfall:
     * 1. Remote High-Fidelity Zero-Shot Cloning (CosyVoice2 / GPT-SoVITS / OpenAI Speech)
     * 2. On-Device Sherpa-ONNX Neural TTS & Zero-Shot Cloning (.onnx / .bin)
     * 3. Cached Multi-Language Neural Cloud Voice + Cloned Timbre Pitch Adaptation
     * 4. Offline Android System TextToSpeech (synthesizeToFile)
     */
    private suspend fun synthesizeSingleSentence(
        sentence: String,
        bookLangCode: String
    ): PreparedAudioSegment? {
        val clean = sentence.trim()
        if (clean.isEmpty()) return null

        val settings = settingsRepo.settingsFlow.value
        val voice = voiceStudio.findVoiceById(settings.activeVoiceId)
        val speed = settings.audiobookSpeed.coerceIn(0.5f, 2.5f)
        val detectedLang = if (bookLangCode.isBlank() || bookLangCode == "auto") {
            LanguageSupport.detectLanguage(clean, AppLanguage.ZH)
        } else {
            val pref = AppLanguage.fromCode(bookLangCode)
            val auto = LanguageSupport.detectLanguage(clean, pref)
            if (auto in listOf(AppLanguage.ZH, AppLanguage.JA, AppLanguage.KO, AppLanguage.RU)) auto else pref
        }

        // Stage 1: Remote High-Fidelity Zero-Shot Voice Cloning (GPT-SoVITS LAN or SiliconFlow/OpenAI API)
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
                return PreparedAudioSegment.FileAudio(
                    file = file,
                    applyRuntimeSpeed = 1.0f, // API already rendered at requested speed (or 1x)
                    applyRuntimePitch = 1.0f,
                    engineBadge = "远端零样本克隆"
                )
            }
        }

        // Stage 2: Local On-Device Sherpa-ONNX C++ Neural Engine (.onnx + .bin + Zero-Shot Cloning!)
        val installedOnnx = voiceStudio.findInstalledModelById(settings.activeOnnxModelId)
        if (installedOnnx != null) {
            val refWav = voice.wavPath.takeIf { it.isNotBlank() }?.let { File(it) }
            val pcm = sherpaEngine.synthesize(
                modelDir = File(installedOnnx.dirPath),
                text = clean,
                speed = speed,
                speakerId = voice.kokoroSpeakerId,
                referenceWavFile = refWav,
                referencePromptText = voice.promptText
            )
            if (pcm != null && pcm.samples.isNotEmpty()) {
                val badge = if (installedOnnx.supportsZeroShotCloning && refWav?.exists() == true) {
                    "离线真克隆 · ${voice.name}"
                } else {
                    "本地 ONNX · ${installedOnnx.name.take(10)}"
                }
                return PreparedAudioSegment.Pcm(pcm = pcm, engineBadge = badge)
            }
        }

        // Stage 3: Instant Out-of-the-Box Neural Stream + Cloned Acoustic Pitch/Timbre Adaptation
        downloadCachedNeuralMp3(clean, detectedLang)?.let { mp3 ->
            val badge = if (!voice.isBuiltIn) "声纹韵律适配 · ${voice.name}" else "多语自然原声"
            return PreparedAudioSegment.FileAudio(
                file = mp3,
                applyRuntimeSpeed = speed,
                applyRuntimePitch = voice.pitchMultiplier,
                engineBadge = badge
            )
        }

        // Stage 4: 100% Offline Android System TextToSpeech -> WAV File
        synthesizeViaOfflineSystemTts(clean, detectedLang)?.let { wav ->
            return PreparedAudioSegment.FileAudio(
                file = wav,
                applyRuntimeSpeed = speed,
                applyRuntimePitch = voice.pitchMultiplier,
                engineBadge = "离线系统引擎"
            )
        }

        return null
    }

    private suspend fun playPreparedSegmentBlocking(segment: PreparedAudioSegment) {
        stopActiveOutput = false
        when (segment) {
            is PreparedAudioSegment.Pcm -> playPcmBlocking(segment.pcm)
            is PreparedAudioSegment.FileAudio -> playAudioFileBlocking(
                file = segment.file,
                speed = segment.applyRuntimeSpeed,
                pitch = segment.applyRuntimePitch
            )
        }
    }

    private fun playPcmBlocking(pcm: SynthesizedPcm) {
        val sr = pcm.sampleRate.coerceIn(8000, 48000)
        val minBuf = AudioTrack.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val track = runCatching {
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
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return

        synchronized(playerLock) {
            activeAudioTrack = track
        }

        try {
            track.play()
            var offset = 0
            val chunkShorts = 2048 // ~85ms slices -> pause/skip latency < 85ms!
            while (offset < pcm.samples.size && !stopActiveOutput) {
                val toWrite = min(chunkShorts, pcm.samples.size - offset)
                val written = track.write(pcm.samples, offset, toWrite)
                if (written <= 0) break
                offset += written
            }
            // Brief natural sentence breath pause (120ms) if completed normally
            if (!stopActiveOutput) {
                Thread.sleep(140L)
            }
        } catch (_: InterruptedException) {
        } finally {
            synchronized(playerLock) {
                if (activeAudioTrack === track) activeAudioTrack = null
            }
            runCatching {
                track.stop()
                track.release()
            }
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

    private fun pruneTtsCache() {
        val files = ttsCacheDir.listFiles()?.filter { it.isFile } ?: return
        var sum = files.sumOf { it.length() }
        val cap = 45L * 1024L * 1024L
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
        private val BLOCK_BREAK_RE = Regex("(?i)</?(?:p|div|h[1-6]|li|blockquote|pre|tr|br|hr)[^>]*>")
        private val RUBY_RT_RE = Regex("(?is)<r[tp][^>]*>.*?</r[tp]>")
        private val SCRIPT_STYLE_RE = Regex("(?is)<(?:script|style)[^>]*>.*?</(?:script|style)>")
        private val ANY_TAG_RE = Regex("<[^>]+>")
        private val SENTENCE_SPLIT_RE = Regex("(?<=[。！？!?；;…])[\"'”’）)]*\\s*|(?<=\\.)[\"'”’)]+\\s+|(?<=\\.)\\s+(?=[A-ZА-ЯЁ\"'“‘¡¿])")

        /**
         * Splits chapter HTML into crisp, natural-length sentences matching visual reading order.
         */
        fun extractChapterSentences(html: String): List<String> {
            if (html.isBlank()) return emptyList()
            val noRuby = RUBY_RT_RE.replace(SCRIPT_STYLE_RE.replace(html, " "), "")
            val withNewlines = BLOCK_BREAK_RE.replace(noRuby, "\n")
            val decoded = ANY_TAG_RE.replace(withNewlines, "")
                .replace("&nbsp;", " ")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'")
                .replace("&ldquo;", "“")
                .replace("&rdquo;", "”")
                .replace("&mdash;", "—")
                .replace("&ndash;", "–")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")

            val out = ArrayList<String>(128)
            for (para in decoded.lines()) {
                val cleanPara = para.replace(Regex("\\s+"), " ").trim()
                if (cleanPara.isEmpty()) continue
                // Skip pure decorative divider lines like "***" or "---"
                if (!cleanPara.any { it.isLetterOrDigit() }) continue

                val pieces = SENTENCE_SPLIT_RE.split(cleanPara)
                var pending = ""
                for (rawPiece in pieces) {
                    val p = rawPiece.trim()
                    if (p.isEmpty()) continue
                    pending = if (pending.isEmpty()) p else "$pending $p"
                    // Merge tiny abbreviations ("Mr.", "Dr.") with next piece; split if > 170 chars
                    if (pending.length >= 6 && !pending.endsWith("Mr.", true) &&
                        !pending.endsWith("Mrs.", true) && !pending.endsWith("Dr.", true)
                    ) {
                        appendChunked(out, pending)
                        pending = ""
                    }
                }
                if (pending.isNotEmpty()) {
                    appendChunked(out, pending)
                }
            }
            return out
        }

        private fun appendChunked(dest: MutableList<String>, text: String) {
            if (text.length <= 180) {
                dest.add(text)
                return
            }
            // Gracefully split overly long run-on sentences at commas so TTS latency stays < 250ms
            val subParts = text.split(Regex("(?<=[，,、：:])\\s*"))
            val buf = StringBuilder()
            for (sp in subParts) {
                if (buf.length + sp.length > 160 && buf.isNotEmpty()) {
                    dest.add(buf.toString().trim())
                    buf.clear()
                }
                if (buf.isNotEmpty() && sp.firstOrNull()?.code?.let { it < 128 } == true) {
                    buf.append(' ')
                }
                buf.append(sp)
            }
            if (buf.isNotEmpty()) dest.add(buf.toString().trim())
        }
    }
}
