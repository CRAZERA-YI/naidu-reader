package com.lingoreader.app.translation

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.compose.runtime.Immutable
import com.lingoreader.app.data.model.AppLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

@Immutable
data class DictPackInfo(
    val language: AppLanguage,
    val isInstalled: Boolean = false,
    val isDownloading: Boolean = false,
    val progress: Float = 0f,
    val wordCount: Int = 0,
    val sizeBytes: Long = 0L,
    val error: String? = null
)

/**
 * On-demand multilingual offline dictionary pack manager (.zdb / SQLite).
 * Supports multi-mirror high-speed downloading (Gitee Raw -> jsDelivr CDN -> GitHub Raw -> GitHub Release),
 * local custom .zdb/.db import, atomic verification, and one-tap uninstall to keep base APK ultra-lightweight (~6.7 MB).
 */
class DictPackManager(
    private val context: Context,
    private val offlineDictionary: OfflineDictionary,
    private val scope: CoroutineScope
) {
    private val _packs = MutableStateFlow<Map<String, DictPackInfo>>(emptyMap())
    val packs: StateFlow<Map<String, DictPackInfo>> = _packs.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

        fun mirrorUrlsFor(langCode: String): List<String> {
            val file = "dict_${langCode.lowercase()}.zdb"
            return listOf(
                "https://gitee.com/crazera/naidu-reader/raw/dict-packs/$file",
                "https://cdn.jsdelivr.net/gh/CRAZERA-YI/naidu-reader@dict-packs/$file",
                "https://raw.githubusercontent.com/CRAZERA-YI/naidu-reader/dict-packs/$file",
                "https://github.com/CRAZERA-YI/naidu-reader/releases/download/dict-packs-v1/$file"
            )
        }
    }

    init {
        val initial = AppLanguage.DOWNLOADABLE_PACKS.associate { lang ->
            lang.code to DictPackInfo(language = lang)
        }
        _packs.value = initial
    }

    suspend fun scanInstalledPacks() = withContext(Dispatchers.IO) {
        val updated = HashMap<String, DictPackInfo>()
        for (lang in AppLanguage.DOWNLOADABLE_PACKS) {
            val dbFile = OfflineDictionary.dbFileForLanguage(context, lang.code)
            if (dbFile.exists() && dbFile.length() > 8192L) {
                val count = inspectWordCount(dbFile)
                if (count > 0) {
                    updated[lang.code] = DictPackInfo(
                        language = lang,
                        isInstalled = true,
                        wordCount = count,
                        sizeBytes = dbFile.length()
                    )
                    continue
                }
            }
            val prev = _packs.value[lang.code]
            updated[lang.code] = if (prev?.isDownloading == true) prev else DictPackInfo(language = lang)
        }
        _packs.value = updated
    }

    fun downloadPack(lang: AppLanguage) {
        if (!lang.isDownloadablePack) return
        val code = lang.code
        if (activeJobs[code]?.isActive == true) return

        updatePackState(code) {
            it.copy(isDownloading = true, progress = 0.02f, error = null)
        }

        val job = scope.launch(Dispatchers.IO) {
            var lastErr = "下载失败，请检查网络连接"
            val mirrors = mirrorUrlsFor(code)
            var succeeded = false

            for (mirrorUrl in mirrors) {
                try {
                    val downloadedCompressed = File(context.cacheDir, "dl_dict_${code}.tmp")
                    if (downloadedCompressed.exists()) downloadedCompressed.delete()

                    val ok = downloadFromUrl(mirrorUrl, downloadedCompressed) { prog ->
                        updatePackState(code) { st ->
                            st.copy(isDownloading = true, progress = (prog * 0.88f).coerceIn(0.03f, 0.88f))
                        }
                    }
                    if (!ok || downloadedCompressed.length() < 1024L) {
                        downloadedCompressed.delete()
                        continue
                    }

                    updatePackState(code) { it.copy(progress = 0.93f) }
                    val installedCount = FileInputStream(downloadedCompressed).use { fis ->
                        installFromStream(code, fis)
                    }
                    downloadedCompressed.delete()

                    if (installedCount > 0) {
                        val dbFile = OfflineDictionary.dbFileForLanguage(context, code)
                        offlineDictionary.reloadLanguagePack(code)
                        updatePackState(code) {
                            DictPackInfo(
                                language = lang,
                                isInstalled = true,
                                isDownloading = false,
                                progress = 1f,
                                wordCount = installedCount,
                                sizeBytes = dbFile.length(),
                                error = null
                            )
                        }
                        succeeded = true
                        break
                    }
                } catch (ce: CancellationException) {
                    updatePackState(code) { it.copy(isDownloading = false, progress = 0f, error = null) }
                    throw ce
                } catch (e: Exception) {
                    lastErr = e.message ?: "镜像连接超时"
                }
            }

            if (!succeeded) {
                updatePackState(code) {
                    it.copy(isDownloading = false, progress = 0f, error = lastErr)
                }
            }
            activeJobs.remove(code)
        }
        activeJobs[code] = job
    }

    fun cancelDownload(langCode: String) {
        activeJobs.remove(langCode)?.cancel()
        updatePackState(langCode) {
            it.copy(isDownloading = false, progress = 0f, error = null)
        }
    }

    suspend fun importPackFromUri(lang: AppLanguage, uri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val count = context.contentResolver.openInputStream(uri)?.use { stream ->
                installFromStream(lang.code, stream)
            } ?: throw IllegalStateException("无法读取所选词包文件")

            require(count > 0) { "无效的词包格式（需包含标准 words 词典表）" }
            val dbFile = OfflineDictionary.dbFileForLanguage(context, lang.code)
            offlineDictionary.reloadLanguagePack(lang.code)
            updatePackState(lang.code) {
                DictPackInfo(
                    language = lang,
                    isInstalled = true,
                    wordCount = count,
                    sizeBytes = dbFile.length()
                )
            }
            count
        }
    }

    suspend fun deletePack(lang: AppLanguage) = withContext(Dispatchers.IO) {
        cancelDownload(lang.code)
        offlineDictionary.closeLanguagePack(lang.code)
        val dbFile = OfflineDictionary.dbFileForLanguage(context, lang.code)
        if (dbFile.exists()) dbFile.delete()
        File(dbFile.path + "-wal").delete()
        File(dbFile.path + "-shm").delete()
        updatePackState(lang.code) {
            DictPackInfo(language = lang, isInstalled = false, wordCount = 0, sizeBytes = 0L)
        }
    }

    private fun downloadFromUrl(
        urlStr: String,
        destFile: File,
        onProgress: (Float) -> Unit
    ): Boolean {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 8000
            readTimeout = 20000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            if (conn.responseCode !in 200..299) return false
            val contentType = conn.contentType.orEmpty()
            if (contentType.contains("text/html", ignoreCase = true)) return false

            val total = conn.contentLengthLong
            var downloaded = 0L
            val buf = ByteArray(32768)
            conn.inputStream.use { input ->
                FileOutputStream(destFile).use { output ->
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        if (total > 0) {
                            onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            downloaded > 1024L
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Unpacks either a GZIP-compressed .zdb stream OR a raw SQLite3 .db stream atomically.
     */
    private fun installFromStream(langCode: String, rawStream: InputStream): Int {
        val targetFile = OfflineDictionary.dbFileForLanguage(context, langCode)
        targetFile.parentFile?.mkdirs()
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.installing.tmp")
        if (tempFile.exists()) tempFile.delete()

        val buffered = BufferedInputStream(rawStream, 32768)
        buffered.mark(16)
        val header = ByteArray(4)
        val headerRead = buffered.read(header)
        buffered.reset()
        if (headerRead < 4) return 0

        val isGzip = (header[0] == 0x1f.toByte() && header[1] == 0x8b.toByte())
        val source: InputStream = if (isGzip) GZIPInputStream(buffered, 32768) else buffered

        source.use { input ->
            FileOutputStream(tempFile).use { out ->
                input.copyTo(out, 32768)
            }
        }

        val count = inspectWordCount(tempFile)
        if (count <= 0) {
            tempFile.delete()
            return 0
        }

        offlineDictionary.closeLanguagePack(langCode)
        if (targetFile.exists()) targetFile.delete()
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
        return count
    }

    private fun inspectWordCount(dbFile: File): Int {
        return runCatching {
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { sq ->
                sq.rawQuery("SELECT COUNT(*) FROM words", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
            }
        }.getOrDefault(0)
    }

    private fun updatePackState(langCode: String, transform: (DictPackInfo) -> DictPackInfo) {
        _packs.update { current ->
            val lang = AppLanguage.fromCode(langCode)
            val existing = current[langCode] ?: DictPackInfo(language = lang)
            current + (langCode to transform(existing))
        }
    }
}
