package com.lingoreader.app.tts

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.lingoreader.app.data.prefs.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Immutable
data class VoiceProfile(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val isBuiltIn: Boolean = false,
    val language: String = "auto",
    val promptText: String = "",
    val wavPath: String = "",
    val embeddingBinPath: String = "",
    val nvpPath: String = "",
    val pitchHz: Float = 168f,
    val pitchMultiplier: Float = 1.0f,
    val kokoroSpeakerId: Int = 0,
    val kokoroV10Sid: Int = -1,
    val kokoroV11Sid: Int = -1,
    val durationSec: Float = 0f,
    val createdAt: Long = System.currentTimeMillis()
)

@Immutable
data class CatalogOnnxModel(
    val id: String,
    val title: String,
    val description: String,
    val sizeLabel: String,
    val archiveFileName: String,
    val supportsZeroShotCloning: Boolean,
    val badge: String,
    val companionVocoderFileName: String = ""
)

@Immutable
data class InstalledOnnxModel(
    val id: String,
    val name: String,
    val archLabel: String,
    val supportsZeroShotCloning: Boolean,
    val dirPath: String,
    val sizeBytes: Long,
    val isCustomImported: Boolean = false,
    val isBundled: Boolean = false
)

@Immutable
data class ModelDownloadState(
    val isDownloading: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "",
    val error: String? = null
)

sealed class ModelImportOutcome {
    data class SuccessModel(val model: InstalledOnnxModel) : ModelImportOutcome()
    data class SuccessVoice(val voice: VoiceProfile) : ModelImportOutcome()
    data class CompanionAttached(val message: String) : ModelImportOutcome()
    data class PthNeedsConversion(val fileName: String) : ModelImportOutcome()
    data class Failure(val reason: String) : ModelImportOutcome()
}

