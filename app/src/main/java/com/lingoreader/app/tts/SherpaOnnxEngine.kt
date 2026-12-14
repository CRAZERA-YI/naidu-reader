package com.lingoreader.app.tts

import android.app.ActivityManager
import android.content.Context
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsZipVoiceModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

enum class OnnxArchType(val label: String, val supportsZeroShotCloning: Boolean) {
    ZIPVOICE("ZipVoice 零样本克隆", true),
    POCKET("Pocket-TTS 零样本克隆", true),
    KOKORO("Kokoro 多语高拟真 (24kHz)", false),
    KITTEN("KittenTTS 超清轻量 (24kHz)", false),
    MATCHA("Matcha-TTS", false),
    VITS_PIPER("VITS / Piper / MeloTTS", false)
}

data class DetectedOnnxSpec(
    val arch: OnnxArchType,
    val config: OfflineTtsConfig,
    val summary: String
)

data class SynthesizedPcm(
    val samples: ShortArray,
    val sampleRate: Int
)

data class WorkerThreadPlan(
    val primaryThreads: Int,
    val preloadThreads: Int,
    val dualWorkerEnabled: Boolean
)

/**
 * Dual-session thread-safe C++ Sherpa-ONNX wrapper supporting Kokoro (.onnx + voices.bin),
 * Piper/VITS/MeloTTS (.onnx), Matcha-TTS, and On-Device Zero-Shot Voice Cloning (ZipVoice & Pocket-TTS).
 * Uses an independent Primary session (streaming playback) + Preload session (background chapter turbo-cache)
 * on devices with >= 6 cores & >= 3.5 GB RAM.
 */
class SherpaOnnxEngine(context: Context? = null) {

    private val workerPlan: WorkerThreadPlan = computeWorkerThreadPlan(
        availableCores = Runtime.getRuntime().availableProcessors(),
        totalRamBytes = queryTotalRamBytes(context)
    )

    val supportsDualWorker: Boolean
        get() = workerPlan.dualWorkerEnabled

    private val primaryMutex = Mutex()
    private var primaryModelDir: String = ""
    private var primaryTts: OfflineTts? = null
    private var primaryArch: OnnxArchType? = null
    private var primaryHasEspeak: Boolean = false

    private val preloadMutex = Mutex()
    private var preloadModelDir: String = ""
    private var preloadTts: OfflineTts? = null
    private var preloadArch: OnnxArchType? = null
    private var preloadHasEspeak: Boolean = false

    @Volatile
    private var abortPrimary = false

    @Volatile
    private var abortPreload = false

    // Cache decoded reference prompt audio in memory so consecutive sentences clone with 0 disk I/O
    private val refLock = Any()
    private var cachedRefPath: String = ""
    private var cachedRefAudio: DecodedMonoAudio? = null

    fun requestAbortPrimarySynthesis() {
        abortPrimary = true
    }

    fun requestAbortPreloadSynthesis() {
        abortPreload = true
    }

    fun requestAbortCurrentSynthesis() {
        abortPrimary = true
        abortPreload = true
    }

    suspend fun releasePreloadSession() = withContext(Dispatchers.IO) {
        abortPreload = true
        preloadMutex.withLock {
            runCatching { preloadTts?.release() }
            preloadTts = null
            preloadArch = null
            preloadModelDir = ""
        }
    }

    suspend fun release() = withContext(Dispatchers.IO) {
        requestAbortCurrentSynthesis()
        primaryMutex.withLock {
            runCatching { primaryTts?.release() }
            primaryTts = null
            primaryArch = null
            primaryModelDir = ""
        }
        preloadMutex.withLock {
            runCatching { preloadTts?.release() }
            preloadTts = null
            preloadArch = null
            preloadModelDir = ""
        }
    }

