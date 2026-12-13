package com.lingoreader.app.tts

import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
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

enum class OnnxArchType(val label: String, val supportsZeroShotCloning: Boolean) {
    ZIPVOICE("ZipVoice 零样本克隆", true),
    POCKET("Pocket-TTS 零样本克隆", true),
    KOKORO("Kokoro 多语种 (onnx+bin)", false),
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

/**
 * Thread-safe C++ Sherpa-ONNX wrapper supporting Kokoro (.onnx + voices.bin), Piper/VITS/MeloTTS (.onnx),
 * Matcha-TTS, and On-Device Zero-Shot Voice Cloning (ZipVoice & Pocket-TTS with reference audio conditioning).
 */
class SherpaOnnxEngine {

    private val mutex = Mutex()
    private var loadedModelDir: String = ""
    private var activeTts: OfflineTts? = null
    private var activeArch: OnnxArchType? = null

    @Volatile
    private var abortGeneration = false

    // Cache decoded reference prompt audio in memory so consecutive sentences clone with 0 disk I/O
    private var cachedRefPath: String = ""
    private var cachedRefAudio: DecodedMonoAudio? = null

    fun requestAbortCurrentSynthesis() {
        abortGeneration = true
    }

    suspend fun release() = withContext(Dispatchers.IO) {
        abortGeneration = true
        mutex.withLock {
            runCatching { activeTts?.release() }
            activeTts = null
            activeArch = null
            loadedModelDir = ""
        }
    }

    suspend fun synthesize(
        modelDir: File,
        text: String,
        speed: Float,
        speakerId: Int = 0,
        referenceWavFile: File? = null,
        referencePromptText: String = ""
    ): SynthesizedPcm? = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (cleanText.isEmpty() || !modelDir.exists()) return@withContext null

        mutex.withLock {
            abortGeneration = false
            try {
                val canonical = modelDir.canonicalPath
                if (activeTts == null || loadedModelDir != canonical) {
                    runCatching { activeTts?.release() }
                    activeTts = null
                    val spec = inspectAndBuildConfig(modelDir) ?: return@withLock null
                    val created = OfflineTts(assetManager = null, config = spec.config)
                    activeTts = created
                    activeArch = spec.arch
                    loadedModelDir = canonical
                }

                val tts = activeTts ?: return@withLock null
                val arch = activeArch ?: OnnxArchType.VITS_PIPER
                val safeSpeed = speed.coerceIn(0.5f, 2.5f)
                val maxSid = (tts.numSpeakers() - 1).coerceAtLeast(0)
                val safeSid = speakerId.coerceIn(0, maxSid)

                val generated = if (arch.supportsZeroShotCloning &&
                    referenceWavFile != null &&
                    referenceWavFile.exists()
                ) {
                    val refAudio = loadReferenceAudioCached(referenceWavFile)
                    if (refAudio != null && refAudio.samples.isNotEmpty()) {
                        val genCfg = GenerationConfig(
                            silenceScale = 0.2f,
                            speed = safeSpeed,
                            sid = safeSid,
                            referenceAudio = refAudio.samples,
                            referenceSampleRate = refAudio.sampleRate,
                            referenceText = referencePromptText.ifBlank { "你好，很高兴为您朗读这段精彩的故事。" },
                            numSteps = if (arch == OnnxArchType.ZIPVOICE) 4 else 5
                        )
                        tts.generateWithConfigAndCallback(cleanText, genCfg) {
                            if (abortGeneration) 0 else 1
                        }
                    } else {
                        tts.generateWithCallback(cleanText, safeSid, safeSpeed) {
                            if (abortGeneration) 0 else 1
                        }
                    }
                } else {
                    tts.generateWithCallback(cleanText, safeSid, safeSpeed) {
                        if (abortGeneration) 0 else 1
                    }
                }

                if (abortGeneration || generated.samples.isEmpty()) return@withLock null
                val floatSamples = generated.samples
                val shorts = ShortArray(floatSamples.size) { i ->
                    (floatSamples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                }
                SynthesizedPcm(samples = shorts, sampleRate = generated.sampleRate.coerceAtLeast(16000))
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun loadReferenceAudioCached(wavFile: File): DecodedMonoAudio? {
        val path = wavFile.absolutePath
        if (path == cachedRefPath && cachedRefAudio != null) return cachedRefAudio
        val decoded = VoiceAudioUtils.readWavFile(wavFile)
        if (decoded != null) {
            cachedRefPath = path
            cachedRefAudio = decoded
        }
        return decoded
    }

    companion object {
        /**
         * Auto-detects any Sherpa-ONNX / Piper / Kokoro / VITS / MeloTTS / Matcha / ZipVoice / Pocket-TTS
         * directory layout so users can import raw .onnx + .bin/.txt or .tar.bz2/.zip packs effortlessly.
         */
        fun inspectAndBuildConfig(rootDir: File): DetectedOnnxSpec? {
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

            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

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

            // 3. Check Kokoro-82M (model.onnx + voices.bin)
            val voicesBin = allFiles.firstOrNull {
                it.name.equals("voices.bin", true) ||
                    (it.name.endsWith(".bin", true) && it.length() > 64 * 1024L)
            }
            if (voicesBin != null && tokensFile.isNotEmpty()) {
                val mainOnnx = choosePrimaryOnnx(onnxFiles)
                val joinedLexicons = lexiconFiles.joinToString(",") { it.absolutePath }
                val cfg = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        kokoro = OfflineTtsKokoroModelConfig(
                            model = mainOnnx.absolutePath,
                            voices = voicesBin.absolutePath,
                            tokens = tokensFile,
                            dataDir = espeakDir,
                            lexicon = joinedLexicons,
                            dictDir = dictDir
                        ),
                        numThreads = threads,
                        provider = "cpu"
                    ),
                    ruleFsts = fstFiles
                )
                return DetectedOnnxSpec(OnnxArchType.KOKORO, cfg, "Kokoro 多语种离线神经语音 (.onnx+.bin)")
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
                        provider = "cpu"
                    ),
                    ruleFsts = fstFiles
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
                    provider = "cpu"
                ),
                ruleFsts = fstFiles
            )
            return DetectedOnnxSpec(OnnxArchType.VITS_PIPER, cfg, "VITS / Piper 离线神经语音 (.onnx)")
        }

        private fun choosePrimaryOnnx(onnxFiles: List<File>): File {
            // Prefer int8 quantized model on mobile CPU when both fp32 and int8 exist in the archive
            return onnxFiles.firstOrNull { it.name.contains("int8", ignoreCase = true) }
                ?: onnxFiles.maxByOrNull { it.length() }!!
        }
    }
}