class VoiceStudioManager(
    private val context: Context,
    private val settingsRepo: SettingsRepository,
    private val sherpaEngine: SherpaOnnxEngine,
    private val scope: CoroutineScope
) {
    private val gson = Gson()
    private val rootDir = File(context.filesDir, "voices").apply { mkdirs() }
    private val profilesDir = File(rootDir, "profiles").apply { mkdirs() }
    private val modelsDir = File(rootDir, "onnx_models").apply { mkdirs() }
    private val profilesIndexFile = File(rootDir, "profiles_index.json")

    private val _voices = MutableStateFlow<List<VoiceProfile>>(BUILT_IN_VOICES)
    val voices: StateFlow<List<VoiceProfile>> = _voices.asStateFlow()

    private val _installedModels = MutableStateFlow<List<InstalledOnnxModel>>(emptyList())
    val installedModels: StateFlow<List<InstalledOnnxModel>> = _installedModels.asStateFlow()

    private val _downloadStates = MutableStateFlow<Map<String, ModelDownloadState>>(emptyMap())
    val downloadStates: StateFlow<Map<String, ModelDownloadState>> = _downloadStates.asStateFlow()

    private val downloadJobs = ConcurrentHashMap<String, Job>()
    private val builtinExtractMutex = Mutex()

    companion object {
        const val BUILTIN_FAST_ZH_MODEL_ID = "builtin_piper_zh_fast"
        const val BUILTIN_KOKORO_MODEL_ID = "builtin_kokoro_studio"
        const val SYSTEM_LIGHT_ENGINE_ID = "__SYSTEM_LIGHT__"
        private const val BUILTIN_READY_MARKER = ".ready_v150_piper"

        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

        /**
         * 2 ultra-fast lightweight built-in Chinese voices (小雅 Female + 超文 Male, ~13MB INT8 Piper).
         */
        val BUILT_IN_VOICES = listOf(
            VoiceProfile(
                id = "builtin_xiaoya_female",
                name = "小雅 · 清亮女声",
                subtitle = "默认内置 · 极速轻量女声，流畅清晰零卡顿",
                isBuiltIn = true,
                language = "zh",
                pitchHz = 212f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 0,
                kokoroV10Sid = 47,
                kokoroV11Sid = 3
            ),
            VoiceProfile(
                id = "builtin_chaowen_male",
                name = "超文 · 温润男声",
                subtitle = "默认内置 · 极速轻量男声，自然沉稳适合长篇小说",
                isBuiltIn = true,
                language = "zh",
                pitchHz = 132f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 1,
                kokoroV10Sid = 50,
                kokoroV11Sid = 59
            )
        )

        fun resolveBuiltinSubdirName(voice: VoiceProfile): String {
            return if (voice.id == "builtin_chaowen_male" || (!voice.isBuiltIn && voice.pitchHz < 165f)) {
                "chaowen"
            } else {
                "xiaoya"
            }
        }

        fun migrateLegacyVoiceId(savedVoiceId: String, availableVoiceIds: Set<String>): String {
            if (savedVoiceId in availableVoiceIds) return savedVoiceId
            if (savedVoiceId in setOf("builtin_calm_male", "builtin_yunjian", "builtin_yunyang")) {
                return "builtin_chaowen_male"
            }
            return "builtin_xiaoya_female"
        }

        /**
         * Extra voices dynamically unlocked when user downloads an extended multilingual/English pack on demand.
         */
        val EXTENDED_PRESET_VOICES = listOf(
            VoiceProfile(
                id = "builtin_warm_female",
                name = "晓伊 · 清甜少女",
                subtitle = "扩展包 · 灵动明朗女声，适合轻小说与治愈日常",
                isBuiltIn = true,
                language = "zh",
                pitchHz = 228f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 0,
                kokoroV10Sid = 48,
                kokoroV11Sid = 4
            ),
            VoiceProfile(
                id = "builtin_yunyang",
                name = "云扬 · 沉稳播音男声",
                subtitle = "扩展包 · 醇厚播音男声，适合社科纪实与非虚构",
                isBuiltIn = true,
                language = "zh",
                pitchHz = 126f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 1,
                kokoroV10Sid = 52,
                kokoroV11Sid = 66
            ),
            VoiceProfile(
                id = "builtin_xiaoni",
                name = "晓妮 · 知性柔和女声",
                subtitle = "扩展包 · 安静平实女声，适合散文随笔与伴读",
                isBuiltIn = true,
                language = "zh",
                pitchHz = 198f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 0,
                kokoroV10Sid = 46,
                kokoroV11Sid = 8
            ),
            VoiceProfile(
                id = "builtin_xiaobei",
                name = "晓北 · 亲切自然女声",
                subtitle = "扩展包 · 鲜活对话女声，适合轻松幽默叙事",
                isBuiltIn = true,
                language = "zh",
                pitchHz = 215f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 0,
                kokoroV10Sid = 45,
                kokoroV11Sid = 12
            ),
            VoiceProfile(
                id = "builtin_en_heart",
                name = "Heart · 美音温暖女声",
                subtitle = "扩展包 · 英语旗舰女声，播客级呼吸韵律",
                isBuiltIn = true,
                language = "en",
                promptText = "The warm morning sunlight streamed through the quiet library window, illuminating pages filled with timeless stories.",
                pitchHz = 196f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 0,
                kokoroV10Sid = 3,
                kokoroV11Sid = 0
            ),
            VoiceProfile(
                id = "builtin_en_bella",
                name = "Bella · 美音清亮女声",
                subtitle = "扩展包 · 美式叙事女声，适合外刊与现代小说",
                isBuiltIn = true,
                language = "en",
                promptText = "The warm morning sunlight streamed through the quiet library window, illuminating pages filled with timeless stories.",
                pitchHz = 206f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 1,
                kokoroV10Sid = 2,
                kokoroV11Sid = 1
            ),
            VoiceProfile(
                id = "builtin_en_michael",
                name = "Michael · 美音磁性男声",
                subtitle = "扩展包 · 美式醇厚男声，适合英文传记与悬疑",
                isBuiltIn = true,
                language = "en",
                promptText = "The warm morning sunlight streamed through the quiet library window, illuminating pages filled with timeless stories.",
                pitchHz = 122f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 2,
                kokoroV10Sid = 16,
                kokoroV11Sid = 1
            ),
            VoiceProfile(
                id = "builtin_en_emma",
                name = "Emma · 英音优雅女声",
                subtitle = "扩展包 · 英伦古典女声，适合古典文学原著",
                isBuiltIn = true,
                language = "en",
                promptText = "The warm morning sunlight streamed through the quiet library window, illuminating pages filled with timeless stories.",
                pitchHz = 202f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 3,
                kokoroV10Sid = 21,
                kokoroV11Sid = 2
            ),
            VoiceProfile(
                id = "builtin_en_george",
                name = "George · 英音绅士男声",
                subtitle = "扩展包 · 英式低沉男声，适合推理与历史原著",
                isBuiltIn = true,
                language = "en",
                promptText = "The warm morning sunlight streamed through the quiet library window, illuminating pages filled with timeless stories.",
                pitchHz = 118f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 4,
                kokoroV10Sid = 26,
                kokoroV11Sid = 2
            ),
            VoiceProfile(
                id = "builtin_ja_alpha",
                name = "Alpha · 日语自然女声",
                subtitle = "扩展包 · 日语清澈女声，适合日文轻小说与文学",
                isBuiltIn = true,
                language = "ja",
                promptText = "春の風が静かな図書館の窓を通り抜け、新しい物語のページがゆっくりと開かれていきます。",
                pitchHz = 214f,
                pitchMultiplier = 1.0f,
                kokoroSpeakerId = 0,
                kokoroV10Sid = 37,
                kokoroV11Sid = 3
            )
        )

        val OFFICIAL_MODEL_CATALOG = listOf(
            CatalogOnnxModel(
                id = "matcha_zh_baker",
                title = "Matcha 10倍超极速女声 (22kHz 流匹配)",
                description = "Flow-Matching 超快架构（含 3.7MB HiFiGAN 声码器），比 Kokoro 快 10 倍，长篇听书零卡顿",
                sizeLabel = "~75 MB",
                archiveFileName = "matcha-icefall-zh-baker.tar.bz2",
                supportsZeroShotCloning = false,
                badge = "10倍极速 · 零卡顿",
                companionVocoderFileName = "hifigan_v2.onnx"
            ),
            CatalogOnnxModel(
                id = "matcha_zh_en",
                title = "Matcha-TTS 中英双语流匹配包",
                description = "Flow-Matching 流匹配架构（含 Vocos-16kHz 声码器），中英混读自然轻快",
                sizeLabel = "~126 MB",
                archiveFileName = "matcha-icefall-zh-en.tar.bz2",
                supportsZeroShotCloning = false,
                badge = "中英混读 · 极速",
                companionVocoderFileName = "vocos-16khz-univ.onnx"
            ),
            CatalogOnnxModel(
                id = "kokoro_v10_multi_int8",
                title = "Kokoro-82M 多语全量包 (中/英/日/法/西 54 音色)",
                description = "按需下载解锁全部 54 款中英日法西多语 AI 音色（含 Heart、Emma 等）",
                sizeLabel = "~126 MB",
                archiveFileName = "kokoro-int8-multi-lang-v1_0.tar.bz2",
                supportsZeroShotCloning = false,
                badge = "多语 54 音色"
            ),
            CatalogOnnxModel(
                id = "kokoro_v11_zh_int8",
                title = "Kokoro v1.1-zh 龙猫百人中文扩展包 (103 音色)",
                description = "103 款专业录音棚中文男女声线 + 英文声线扩展包",
                sizeLabel = "~140 MB",
                archiveFileName = "kokoro-int8-multi-lang-v1_1.tar.bz2",
                supportsZeroShotCloning = false,
                badge = "103 中文音色"
            ),
            CatalogOnnxModel(
                id = "kitten_nano_en_v02",
                title = "KittenTTS v0.2 英语超清轻量包 (8 音色)",
                description = "24kHz 英语 8 音色超轻量模型，仅 25MB 极速推理英文原著",
                sizeLabel = "~25 MB",
                archiveFileName = "kitten-nano-en-v0_2-fp16.tar.bz2",
                supportsZeroShotCloning = false,
                badge = "25MB 英语包"
            ),
            CatalogOnnxModel(
                id = "zipvoice_zh_en_int8",
                title = "ZipVoice 中英零样本声音克隆底模",
                description = "配合麦克风录 8 秒人声即可纯离线复刻你的真实音色朗读中英小说",
                sizeLabel = "~104 MB",
                archiveFileName = "sherpa-onnx-zipvoice-distill-int8-zh-en-emilia.tar.bz2",
                supportsZeroShotCloning = true,
                badge = "离线真克隆 · 中英"
            ),
            CatalogOnnxModel(
                id = "pocket_en_int8",
                title = "Pocket-TTS 英语零样本克隆底模",
                description = "纯离线英语零样本声音克隆引擎，支持自定义录音复刻",
                sizeLabel = "~94 MB",
                archiveFileName = "sherpa-onnx-pocket-tts-int8-2026-01-26.tar.bz2",
                supportsZeroShotCloning = true,
                badge = "离线真克隆 · 英语"
            )
        )

        val REFERENCE_PROMPTS = listOf(
            "zh" to "春风拂过山岗，书页在阳光下轻轻翻动，每一段文字都藏着温暖而漫长的故事。",
            "en" to "The warm morning sunlight streamed through the library window, illuminating pages filled with timeless stories.",
            "ja" to "春の風が静かな図書館の窓を通り抜け、新しい物語のページがゆっくりと開かれていきます。",
            "ko" to "따뜻한 봄바람이 조용한 도서관 창가로 불어오며 새로운 이야기의 페이지가 천천히 펼쳐집니다."
        )

        fun mirrorUrlsForModel(fileName: String): List<String> {
            val official = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$fileName"
            return listOf(
                "https://gh-proxy.com/$official",
                "https://ghfast.top/$official",
                official
            )
        }

        fun mirrorUrlsForVocoder(fileName: String): List<String> {
            val official = "https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models/$fileName"
            return listOf(
                "https://gh-proxy.com/$official",
                "https://ghfast.top/$official",
                official
            )
        }
    }

    suspend fun initialize() = withContext(Dispatchers.IO) {
        loadSavedVoices()
        ensureBuiltinStudioModelReady()
        scanInstalledOnnxModels()
    }

    /**
     * Unpacks the bundled fast lightweight Chinese dual-voice models (小雅 + 超文 INT8 Piper)
     * from APK assets once into separate `xiaoya/` and `chaowen/` folders sharing lexicons/FSTs.
     */
    suspend fun ensureBuiltinStudioModelReady(): File? = withContext(Dispatchers.IO) {
        builtinExtractMutex.withLock {
            // Reclaim legacy heavy ~100MB unpacked Kokoro directory on upgrading devices
            val legacyKokoroDir = File(modelsDir, BUILTIN_KOKORO_MODEL_ID)
            if (legacyKokoroDir.exists()) {
                runCatching { legacyKokoroDir.deleteRecursively() }
            }

            val destDir = File(modelsDir, BUILTIN_FAST_ZH_MODEL_ID)
            val xiaoyaDir = File(destDir, "xiaoya")
            val chaowenDir = File(destDir, "chaowen")
            val marker = File(destDir, BUILTIN_READY_MARKER)
            val xyOnnx = File(xiaoyaDir, "zh_CN-xiao_ya-medium.int8.onnx")
            val cwOnnx = File(chaowenDir, "zh_CN-chaowen-medium.int8.onnx")
            if (marker.exists() && xyOnnx.length() > 10_000_000L && cwOnnx.length() > 10_000_000L) {
                return@withLock destDir
            }

            runCatching {
                val assetEntries = context.assets.list("builtin_piper_zh").orEmpty().toSet()
                if ("zh_CN-xiao_ya-medium.int8.onnx" !in assetEntries ||
                    "zh_CN-chaowen-medium.int8.onnx" !in assetEntries
                ) {
                    return@withLock null
                }

                if (destDir.exists()) destDir.deleteRecursively()
                xiaoyaDir.mkdirs()
                chaowenDir.mkdirs()

                val buf = ByteArray(65536)
                fun copyAsset(entryName: String, outFile: File) {
                    context.assets.open("builtin_piper_zh/$entryName").use { input ->
                        FileOutputStream(outFile).use { out ->
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }

                copyAsset("zh_CN-xiao_ya-medium.int8.onnx", xyOnnx)
                copyAsset("zh_CN-chaowen-medium.int8.onnx", cwOnnx)

                val sharedFiles = assetEntries.filter { !it.endsWith(".onnx", ignoreCase = true) }
                for (entryName in sharedFiles) {
                    copyAsset(entryName, File(xiaoyaDir, entryName))
                    copyAsset(entryName, File(chaowenDir, entryName))
                }

                marker.writeText("ok", Charsets.UTF_8)
                destDir
            }.getOrElse {
                destDir.deleteRecursively()
                null
            }
        }
    }

    fun resolveModelDirForVoice(model: InstalledOnnxModel, voice: VoiceProfile): File {
        return if (model.id == BUILTIN_FAST_ZH_MODEL_ID) {
            File(model.dirPath, resolveBuiltinSubdirName(voice))
        } else {
            File(model.dirPath)
        }
    }

    fun findVoiceById(id: String): VoiceProfile {
        return _voices.value.firstOrNull { it.id == id } ?: BUILT_IN_VOICES.first()
    }

    fun findInstalledModelById(id: String): InstalledOnnxModel? {
        if (id == SYSTEM_LIGHT_ENGINE_ID) return null
        val list = _installedModels.value
        if (id.isBlank()) {
            return list.firstOrNull { it.id == BUILTIN_FAST_ZH_MODEL_ID } ?: list.firstOrNull()
        }
        return list.firstOrNull { it.id == id }
            ?: list.firstOrNull { it.id == BUILTIN_FAST_ZH_MODEL_ID }
            ?: list.firstOrNull()
    }

    private fun hasExtendedVoiceModelsInstalled(models: List<InstalledOnnxModel> = _installedModels.value): Boolean {
        return models.any { !it.isBundled }
    }

    private fun rebuildVoicesState(
        customVoicesOverride: List<VoiceProfile>? = null,
        modelsOverride: List<InstalledOnnxModel>? = null
    ) {
        val custom = (customVoicesOverride ?: _voices.value.filter { !it.isBuiltIn })
            .sortedByDescending { it.createdAt }
        val models = modelsOverride ?: _installedModels.value
        val presets = if (hasExtendedVoiceModelsInstalled(models)) {
            BUILT_IN_VOICES + EXTENDED_PRESET_VOICES
        } else {
            BUILT_IN_VOICES
        }
        _voices.value = presets + custom
    }

    private fun loadSavedVoices() {
        val customList = if (profilesIndexFile.exists()) {
            runCatching {
                val type = object : TypeToken<List<VoiceProfile>>() {}.type
                gson.fromJson<List<VoiceProfile>>(profilesIndexFile.readText(Charsets.UTF_8), type)
                    .orEmpty()
                    .filter { !it.isBuiltIn }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        rebuildVoicesState(customVoicesOverride = customList)
    }

    private fun persistCustomVoices(custom: List<VoiceProfile>) {
        profilesIndexFile.writeText(gson.toJson(custom.filter { !it.isBuiltIn }), Charsets.UTF_8)
    }

    suspend fun scanInstalledOnnxModels() = withContext(Dispatchers.IO) {
        val detected = ArrayList<InstalledOnnxModel>()
        modelsDir.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            val isBundled = dir.name == BUILTIN_FAST_ZH_MODEL_ID
            val inspectTarget = if (isBundled) File(dir, "xiaoya") else dir
            val spec = SherpaOnnxEngine.inspectAndBuildConfig(inspectTarget) ?: return@forEach
            val catalogMatch = OFFICIAL_MODEL_CATALOG.firstOrNull { it.id == dir.name }
            val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            detected.add(
                InstalledOnnxModel(
                    id = dir.name,
                    name = when {
                        isBundled -> "极速轻量中文双音色 (小雅/超文)"
                        catalogMatch != null -> catalogMatch.title
                        else -> readCustomModelTitle(dir)
                    },
                    archLabel = if (isBundled) "VITS-Piper INT8 (22kHz · 极速)" else spec.arch.label,
                    supportsZeroShotCloning = spec.arch.supportsZeroShotCloning,
                    dirPath = dir.absolutePath,
                    sizeBytes = size,
                    isCustomImported = !isBundled && catalogMatch == null,
                    isBundled = isBundled
                )
            )
        }
        val sortedDetected = detected.sortedWith(
            compareBy<InstalledOnnxModel> { if (it.isBundled) 0 else if (it.supportsZeroShotCloning) 1 else 2 }
        )
        _installedModels.value = sortedDetected
        rebuildVoicesState(modelsOverride = sortedDetected)

        val curSettings = settingsRepo.getSettingsOnce()
        val needsModelMigration = curSettings.activeOnnxModelId.isBlank() ||
            curSettings.activeOnnxModelId == BUILTIN_KOKORO_MODEL_ID ||
            (curSettings.activeOnnxModelId != SYSTEM_LIGHT_ENGINE_ID &&
                sortedDetected.none { it.id == curSettings.activeOnnxModelId })
        if (needsModelMigration && sortedDetected.isNotEmpty()) {
            val preferred = sortedDetected.firstOrNull { it.isBundled } ?: sortedDetected.first()
            settingsRepo.updateActiveOnnxModelId(preferred.id)
        }
        val validVoiceIds = _voices.value.map { it.id }.toSet()
        if (curSettings.activeVoiceId !in validVoiceIds) {
            settingsRepo.updateActiveVoiceId(migrateLegacyVoiceId(curSettings.activeVoiceId, validVoiceIds))
        }
    }

    private fun readCustomModelTitle(dir: File): String {
        val meta = File(dir, "naidu_model_name.txt")
        if (meta.exists()) {
            val t = meta.readText(Charsets.UTF_8).trim()
            if (t.isNotEmpty()) return t
        }
        val onnx = dir.walkTopDown().firstOrNull { it.isFile && it.name.endsWith(".onnx", true) }
        return onnx?.nameWithoutExtension ?: dir.name
    }

    /**
     * Generates a portable custom TTS voice profile (.nvp + .bin + prompt.wav) from recorded or imported audio!
     */
    suspend fun createClonedVoiceFromAudio(
        name: String,
        promptText: String,
        language: String,
        audio: DecodedMonoAudio
    ): Result<VoiceProfile> = withContext(Dispatchers.IO) {
        runCatching {
            require(audio.durationSec >= 1.2f) { "参考语音过短（建议录制 5~15 秒清晰人声）" }
            val cleanName = name.trim().ifBlank { "我的专属音色" }
            val id = "voice_${UUID.randomUUID().toString().take(8)}"
            val dir = File(profilesDir, id).apply { mkdirs() }

            val analysis = VoiceAudioUtils.analyzeVoiceAndBuildEmbedding(audio)
            val wavFile = File(dir, "prompt.wav")
            val binFile = File(dir, "speaker.bin")
            val nvpFile = File(dir, "$id.nvp")

            VoiceAudioUtils.writeWavFile(wavFile, audio.samples, audio.sampleRate)
            VoiceAudioUtils.writeFloatEmbeddingBin(binFile, analysis.embedding256)

            val registerDesc = when {
                analysis.pitchHz >= 200f -> "清亮声线 (${analysis.pitchHz.toInt()}Hz)"
                analysis.pitchHz >= 165f -> "温和声线 (${analysis.pitchHz.toInt()}Hz)"
                else -> "浑厚声线 (${analysis.pitchHz.toInt()}Hz)"
            }

            val profile = VoiceProfile(
                id = id,
                name = cleanName,
                subtitle = "克隆音色 · ${"%.1f".format(audio.durationSec)}s · $registerDesc",
                isBuiltIn = false,
                language = language.ifBlank { "auto" },
                promptText = promptText.trim(),
                wavPath = wavFile.absolutePath,
                embeddingBinPath = binFile.absolutePath,
                nvpPath = nvpFile.absolutePath,
                pitchHz = analysis.pitchHz,
                pitchMultiplier = analysis.pitchMultiplier,
                kokoroSpeakerId = analysis.recommendedKokoroSid,
                durationSec = audio.durationSec
            )

            val metaJson = gson.toJson(profile)
            File(dir, "voice_meta.json").writeText(metaJson, Charsets.UTF_8)
            packageNvpZip(nvpFile, metaJson, wavFile, binFile)

            val nextCustom = listOf(profile) + _voices.value.filter { !it.isBuiltIn }
            rebuildVoicesState(customVoicesOverride = nextCustom)
            persistCustomVoices(nextCustom)
            settingsRepo.updateActiveVoiceId(profile.id)
            profile
        }
    }

    private fun packageNvpZip(destNvp: File, metaJson: String, wavFile: File, binFile: File) {
        ZipOutputStream(FileOutputStream(destNvp)).use { zos ->
            zos.putNextEntry(ZipEntry("voice_meta.json"))
            zos.write(metaJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            if (wavFile.exists()) {
                zos.putNextEntry(ZipEntry("prompt.wav"))
                FileInputStream(wavFile).use { it.copyTo(zos) }
                zos.closeEntry()
            }
            if (binFile.exists()) {
                zos.putNextEntry(ZipEntry("speaker.bin"))
                FileInputStream(binFile).use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    suspend fun deleteCustomVoice(voiceId: String) = withContext(Dispatchers.IO) {
        val target = _voices.value.firstOrNull { it.id == voiceId && !it.isBuiltIn } ?: return@withContext
        File(profilesDir, target.id).deleteRecursively()
        val nextCustom = _voices.value.filter { !it.isBuiltIn && it.id != voiceId }
        rebuildVoicesState(customVoicesOverride = nextCustom)
        persistCustomVoices(nextCustom)
        if (settingsRepo.getSettingsOnce().activeVoiceId == voiceId) {
            settingsRepo.updateActiveVoiceId(BUILT_IN_VOICES.first().id)
        }
    }

    suspend fun exportVoiceFileForShare(voice: VoiceProfile, rawBinOnly: Boolean): File = withContext(Dispatchers.IO) {
        val exportDir = File(context.cacheDir, "tts_exports").apply { mkdirs() }
        val safeName = voice.name.replace(Regex("[^\\p{L}\\p{N}_\\-]"), "_").ifBlank { "custom_voice" }
        if (rawBinOnly && voice.embeddingBinPath.isNotBlank() && File(voice.embeddingBinPath).exists()) {
            val outBin = File(exportDir, "${safeName}_speaker.bin")
            File(voice.embeddingBinPath).copyTo(outBin, overwrite = true)
            outBin
        } else {
            val outNvp = File(exportDir, "${safeName}.nvp")
            val srcNvp = File(voice.nvpPath)
            if (srcNvp.exists()) {
                srcNvp.copyTo(outNvp, overwrite = true)
            } else {
                packageNvpZip(
                    destNvp = outNvp,
                    metaJson = gson.toJson(voice),
                    wavFile = File(voice.wavPath),
                    binFile = File(voice.embeddingBinPath)
                )
            }
            outNvp
        }
    }

    /**
     * Universal importer handling .onnx, .bin, .nvp, .zip, .tar.bz2, .tar.gz, .onnx.json, tokens.txt,
     * audio files (.wav/.mp3/.m4a/.flac/.ogg), and PyTorch .pth/.pt/.ckpt/.safetensors detection.
     */
    suspend fun importModelOrVoiceFromUri(uri: Uri, rawName: String): ModelImportOutcome = withContext(Dispatchers.IO) {
        val fileName = rawName.trim().ifBlank { "imported_model.onnx" }
        val lower = fileName.lowercase()

        try {
            // 1. Detect PyTorch raw training weights (.pth / .pt / .ckpt / .safetensors)
            if (lower.endsWith(".pth") || lower.endsWith(".pt") ||
                lower.endsWith(".ckpt") || lower.endsWith(".safetensors")
            ) {
                return@withContext ModelImportOutcome.PthNeedsConversion(fileName)
            }

            // 2. NaiDu Voice Pack (.nvp)
            if (lower.endsWith(".nvp")) {
                return@withContext importNvpVoicePack(uri, fileName)
            }

            // 3. Audio files -> automatically extract voice clone profile!
            if (lower.endsWith(".wav") || lower.endsWith(".mp3") || lower.endsWith(".m4a") ||
                lower.endsWith(".aac") || lower.endsWith(".ogg") || lower.endsWith(".flac")
            ) {
                val decoded = VoiceAudioUtils.decodeAudioUri(context, uri)
                val baseTitle = fileName.substringBeforeLast('.').take(20)
                val created = createClonedVoiceFromAudio(
                    name = baseTitle,
                    promptText = "",
                    language = "auto",
                    audio = decoded
                ).getOrThrow()
                return@withContext ModelImportOutcome.SuccessVoice(created)
            }

            // 4. Archives (.tar.bz2 / .tbz2 / .tar.gz / .tgz / .zip)
            if (lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") ||
                lower.endsWith(".tar.gz") || lower.endsWith(".tgz") || lower.endsWith(".zip")
            ) {
                val modelId = "custom_${UUID.randomUUID().toString().take(8)}"
                val destDir = File(modelsDir, modelId).apply { mkdirs() }
                val cleanTitle = fileName
                    .removeSuffix(".tar.bz2").removeSuffix(".tbz2")
                    .removeSuffix(".tar.gz").removeSuffix(".tgz").removeSuffix(".zip")
                File(destDir, "naidu_model_name.txt").writeText(cleanTitle, Charsets.UTF_8)

                val tempArchive = File(context.cacheDir, "imp_arc_${System.currentTimeMillis()}_$fileName")
                try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tempArchive).use { out -> input.copyTo(out) }
                    } ?: return@withContext ModelImportOutcome.Failure("无法读取所选压缩包")

                    if (lower.endsWith(".zip")) {
                        // Also check if it's actually an .nvp voice pack renamed to .zip
                        if (isZipNvpVoicePack(tempArchive)) {
                            destDir.deleteRecursively()
                            return@withContext importNvpFromFile(tempArchive, cleanTitle)
                        }
                        extractZipArchive(tempArchive, destDir)
                    } else if (lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2")) {
                        extractTarArchive(tempArchive, destDir, isBzip2 = true)
                    } else {
                        extractTarArchive(tempArchive, destDir, isBzip2 = false)
                    }
                } finally {
                    tempArchive.delete()
                }

                autoSynthesizePiperTokensIfNeeded(destDir)
                scanInstalledOnnxModels()
                val installed = _installedModels.value.firstOrNull { it.id == modelId }
                return@withContext if (installed != null) {
                    settingsRepo.updateActiveOnnxModelId(installed.id)
                    ModelImportOutcome.SuccessModel(installed)
                } else {
                    destDir.deleteRecursively()
                    ModelImportOutcome.Failure("压缩包内未找到有效的 .onnx 与 tokens.txt 语音模型结构")
                }
            }

            // 5. .bin file: distinguish small 256-d speaker embedding (.bin <= 32KB) vs Kokoro voices.bin (> 64KB)
            if (lower.endsWith(".bin")) {
                val tempBin = File(context.cacheDir, "imp_bin_${System.currentTimeMillis()}.bin")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempBin).use { out -> input.copyTo(out) }
                } ?: return@withContext ModelImportOutcome.Failure("无法读取 .bin 文件")

                return@withContext if (tempBin.length() in 64L..32768L) {
                    // Speaker embedding vector .bin!
                    val vec = VoiceAudioUtils.readFloatEmbeddingBin(tempBin)
                    if (vec == null || vec.isEmpty()) {
                        tempBin.delete()
                        ModelImportOutcome.Failure("无效的 .bin 声纹向量文件")
                    } else {
                        val id = "voice_${UUID.randomUUID().toString().take(8)}"
                        val vDir = File(profilesDir, id).apply { mkdirs() }
                        val savedBin = File(vDir, "speaker.bin")
                        tempBin.copyTo(savedBin, overwrite = true)
                        tempBin.delete()

                        val pitchHz = if (vec.size >= 256 && vec[254] in 0.35f..1.8f) vec[254] * 200f else 170f
                        val pitchMult = (pitchHz / 168f).coerceIn(0.78f, 1.26f)
                        val profile = VoiceProfile(
                            id = id,
                            name = fileName.substringBeforeLast('.').take(20),
                            subtitle = "导入 .bin 声纹向量 (${vec.size} 维)",
                            embeddingBinPath = savedBin.absolutePath,
                            pitchHz = pitchHz,
                            pitchMultiplier = pitchMult
                        )
                        val nextCustom = listOf(profile) + _voices.value.filter { !it.isBuiltIn }
                        rebuildVoicesState(customVoicesOverride = nextCustom)
                        persistCustomVoices(nextCustom)
                        settingsRepo.updateActiveVoiceId(profile.id)
                        ModelImportOutcome.SuccessVoice(profile)
                    }
                } else {
                    // Large voices.bin -> attach to custom staging ONNX directory!
                    val staging = getOrCreateCustomStagingDir()
                    val destVoices = File(staging, "voices.bin")
                    tempBin.copyTo(destVoices, overwrite = true)
                    tempBin.delete()
                    scanInstalledOnnxModels()
                    val ready = _installedModels.value.firstOrNull { it.id == staging.name }
                    if (ready != null) {
                        settingsRepo.updateActiveOnnxModelId(ready.id)
                        ModelImportOutcome.SuccessModel(ready)
                    } else {
                        ModelImportOutcome.CompanionAttached("已导入音色权重 voices.bin，请继续导入对应的 .onnx 与 tokens.txt")
                    }
                }
            }

            // 6. Standalone .onnx or companion config files (.onnx.json, tokens.txt, lexicon.txt)
            if (lower.endsWith(".onnx") || lower.endsWith(".json") || lower.endsWith(".txt")) {
                val staging = if (lower.endsWith(".onnx")) {
                    // If existing staging dir already has a complete model, create a fresh custom slot
                    val existingStaging = File(modelsDir, "custom_manual_slot")
                    if (existingStaging.exists() && SherpaOnnxEngine.inspectAndBuildConfig(existingStaging) != null) {
                        File(modelsDir, "custom_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
                    } else {
                        existingStaging.apply { mkdirs() }
                    }
                } else {
                    getOrCreateCustomStagingDir()
                }

                val targetFile = File(staging, fileName)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(targetFile).use { out -> input.copyTo(out) }
                } ?: return@withContext ModelImportOutcome.Failure("无法读取文件 $fileName")

                if (lower.endsWith(".onnx")) {
                    File(staging, "naidu_model_name.txt").writeText(fileName.substringBeforeLast('.'), Charsets.UTF_8)
                }

                autoSynthesizePiperTokensIfNeeded(staging)
                scanInstalledOnnxModels()
                val ready = _installedModels.value.firstOrNull { it.id == staging.name }
                return@withContext if (ready != null) {
                    settingsRepo.updateActiveOnnxModelId(ready.id)
                    ModelImportOutcome.SuccessModel(ready)
                } else {
                    ModelImportOutcome.CompanionAttached(
                        "已暂存 $fileName；请继续导入配套的 tokens.txt（或 Piper 的 .onnx.json / Kokoro 的 voices.bin）以激活模型"
                    )
                }
            }

            ModelImportOutcome.Failure("暂不支持的文件后缀：$fileName（支持 .onnx / .bin / .nvp / .zip / .tar.bz2 / 音频文件）")
        } catch (e: Exception) {
            ModelImportOutcome.Failure("导入出错：${e.message}")
        }
    }

    private fun getOrCreateCustomStagingDir(): File {
        val incomplete = modelsDir.listFiles()?.firstOrNull {
            it.isDirectory && it.name.startsWith("custom_") && SherpaOnnxEngine.inspectAndBuildConfig(it) == null
        }
        return incomplete ?: File(modelsDir, "custom_manual_slot").apply { mkdirs() }
    }

    /**
     * Automatically converts HuggingFace Piper `.onnx.json` (`phoneme_id_map`) into `tokens.txt`
     * so standalone `.onnx` + `.onnx.json` downloads work seamlessly!
     */
    private fun autoSynthesizePiperTokensIfNeeded(dir: File) {
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        if (files.any { it.name.equals("tokens.txt", true) }) return
        val jsonFile = files.firstOrNull { it.name.endsWith(".onnx.json", true) || it.name.equals("config.json", true) }
            ?: return
        runCatching {
            val root = JsonParser.parseString(jsonFile.readText(Charsets.UTF_8)).asJsonObject
            val idMap = root.getAsJsonObject("phoneme_id_map") ?: return@runCatching
            val sb = StringBuilder()
            for ((symbol, idArr) in idMap.entrySet()) {
                val id = if (idArr.isJsonArray && idArr.asJsonArray.size() > 0) {
                    idArr.asJsonArray[0].asInt
                } else continue
                val cleanSym = if (symbol == "\n" || symbol == "\r") " " else symbol
                sb.append(cleanSym).append(' ').append(id).append('\n')
            }
            if (sb.isNotEmpty()) {
                File(jsonFile.parentFile ?: dir, "tokens.txt").writeText(sb.toString(), Charsets.UTF_8)
            }
        }
    }

    private fun isZipNvpVoicePack(zipFile: File): Boolean {
        return runCatching {
            ZipInputStream(FileInputStream(zipFile)).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (e.name == "voice_meta.json" || e.name == "speaker.bin") return@use true
                    e = zis.nextEntry
                }
                false
            }
        }.getOrDefault(false)
    }

    private fun importNvpVoicePack(uri: Uri, fileName: String): ModelImportOutcome {
        val temp = File(context.cacheDir, "imp_nvp_${System.currentTimeMillis()}.nvp")
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { out -> input.copyTo(out) }
            } ?: return ModelImportOutcome.Failure("无法读取 .nvp 音色包")
            importNvpFromFile(temp, fileName.substringBeforeLast('.'))
        } finally {
            temp.delete()
        }
    }

    private fun importNvpFromFile(nvpFile: File, fallbackName: String): ModelImportOutcome {
        val newId = "voice_${UUID.randomUUID().toString().take(8)}"
        val destDir = File(profilesDir, newId).apply { mkdirs() }
        extractZipArchive(nvpFile, destDir)

        val metaFile = File(destDir, "voice_meta.json")
        val wavFile = File(destDir, "prompt.wav")
        val binFile = File(destDir, "speaker.bin")
        val savedNvp = File(destDir, "$newId.nvp")
        nvpFile.copyTo(savedNvp, overwrite = true)

        val parsedMeta = if (metaFile.exists()) {
            runCatching { gson.fromJson(metaFile.readText(Charsets.UTF_8), VoiceProfile::class.java) }.getOrNull()
        } else null

        val profile = (parsedMeta ?: VoiceProfile(id = newId, name = fallbackName)).copy(
            id = newId,
            isBuiltIn = false,
            wavPath = if (wavFile.exists()) wavFile.absolutePath else "",
            embeddingBinPath = if (binFile.exists()) binFile.absolutePath else "",
            nvpPath = savedNvp.absolutePath,
            createdAt = System.currentTimeMillis()
        )
        File(destDir, "voice_meta.json").writeText(gson.toJson(profile), Charsets.UTF_8)

        val nextCustom = listOf(profile) + _voices.value.filter { !it.isBuiltIn }
        rebuildVoicesState(customVoicesOverride = nextCustom)
        persistCustomVoices(nextCustom)
        scope.launch { settingsRepo.updateActiveVoiceId(profile.id) }
        return ModelImportOutcome.SuccessVoice(profile)
    }

    fun downloadOfficialModel(item: CatalogOnnxModel) {
        if (downloadJobs[item.id]?.isActive == true) return
        updateDlState(item.id) {
            ModelDownloadState(isDownloading = true, progress = 0.01f, statusText = "正在连接高速镜像...")
        }

        val job = scope.launch(Dispatchers.IO) {
            val tempArchive = File(context.cacheDir, "dl_${item.id}.tar.bz2")
            val destDir = File(modelsDir, item.id)
            var lastErr = "下载失败，请检查网络连接"
            var ok = false

            try {
                for (urlStr in mirrorUrlsForModel(item.archiveFileName)) {
                    try {
                        if (tempArchive.exists()) tempArchive.delete()
                        val downloaded = downloadFileWithProgress(urlStr, tempArchive) { prog, mbRead, mbTotal ->
                            val status = if (mbTotal > 0f) {
                                "${"%.1f".format(mbRead)} / ${"%.1f".format(mbTotal)} MB"
                            } else {
                                "已下载 ${"%.1f".format(mbRead)} MB"
                            }
                            updateDlState(item.id) {
                                ModelDownloadState(
                                    isDownloading = true,
                                    progress = (prog * 0.86f).coerceIn(0.02f, 0.86f),
                                    statusText = status
                                )
                            }
                        }
                        if (!downloaded || tempArchive.length() < 100_000L) continue

                        updateDlState(item.id) {
                            it.copy(progress = 0.88f, statusText = "正在解压模型包...")
                        }
                        if (destDir.exists()) destDir.deleteRecursively()
                        destDir.mkdirs()
                        extractTarArchive(tempArchive, destDir, isBzip2 = true)
                        tempArchive.delete()

                        if (item.companionVocoderFileName.isNotBlank()) {
                            val vocDest = File(destDir, item.companionVocoderFileName)
                            var vocOk = false
                            for (vocUrl in mirrorUrlsForVocoder(item.companionVocoderFileName)) {
                                if (vocDest.exists()) vocDest.delete()
                                val vocDownloaded = runCatching {
                                    downloadFileWithProgress(vocUrl, vocDest) { vProg, mbRead, mbTotal ->
                                        val vText = if (mbTotal > 0f) {
                                            "下载声码器 ${"%.1f".format(mbRead)} / ${"%.1f".format(mbTotal)} MB"
                                        } else {
                                            "下载声码器 ${"%.1f".format(mbRead)} MB"
                                        }
                                        updateDlState(item.id) {
                                            it.copy(
                                                isDownloading = true,
                                                progress = (0.86f + vProg * 0.09f).coerceIn(0.86f, 0.95f),
                                                statusText = vText
                                            )
                                        }
                                    }
                                }.getOrDefault(false)
                                if (vocDownloaded && vocDest.length() > 100_000L) {
                                    vocOk = true
                                    break
                                }
                            }
                            if (!vocOk) {
                                destDir.deleteRecursively()
                                lastErr = "配套声码器 ${item.companionVocoderFileName} 下载失败"
                                break
                            }
                        }

                        updateDlState(item.id) {
                            it.copy(progress = 0.97f, statusText = "正在校验 ONNX 模型...")
                        }
                        scanInstalledOnnxModels()
                        val installed = _installedModels.value.firstOrNull { it.id == item.id }
                        if (installed != null) {
                            settingsRepo.updateActiveOnnxModelId(installed.id)
                            updateDlState(item.id) { ModelDownloadState(isDownloading = false, progress = 1f) }
                            ok = true
                            break
                        } else {
                            destDir.deleteRecursively()
                            lastErr = "模型包校验未通过"
                        }
                    } catch (ce: CancellationException) {
                        tempArchive.delete()
                        destDir.deleteRecursively()
                        throw ce
                    } catch (e: Exception) {
                        lastErr = e.message ?: "镜像连接超时"
                    }
                }
                if (!ok) {
                    updateDlState(item.id) {
                        ModelDownloadState(isDownloading = false, progress = 0f, error = lastErr)
                    }
                }
            } catch (ce: CancellationException) {
                updateDlState(item.id) { ModelDownloadState() }
            } finally {
                tempArchive.delete()
                downloadJobs.remove(item.id)
            }
        }
        downloadJobs[item.id] = job
    }

    fun cancelModelDownload(modelId: String) {
        downloadJobs.remove(modelId)?.cancel()
        updateDlState(modelId) { ModelDownloadState() }
    }

    suspend fun deleteInstalledModel(modelId: String) = withContext(Dispatchers.IO) {
        if (modelId == BUILTIN_FAST_ZH_MODEL_ID) return@withContext
        sherpaEngine.release()
        File(modelsDir, modelId).deleteRecursively()
        scanInstalledOnnxModels()
        val cur = settingsRepo.getSettingsOnce()
        if (cur.activeOnnxModelId == modelId) {
            val nextId = _installedModels.value.firstOrNull()?.id ?: BUILTIN_FAST_ZH_MODEL_ID
            settingsRepo.updateActiveOnnxModelId(nextId)
        }
    }

    private fun downloadFileWithProgress(
        urlStr: String,
        dest: File,
        onProgress: (progress: Float, mbRead: Float, mbTotal: Float) -> Unit
    ): Boolean {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 10_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            if (conn.responseCode !in 200..299) return false
            val ct = conn.contentType.orEmpty()
            if (ct.contains("text/html", ignoreCase = true)) return false

            val total = conn.contentLengthLong
            val mbTotal = if (total > 0) total / (1024f * 1024f) else 0f
            var readTotal = 0L
            var lastEmitMs = 0L
            val buf = ByteArray(65536)

            conn.inputStream.use { input ->
                FileOutputStream(dest).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        readTotal += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 160L) {
                            lastEmitMs = now
                            val prog = if (total > 0) (readTotal.toFloat() / total.toFloat()) else 0.5f
                            onProgress(prog, readTotal / (1024f * 1024f), mbTotal)
                        }
                    }
                }
            }
            readTotal > 65536L
        } finally {
            conn.disconnect()
        }
    }

    private fun extractZipArchive(archive: File, destDir: File) {
        val canonicalRoot = destDir.canonicalPath + File.separator
        ZipInputStream(BufferedInputStream(FileInputStream(archive), 65536)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                if (outFile.canonicalPath.startsWith(canonicalRoot)) {
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { out -> zis.copyTo(out, 32768) }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun extractTarArchive(archive: File, destDir: File, isBzip2: Boolean) {
        val canonicalRoot = destDir.canonicalPath + File.separator
        BufferedInputStream(FileInputStream(archive), 65536).use { fis ->
            val decompressed = if (isBzip2) BZip2CompressorInputStream(fis) else GzipCompressorInputStream(fis)
            TarArchiveInputStream(decompressed).use { tis ->
                var entry = tis.nextTarEntry
                while (entry != null) {
                    val outFile = File(destDir, entry.name)
                    if (outFile.canonicalPath.startsWith(canonicalRoot)) {
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { out -> tis.copyTo(out, 32768) }
                        }
                    }
                    entry = tis.nextTarEntry
                }
            }
        }
    }

    private fun updateDlState(id: String, block: (ModelDownloadState) -> ModelDownloadState) {
        _downloadStates.update { cur ->
            val prev = cur[id] ?: ModelDownloadState()
            cur + (id to block(prev))
        }
    }

    /**
     * Exports the built-in desktop Python helper script (`naidu_tts_maker.py`) for converting
     * PyTorch `.pth` checkpoints or reference audio recordings into NaiDu `.onnx` / `.nvp` packs.
     */
    suspend fun exportPythonMakerScript(): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "tts_exports").apply { mkdirs() }
        val file = File(dir, "naidu_tts_maker.py")
        file.writeText(BUILTIN_PYTHON_MAKER_SCRIPT, Charsets.UTF_8)
        file
    }
}