    /**
     * Pre-warms Primary ONNX Runtime session on a background dispatcher
     * so tapping "AI 听书" begins speaking immediately.
     */
    suspend fun warmUp(modelDir: File): Boolean = withContext(Dispatchers.IO) {
        if (!modelDir.exists()) return@withContext false
        primaryMutex.withLock {
            runCatching {
                ensurePrimaryModelLoadedLocked(modelDir) != null
            }.getOrDefault(false)
        }
    }

    /**
     * Pre-warms the independent Preload ONNX session when device resources permit dual-worker inference.
     */
    suspend fun warmUpPreloadWorker(modelDir: File): Boolean = withContext(Dispatchers.IO) {
        if (!supportsDualWorker || !modelDir.exists()) return@withContext false
        preloadMutex.withLock {
            runCatching {
                ensurePreloadModelLoadedLocked(modelDir) != null
            }.getOrDefault(false)
        }
    }

    suspend fun synthesize(
        modelDir: File,
        text: String,
        speed: Float,
        speakerId: Int = 0,
        voiceProfile: VoiceProfile? = null,
        @Suppress("UNUSED_PARAMETER") detectedLangCode: String = "",
        referenceWavFile: File? = null,
        referencePromptText: String = ""
    ): SynthesizedPcm? = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (cleanText.isEmpty() || !modelDir.exists()) return@withContext null