private val BUILTIN_PYTHON_MAKER_SCRIPT = """
#!/usr/bin/env python3
# -*- coding: utf-8 -*-
\"\"\"
奶读 (NaiDu) 官方自定义 TTS 音色包 (.nvp / .bin) 与 PyTorch (.pth) 转 ONNX 生成工坊脚本
用法示例：
  1) 用麦克风或本地音频文件一键生成奶读自定义音色包 (.nvp + speaker.bin):
     python naidu_tts_maker.py clone --audio my_voice.wav --name "我的声音" --prompt "春风拂过山岗..."
     python naidu_tts_maker.py mic --seconds 10 --name "麦克风专属音色"

  2) 将 VITS / Piper PyTorch (.pth + config.json) 导出并打包为奶读可直接导入的离线 .zip (含 model.onnx + tokens.txt):
     python naidu_tts_maker.py pth2onnx --pth model.pth --config config.json --out my_vits_naidu.zip
\"\"\"

import argparse
import json
import math
import struct
import sys
import time
import wave
import zipfile
from pathlib import Path


def read_wav_mono_24k(wav_path: Path):
    with wave.open(str(wav_path), "rb") as wf:
        ch = wf.getnchannels()
        sr = wf.getframerate()
        sw = wf.getsampwidth()
        n = wf.getnframes()
        raw = wf.readframes(n)
    if sw != 2:
        raise ValueError("请提供 16-bit PCM WAV 音频（或先用 ffmpeg -i input.mp3 -ac 1 -ar 24000 out.wav 转换）")
    shorts = struct.unpack(f"<{n * ch}h", raw)
    mono = []
    for i in range(0, len(shorts), ch):
        mono.append(sum(shorts[i:i + ch]) / (ch * 32768.0))
    # Resample to 24000 Hz if needed
    if sr != 24000 and len(mono) > 1:
        ratio = sr / 24000.0
        out_len = max(1, int(len(mono) / ratio))
        resampled = []
        for i in range(out_len):
            pos = i * ratio
            idx = min(int(pos), len(mono) - 1)
            nxt = min(idx + 1, len(mono) - 1)
            frac = pos - idx
            resampled.append(mono[idx] * (1.0 - frac) + mono[nxt] * frac)
        mono = resampled
        sr = 24000
    peak = max(0.001, max(abs(x) for x in mono))
    gain = min(6.0, 0.92 / peak)
    mono = [max(-1.0, min(1.0, x * gain)) for x in mono[: sr * 16]]
    return mono, sr


def write_wav_16bit(path: Path, samples, sr: int = 24000):
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sr)
        ints = [max(-32767, min(32767, int(s * 32767.0))) for s in samples]
        wf.writeframes(struct.pack(f"<{len(ints)}h", *ints))


def compute_speaker_embedding_256(samples, sr: int = 24000):
    frame = int(sr * 0.032)
    min_lag, max_lag = max(16, sr // 360), max(32, sr // 75)
    f0s = []
    for pos in range(0, max(0, len(samples) - frame), frame):
        seg = samples[pos:pos + frame]
        e0 = sum(x * x for x in seg)
        if e0 / frame < 1e-3:
            continue
        best_lag, best_c = -1, 0.0
        for lag in range(min_lag, min(max_lag, frame - 8), 2):
            c = sum(seg[i] * seg[i + lag] for i in range(0, frame - lag, 2)) * 2.0 / e0
            if c > best_c:
                best_c, best_lag = c, lag
        if best_lag > 0 and best_c > 0.32:
            f0s.append(sr / float(best_lag))
    f0s.sort()
    pitch_hz = f0s[len(f0s) // 2] if f0s else 168.0
    pitch_mult = max(0.78, min(1.26, pitch_hz / 168.0))

    vec = [0.0] * 256
    step = max(1, (len(samples) - 256) // 32)
    valid = 0
    for f in range(32):
        base = min(f * step, max(0, len(samples) - 256))
        if base + 256 > len(samples):
            break
        valid += 1
        for k in range(128):
            omega = 2.0 * math.pi * (k + 1) / 256.0
            re = sum(samples[base + n] * math.cos(omega * n) for n in range(0, 256, 4))
            im = -sum(samples[base + n] * math.sin(omega * n) for n in range(0, 256, 4))
            mag = math.sqrt(re * re + im * im)
            vec[k] += math.log(1.0 + mag * 4.0)
            vec[128 + k] += re * 0.05
    denom = max(1, valid)
    vec = [v / denom for v in vec]
    norm = max(1e-5, math.sqrt(sum(v * v for v in vec)))
    vec = [(v / norm) * 2.5 for v in vec]
    vec[254] = pitch_hz / 200.0
    vec[255] = pitch_mult
    return vec, pitch_hz, pitch_mult


def build_nvp_pack(samples, sr: int, name: str, prompt: str, out_nvp: Path):
    vec, pitch_hz, pitch_mult = compute_speaker_embedding_256(samples, sr)
    tmp_wav = out_nvp.with_suffix(".prompt.tmp.wav")
    write_wav_16bit(tmp_wav, samples, sr)
    bin_bytes = struct.pack("<256f", *vec)
    out_nvp.with_suffix(".bin").write_bytes(bin_bytes)

    meta = {
        "id": f"voice_{int(time.time())}",
        "name": name,
        "subtitle": f"Python 工坊生成 · {len(samples)/sr:.1f}s · {int(pitch_hz)}Hz",
        "isBuiltIn": False,
        "language": "auto",
        "promptText": prompt,
        "pitchHz": pitch_hz,
        "pitchMultiplier": pitch_mult,
        "kokoroSpeakerId": 0 if pitch_hz >= 185 else 11,
        "durationSec": len(samples) / float(sr),
        "createdAt": int(time.time() * 1000),
    }
    with zipfile.ZipFile(out_nvp, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("voice_meta.json", json.dumps(meta, ensure_ascii=False, indent=2))
        zf.write(tmp_wav, "prompt.wav")
        zf.writestr("speaker.bin", bin_bytes)
    tmp_wav.unlink(missing_ok=True)
    print(f"[OK] 已生成奶读音色包: {out_nvp} 及声纹向量: {out_nvp.with_suffix('.bin')}")


def record_from_mic(seconds: int, out_wav: Path):
    try:
        import sounddevice as sd
    except ImportError:
        print("请先安装录音依赖: pip install sounddevice")
        sys.exit(1)
    sr = 24000
    print(f"🎙️ 开始麦克风录音 ({seconds} 秒)，请自然朗读一段句子...")
    rec = sd.rec(int(seconds * sr), samplerate=sr, channels=1, dtype="float32")
    sd.wait()
    samples = [float(x[0]) for x in rec]
    write_wav_16bit(out_wav, samples, sr)
    return samples, sr


def convert_pth_to_naidu_zip(pth_path: Path, config_path: Path, out_zip: Path):
    cfg = json.loads(config_path.read_text(encoding="utf-8"))
    symbols = cfg.get("symbols") or list((cfg.get("phoneme_id_map") or {}).keys())
    if not symbols:
        raise ValueError("config.json 中未找到 symbols 或 phoneme_id_map 词表字段")

    try:
        import torch
    except ImportError:
        print("请先安装 PyTorch 与 ONNX: pip install torch onnx")
        sys.exit(1)

    print(f"正在加载权重 {pth_path} ...")
    ckpt = torch.load(str(pth_path), map_location="cpu")
    print("检测到字典 keys:", list(ckpt.keys())[:8])
    tokens_lines = []
    if "phoneme_id_map" in cfg:
        for sym, ids in cfg["phoneme_id_map"].items():
            if ids:
                tokens_lines.append(f"{sym} {ids[0]}")
    else:
        for idx, sym in enumerate(symbols):
            tokens_lines.append(f"{sym} {idx}")

    onnx_candidate = pth_path.with_suffix(".onnx")
    if not onnx_candidate.exists():
        print("提示: 不同 VITS 分支网络类定义不同，若您使用 Piper / Bert-VITS2 / VITS 仓库，")
        print("请先运行对应仓库的 export_onnx.py 导出 model.onnx，再把 model.onnx 放于同目录即可自动打包 tokens.txt！")
        sys.exit(1)

    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.write(onnx_candidate, "model.onnx")
        zf.writestr("tokens.txt", "\n".join(tokens_lines) + "\n")
        zf.write(config_path, "model.onnx.json")
    print(f"[OK] 已打包奶读离线 ONNX 模型包: {out_zip}（直接传到手机「奶读 → 音色工坊 → 导入本地模型」即可使用！）")


def main():
    parser = argparse.ArgumentParser(description="奶读 (NaiDu) TTS 音色克隆与 ONNX 模型打包工具")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_clone = sub.add_parser("clone", help="从 WAV 音频生成奶读 .nvp + .bin 音色包")
    p_clone.add_argument("--audio", required=True, type=Path)
    p_clone.add_argument("--name", default="自定义克隆音色")
    p_clone.add_argument("--prompt", default="")
    p_clone.add_argument("--out", default="my_cloned_voice.nvp", type=Path)

    p_mic = sub.add_parser("mic", help="调用电脑麦克风录制并生成奶读 .nvp + .bin 音色包")
    p_mic.add_argument("--seconds", default=10, type=int)
    p_mic.add_argument("--name", default="麦克风专属音色")
    p_mic.add_argument("--prompt", default="")
    p_mic.add_argument("--out", default="mic_cloned_voice.nvp", type=Path)

    p_pth = sub.add_parser("pth2onnx", help="打包 VITS / Piper 模型与词表为奶读 .zip 离线包")
    p_pth.add_argument("--pth", required=True, type=Path)
    p_pth.add_argument("--config", required=True, type=Path)
    p_pth.add_argument("--out", default="naidu_onnx_voice.zip", type=Path)

    args = parser.parse_args()
    if args.cmd == "clone":
        samples, sr = read_wav_mono_24k(args.audio)
        build_nvp_pack(samples, sr, args.name, args.prompt, args.out)
    elif args.cmd == "mic":
        tmp = Path("_mic_capture.wav")
        samples, sr = record_from_mic(args.seconds, tmp)
        build_nvp_pack(samples, sr, args.name, args.prompt, args.out)
        tmp.unlink(missing_ok=True)
    elif args.cmd == "pth2onnx":
        convert_pth_to_naidu_zip(args.pth, args.config, args.out)


if __name__ == "__main__":
    main()
""".trimIndent()