        primaryMutex.withLock {
            abortPrimary = false
            try {
                val (tts, arch) = ensurePrimaryModelLoadedLocked(modelDir) ?: return@withLock null
                val inputText = prepareInputText(arch, primaryHasEspeak, cleanText)
                val genCfg = buildGenerationConfigLocked(
                    arch = arch,
                    numSpeakers = tts.numSpeakers().coerceAtLeast(1),
                    requestedSpeed = speed,
                    speakerId = speakerId,
                    voiceProfile = voiceProfile,
                    referenceWavFile = referenceWavFile,
                    referencePromptText = referencePromptText
                )
                val generated = tts.generateWithConfigAndCallback(inputText, genCfg) {
                    if (abortPrimary) 0 else 1
                }
                if (abortPrimary || generated.samples.isEmpty()) return@withLock null
                val sr = generated.sampleRate.coerceAtLeast(16000)
                val shorts = trimAndFadePcm(generated.samples, sr, headMs = 15, tailMs = 25)
                if (shorts.isEmpty()) return@withLock null
                SynthesizedPcm(samples = shorts, sampleRate = sr)
            } catch (_: Throwable) {
                null
            }
        }
    }

    /**
     * Synthesizes one sentence into merged chunk-trimmed PCM using the dedicated Preload session
     * (100% concurrent with Primary streaming playback on multi-core devices).
     */
    suspend fun synthesizeForPreload(
        modelDir: File,
        text: String,
        speed: Float,
        speakerId: Int = 0,
        voiceProfile: VoiceProfile? = null,
        @Suppress("UNUSED_PARAMETER") detectedLangCode: String = "",
        referenceWavFile: File? = null,
        referencePromptText: String = ""
    ): SynthesizedPcm? = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (cleanText.isEmpty() || !modelDir.exists()) return@withContext null

        if (supportsDualWorker) {
            preloadMutex.withLock {
                abortPreload = false
                synthesizeMergedChunksLocked(
                    loader = { ensurePreloadModelLoadedLocked(modelDir) },
                    hasEspeak = { preloadHasEspeak },
                    shouldAbort = { abortPreload },
                    cleanText = cleanText,
                    speed = speed,
                    speakerId = speakerId,
                    voiceProfile = voiceProfile,
                    referenceWavFile = referenceWavFile,
                    referencePromptText = referencePromptText
                )
            }
        } else {
            primaryMutex.withLock {
                abortPreload = false
                synthesizeMergedChunksLocked(
                    loader = { ensurePrimaryModelLoadedLocked(modelDir) },
                    hasEspeak = { primaryHasEspeak },
                    shouldAbort = { abortPreload || abortPrimary },
                    cleanText = cleanText,
                    speed = speed,
                    speakerId = speakerId,
                    voiceProfile = voiceProfile,
                    referenceWavFile = referenceWavFile,
                    referencePromptText = referencePromptText
                )
            }
        }
    }

    private fun prepareInputText(arch: OnnxArchType, hasEspeak: Boolean, text: String): String {
        // Lexicon-only Chinese VITS/Piper models lowercase keys in InitLexicon; normalize ASCII case to avoid OOV
        return if (arch == OnnxArchType.VITS_PIPER && !hasEspeak) text.lowercase() else text
    }

    private fun synthesizeMergedChunksLocked(
        loader: () -> Pair<OfflineTts, OnnxArchType>?,
        hasEspeak: () -> Boolean,
        shouldAbort: () -> Boolean,
        cleanText: String,
        speed: Float,
        speakerId: Int,
        voiceProfile: VoiceProfile?,
        referenceWavFile: File?,
        referencePromptText: String
    ): SynthesizedPcm? {
        return try {
            val (tts, arch) = loader() ?: return null
            val inputText = prepareInputText(arch, hasEspeak(), cleanText)
            val sr = tts.sampleRate().coerceAtLeast(16000)
            val genCfg = buildGenerationConfigLocked(
                arch = arch,
                numSpeakers = tts.numSpeakers().coerceAtLeast(1),
                requestedSpeed = speed,
                speakerId = speakerId,
                voiceProfile = voiceProfile,
                referenceWavFile = referenceWavFile,
                referencePromptText = referencePromptText
            )
            val chunks = ArrayList<ShortArray>(6)
            tts.generateWithConfigAndCallback(inputText, genCfg) { chunkFloats ->
                if (shouldAbort()) return@generateWithConfigAndCallback 0
                if (chunkFloats.isNotEmpty()) {
                    val shorts = trimAndFadePcm(chunkFloats, sr, headMs = 8, tailMs = 14)
                    if (shorts.isNotEmpty()) {
                        chunks.add(shorts)
                    }
                }
                1
            }
            if (shouldAbort() || chunks.isEmpty()) return null
            val total = chunks.sumOf { it.size }
            if (total <= 0) return null
            val merged = ShortArray(total)
            var off = 0
            for (c in chunks) {
                c.copyInto(merged, off)
                off += c.size
            }
            SynthesizedPcm(samples = merged, sampleRate = sr)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Streams synthesized PCM sub-batches immediately on the Primary worker as Sherpa-ONNX completes
     * each clause batch, cutting startup latency cleanly.
     */
    suspend fun synthesizeStreaming(
        modelDir: File,
        text: String,
        speed: Float,
        speakerId: Int = 0,
        voiceProfile: VoiceProfile? = null,
        @Suppress("UNUSED_PARAMETER") detectedLangCode: String = "",
        referenceWavFile: File? = null,
        referencePromptText: String = "",
        onChunk: (SynthesizedPcm) -> Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (cleanText.isEmpty() || !modelDir.exists()) return@withContext false

        primaryMutex.withLock {
            abortPrimary = false
            var emittedAny = false
            try {
                val (tts, arch) = ensurePrimaryModelLoadedLocked(modelDir) ?: return@withLock false
                val inputText = prepareInputText(arch, primaryHasEspeak, cleanText)
                val sr = tts.sampleRate().coerceAtLeast(16000)
                val genCfg = buildGenerationConfigLocked(
                    arch = arch,
                    numSpeakers = tts.numSpeakers().coerceAtLeast(1),
                    requestedSpeed = speed,
                    speakerId = speakerId,
                    voiceProfile = voiceProfile,
                    referenceWavFile = referenceWavFile,
                    referencePromptText = referencePromptText
                )
                tts.generateWithConfigAndCallback(inputText, genCfg) { chunkFloats ->
                    if (abortPrimary) return@generateWithConfigAndCallback 0
                    if (chunkFloats.isNotEmpty()) {
                        val shorts = trimAndFadePcm(chunkFloats, sr, headMs = 8, tailMs = 14)
                        if (shorts.isNotEmpty()) {
                            emittedAny = true
                            val keepGoing = onChunk(SynthesizedPcm(samples = shorts, sampleRate = sr))
                            if (!keepGoing || abortPrimary) {
                                return@generateWithConfigAndCallback 0
                            }
                        }
                    }
                    1
                }
                emittedAny
            } catch (_: Throwable) {
                emittedAny
            }
        }
    }

    private fun ensurePrimaryModelLoadedLocked(modelDir: File): Pair<OfflineTts, OnnxArchType>? {
        val canonical = modelDir.canonicalPath
        if (primaryTts == null || primaryModelDir != canonical) {
            runCatching { primaryTts?.release() }
            primaryTts = null
            val spec = inspectAndBuildConfig(modelDir, workerPlan.primaryThreads) ?: return null
            val created = createOfflineTtsSafe(spec)
            primaryTts = created
            primaryArch = spec.arch
            primaryHasEspeak = spec.config.model.vits.dataDir.isNotBlank()
            primaryModelDir = canonical
        }
        val tts = primaryTts ?: return null
        val arch = primaryArch ?: OnnxArchType.VITS_PIPER
        return tts to arch
    }

    private fun ensurePreloadModelLoadedLocked(modelDir: File): Pair<OfflineTts, OnnxArchType>? {
        val canonical = modelDir.canonicalPath
        if (preloadTts == null || preloadModelDir != canonical) {
            runCatching { preloadTts?.release() }
            preloadTts = null
            val thr = workerPlan.preloadThreads.coerceAtLeast(2)
            val spec = inspectAndBuildConfig(modelDir, thr) ?: return null
            val created = createOfflineTtsSafe(spec)
            preloadTts = created
            preloadArch = spec.arch
            preloadHasEspeak = spec.config.model.vits.dataDir.isNotBlank()
            preloadModelDir = canonical
        }
        val tts = preloadTts ?: return null
        val arch = preloadArch ?: OnnxArchType.VITS_PIPER
        return tts to arch
    }

    private fun createOfflineTtsSafe(spec: DetectedOnnxSpec): OfflineTts {
        return try {
            OfflineTts(assetManager = null, config = spec.config)
        } catch (err: Throwable) {
            if (spec.config.model.provider != "cpu") {
                val fallbackConfig = spec.config.copy(
                    model = spec.config.model.copy(provider = "cpu")
                )
                OfflineTts(assetManager = null, config = fallbackConfig)
            } else {
                throw err
            }
        }
    }

    private fun buildGenerationConfigLocked(
        arch: OnnxArchType,
        numSpeakers: Int,
        requestedSpeed: Float,
        speakerId: Int,
        voiceProfile: VoiceProfile?,
        referenceWavFile: File?,
        referencePromptText: String
    ): GenerationConfig {
        val safeSpeed = computeSynthesisSpeed(requestedSpeed)
        val safeSid = resolveSpeakerId(arch, numSpeakers, speakerId, voiceProfile)
            .coerceIn(0, (numSpeakers - 1).coerceAtLeast(0))

        if (arch.supportsZeroShotCloning &&
            referenceWavFile != null &&
            referenceWavFile.exists()
        ) {
            val refAudio = loadReferenceAudioCached(referenceWavFile)
            if (refAudio != null && refAudio.samples.isNotEmpty()) {
                return GenerationConfig(
                    silenceScale = 0.25f,
                    speed = safeSpeed,
                    sid = safeSid,
                    referenceAudio = refAudio.samples,
                    referenceSampleRate = refAudio.sampleRate,
                    referenceText = referencePromptText.ifBlank { "你好，很高兴为您朗读这段精彩的故事。" },
                    numSteps = if (arch == OnnxArchType.ZIPVOICE) 4 else 5
                )
            }
        }
        return GenerationConfig(
            silenceScale = 0.04f,
            speed = safeSpeed,
            sid = safeSid
        )
    }

    /**
     * Trims excessive leading/trailing synthesis silence down to safe consonant margins,
     * gently balances quiet speaker RMS loudness without clipping, and applies a 5ms linear fade-in/out.
     */
    private fun trimAndFadePcm(
        floatSamples: FloatArray,
        sampleRate: Int,
        headMs: Int = 15,
        tailMs: Int = 25
    ): ShortArray {
        val total = floatSamples.size
        if (total == 0) return ShortArray(0)

        val threshold = 0.009f
        var firstActive = -1
        var lastActive = -1
        for (i in 0 until total) {
            if (abs(floatSamples[i]) > threshold) {
                firstActive = i
                break
            }
        }
        for (i in total - 1 downTo 0) {
            if (abs(floatSamples[i]) > threshold) {
                lastActive = i
                break
            }
        }

        val startIdx: Int
        val endIdx: Int
        if (firstActive in 0..lastActive) {
            val headMargin = (sampleRate * headMs / 1000).coerceAtLeast(160)
            val tailMargin = (sampleRate * tailMs / 1000).coerceAtLeast(180)
            startIdx = (firstActive - headMargin).coerceAtLeast(0)
            endIdx = (lastActive + tailMargin + 1).coerceAtMost(total)
        } else {
            startIdx = 0
            endIdx = total
        }

        val len = (endIdx - startIdx).coerceAtLeast(0)
        if (len == 0) return ShortArray(0)

        var sumSq = 0.0
        var peak = 0f
        for (i in 0 until len) {
            val s = floatSamples[startIdx + i]
            val a = abs(s)
            if (a > peak) peak = a
            sumSq += s.toDouble() * s.toDouble()
        }
        val rms = sqrt((sumSq / len.toDouble()).toFloat())
        val gain = if (rms in 0.02f..0.135f && peak > 0.001f) {
            minOf(0.145f / rms, 1.55f, 0.92f / peak)
        } else {
            1.0f
        }

        val fadeSamples = (sampleRate / 200).coerceAtMost(len / 4) // 5ms
        val out = ShortArray(len)
        for (i in 0 until len) {
            var v = floatSamples[startIdx + i] * gain
            if (fadeSamples > 0) {
                if (i < fadeSamples) {
                    v *= i.toFloat() / fadeSamples.toFloat()
                } else if (i >= len - fadeSamples) {
                    v *= (len - 1 - i).toFloat() / fadeSamples.toFloat()
                }
            }
            out[i] = (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        return out
    }

    private fun resolveSpeakerId(
        arch: OnnxArchType,
        numSpeakers: Int,
        fallbackSid: Int,
        voice: VoiceProfile?
    ): Int {
        if (voice == null) return fallbackSid
        if (arch == OnnxArchType.KITTEN && numSpeakers > 1) {
            return (voice.kokoroSpeakerId.coerceAtLeast(0)) % numSpeakers
        }
        if (arch != OnnxArchType.KOKORO) return fallbackSid
        return when {
            // Built-in 3-speaker Chinese Kokoro-82M Pack (0=晓晓, 1=云希, 2=云健)
            numSpeakers == 3 -> voice.kokoroSpeakerId.coerceIn(0, 2)
            // Full 54-speaker Kokoro v1.0 Pack
            numSpeakers in 50..60 -> if (voice.kokoroV10Sid >= 0) voice.kokoroV10Sid else voice.kokoroSpeakerId
            // 103-speaker Kokoro v1.1-zh LongMao Pack
            numSpeakers >= 95 -> if (voice.kokoroV11Sid >= 0) voice.kokoroV11Sid else voice.kokoroSpeakerId
            else -> fallbackSid
        }
    }

    private fun loadReferenceAudioCached(wavFile: File): DecodedMonoAudio? {
        val path = wavFile.absolutePath
        synchronized(refLock) {
            if (path == cachedRefPath && cachedRefAudio != null) return cachedRefAudio
        }
        val decoded = VoiceAudioUtils.readWavFile(wavFile)
        if (decoded != null) {
            synchronized(refLock) {
                cachedRefPath = path
                cachedRefAudio = decoded
            }
        }
        return decoded
    }

    companion object {
        private fun queryTotalRamBytes(context: Context?): Long {
            if (context == null) return 0L
            return runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                    ?: return@runCatching 0L
                val info = ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                info.totalMem
            }.getOrDefault(0L)
        }

        fun computeWorkerThreadPlan(availableCores: Int, totalRamBytes: Long): WorkerThreadPlan {
            return if (availableCores >= 6 && totalRamBytes >= 3_500_000_000L) {
                WorkerThreadPlan(
                    primaryThreads = 4,
                    preloadThreads = 3,
                    dualWorkerEnabled = true
                )
            } else {
                WorkerThreadPlan(
                    primaryThreads = availableCores.coerceIn(2, 4),
                    preloadThreads = 0,
                    dualWorkerEnabled = false
                )
            }
        }

        /**
         * Clamps neural ONNX duration synthesis speed to [0.80f..1.15f] so phonemes & neutral tones
         * are always clearly articulated. Any higher playback speed (up to 2.5x) is applied pitch-preserved
         * in AudioTrack's built-in Sonic time-stretcher.
         */
        fun computeSynthesisSpeed(requestedSpeed: Float): Float {
            return requestedSpeed.coerceIn(0.80f, 1.15f)
        }

        /**
         * Auto-detects any Sherpa-ONNX / Piper / Kokoro / VITS / MeloTTS / Matcha / ZipVoice / Pocket-TTS
         * directory layout so users can import raw .onnx + .bin/.txt or .tar.bz2/.zip packs effortlessly.
         */
        fun inspectAndBuildConfig(rootDir: File, threadsOverride: Int? = null): DetectedOnnxSpec? {
            if (!rootDir.exists()) return null
            val allFiles = rootDir.walkTopDown().filter { it.isFile }.toList()
            val allDirs = rootDir.walkTopDown().filter { it.isDirectory }.toList()

            val onnxFiles = allFiles.filter { it.name.endsWith(".onnx", ignoreCase = true) }
            if (onnxFiles.isEmpty()) return null

            val espeakDir = allDirs.firstOrNull { it.name.equals("espeak-ng-data", ignoreCase = true) }
                ?.absolutePath.orEmpty()
            val dictDir = allDirs.firstOrNull {
                it.name.equals("dict", ignoreCase = true) && File(it, "jieba.dict.utf8").exists()
            }?.absolutePath ?: allDirs.firstOrNull { it.name.equals("dict", ignoreCase = true) }
                ?.absolutePath.orEmpty()

            val tokensFile = allFiles.firstOrNull { it.name.equals("tokens.txt", ignoreCase = true) }
                ?.absolutePath.orEmpty()
            val lexiconFiles = allFiles.filter {
                it.name.startsWith("lexicon", ignoreCase = true) && it.name.endsWith(".txt", ignoreCase = true)
            }.sortedBy { it.name.length }
            val fstFiles = allFiles.filter { it.name.endsWith(".fst", ignoreCase = true) }
                .joinToString(",") { it.absolutePath }

            val threads = (threadsOverride ?: Runtime.getRuntime().availableProcessors()).coerceIn(2, 4)

            // 1. Check Pocket-TTS (Zero-Shot Cloning)
            val lmFlow = onnxFiles.firstOrNull { it.name.contains("lm_flow", true) }
            val lmMain = onnxFiles.firstOrNull { it.name.contains("lm_main", true) }
            val textCond = onnxFiles.firstOrNull { it.name.contains("text_conditioner", true) }
            val vocabJson = allFiles.firstOrNull { it.name.equals("vocab.json", true) }
            val scoresJson = allFiles.firstOrNull { it.name.equals("token_scores.json", true) }
            if (lmFlow != null && lmMain != null && textCond != null && vocabJson != null && scoresJson != null) {
                val enc = onnxFiles.firstOrNull { it.name.contains("encoder", true) } ?: return null
                val dec = onnxFiles.firstOrNull { it.name.contains("decoder", true) } ?: return null
                val cfg = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        pocket = OfflineTtsPocketModelConfig(
                            lmFlow = lmFlow.absolutePath,
                            lmMain = lmMain.absolutePath,
                            encoder = enc.absolutePath,
                            decoder = dec.absolutePath,
                            textConditioner = textCond.absolutePath,
                            vocabJson = vocabJson.absolutePath,
                            tokenScoresJson = scoresJson.absolutePath
                        ),
                        numThreads = threads,
                        provider = "cpu"
                    )
                )
                return DetectedOnnxSpec(OnnxArchType.POCKET, cfg, "Pocket-TTS 离线零样本克隆引擎")
            }

            // 2. Check ZipVoice (Zero-Shot Bilingual ZH/EN Cloning)
            val zipEnc = onnxFiles.firstOrNull {
                it.name.contains("encoder", true) && !it.name.contains("speaker", true)
            }
            val zipDec = onnxFiles.firstOrNull { it.name.contains("decoder", true) }
            val vocoder = onnxFiles.firstOrNull {
                it.name.contains("vocos", true) || it.name.contains("vocoder", true) || it.name.contains("hifigan", true)
            }
            if (zipEnc != null && zipDec != null && vocoder != null && tokensFile.isNotEmpty()) {
                val cfg = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        zipvoice = OfflineTtsZipVoiceModelConfig(
                            tokens = tokensFile,
                            encoder = zipEnc.absolutePath,
                            decoder = zipDec.absolutePath,
                            vocoder = vocoder.absolutePath,
                            dataDir = espeakDir,
                            lexicon = lexiconFiles.firstOrNull()?.absolutePath.orEmpty()
                        ),
                        numThreads = threads,
                        provider = "cpu"
                    ),
                    ruleFsts = fstFiles
                )
                return DetectedOnnxSpec(OnnxArchType.ZIPVOICE, cfg, "ZipVoice 中英离线零样本克隆引擎")
            }

            // 3. Check KittenTTS (small voices.bin < 128 KB + model.fp16.onnx / model.onnx + tokens.txt)
            val voicesBin = allFiles.firstOrNull {
                it.name.equals("voices.bin", true) ||
                    (it.name.endsWith(".bin", true) && it.length() > 2048L && !it.name.equals("speaker.bin", true))
            }
            if (voicesBin != null && voicesBin.length() in 2048L..(128 * 1024L) && tokensFile.isNotEmpty()) {
                val mainOnnx = choosePrimaryOnnx(onnxFiles)
                val joinedLexicons = lexiconFiles.joinToString(",") { it.absolutePath }
                val cfg = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        kitten = OfflineTtsKittenModelConfig(
                            model = mainOnnx.absolutePath,
                            voices = voicesBin.absolutePath,
                            tokens = tokensFile,
                            dataDir = espeakDir,
                            lengthScale = 1.0f,
                            lexicon = joinedLexicons
                        ),
                        numThreads = threads,
                        provider = preferredProviderFor(mainOnnx, OnnxArchType.KITTEN)
                    ),
                    silenceScale = 0.04f
                )
                return DetectedOnnxSpec(OnnxArchType.KITTEN, cfg, "KittenTTS 24kHz 超清轻量语音")
            }

            // 4. Check Kokoro-82M (model.onnx + voices.bin > 128 KB)
            if (voicesBin != null && voicesBin.length() > 128 * 1024L && tokensFile.isNotEmpty()) {
                val mainOnnx = choosePrimaryOnnx(onnxFiles)
                val orderedLexicons = lexiconFiles.sortedBy {
                    when {
                        it.name.contains("us-en", true) -> 0
                        it.name.contains("gb-en", true) -> 1
                        it.name.contains("zh", true) -> 2
                        else -> 3
                    }
                }.joinToString(",") { it.absolutePath }
                val cfg = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        kokoro = OfflineTtsKokoroModelConfig(
                            model = mainOnnx.absolutePath,
                            voices = voicesBin.absolutePath,
                            tokens = tokensFile,
                            dataDir = espeakDir,
                            lexicon = orderedLexicons,
                            dictDir = dictDir
                        ),
                        numThreads = threads,
                        provider = preferredProviderFor(mainOnnx, OnnxArchType.KOKORO)
                    ),
                    ruleFsts = fstFiles,
                    silenceScale = 0.04f
                )
                return DetectedOnnxSpec(OnnxArchType.KOKORO, cfg, "Kokoro-82M 24kHz 多语高拟真神经语音")
            }

            // 4. Check Matcha-TTS (acoustic + vocoder)
            val acoustic = onnxFiles.firstOrNull {
                it.name.contains("acoustic", true) || it.name.contains("steps", true)
            }
            if (acoustic != null && vocoder != null && tokensFile.isNotEmpty()) {
                val cfg = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        matcha = OfflineTtsMatchaModelConfig(
                            acousticModel = acoustic.absolutePath,
                            vocoder = vocoder.absolutePath,
                            lexicon = lexiconFiles.firstOrNull()?.absolutePath.orEmpty(),
                            tokens = tokensFile,
                            dataDir = espeakDir,
                            dictDir = dictDir
                        ),
                        numThreads = threads,
                        provider = preferredProviderFor(acoustic, OnnxArchType.MATCHA)
                    ),
                    ruleFsts = fstFiles,
                    silenceScale = 0.04f
                )
                return DetectedOnnxSpec(OnnxArchType.MATCHA, cfg, "Matcha-TTS 离线神经语音")
            }

            // 5. VITS / Piper / MeloTTS
            if (tokensFile.isEmpty()) return null
            val mainOnnx = choosePrimaryOnnx(onnxFiles)
            val cfg = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = mainOnnx.absolutePath,
                        lexicon = lexiconFiles.firstOrNull()?.absolutePath.orEmpty(),
                        tokens = tokensFile,
                        dataDir = espeakDir,
                        dictDir = dictDir
                    ),
                    numThreads = threads,
                    provider = preferredProviderFor(mainOnnx, OnnxArchType.VITS_PIPER)
                ),
                ruleFsts = fstFiles,
                silenceScale = 0.04f
            )
            return DetectedOnnxSpec(OnnxArchType.VITS_PIPER, cfg, "VITS / Piper 离线神经语音 (.onnx)")
        }

        private fun preferredProviderFor(onnxFile: File, arch: OnnxArchType): String {
            // Pure FP32 Conv-heavy architectures (Matcha / Kitten) accelerate cleanly on XNNPACK,
            // whereas dynamic INT8 models run faster on native ARM64 MLAS CPU without EP layout thrashing.
            val isFp32FastConv = (arch == OnnxArchType.MATCHA || arch == OnnxArchType.KITTEN) &&
                !onnxFile.name.contains("int8", ignoreCase = true)
            return if (isFp32FastConv) "xnnpack" else "cpu"
        }

        private fun choosePrimaryOnnx(onnxFiles: List<File>): File {
            // Prefer int8 quantized model on mobile CPU when both fp32 and int8 exist in the archive
            return onnxFiles.firstOrNull { it.name.contains("int8", ignoreCase = true) }
                ?: onnxFiles.maxByOrNull { it.length() }!!
        }
    }
}
