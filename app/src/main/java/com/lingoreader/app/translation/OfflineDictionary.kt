package com.lingoreader.app.translation

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.LruCache
import com.lingoreader.app.data.model.AppLanguage
import com.lingoreader.app.data.model.TranslationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

class OfflineDictionary(private val context: Context) {

    private val mutex = Mutex()
    @Volatile
    private var db: SQLiteDatabase? = null
    @Volatile
    private var cachedWordCount: Int = 0
    private val packDbs = ConcurrentHashMap<String, SQLiteDatabase>()
    private val inflectionCache = ConcurrentHashMap<String, Set<String>>()
    private val hotLookupCache = LruCache<String, TranslationResult>(512)

    companion object {
        private const val ASSET_GZ = "dictionary.zdb"
        private const val DB_FILE_NAME = "ecdict_offline_v1.db"

        fun dbFileForLanguage(context: Context, langCode: String): File {
            val code = langCode.trim().lowercase()
            return if (code == "en") {
                context.getDatabasePath(DB_FILE_NAME)
            } else {
                context.getDatabasePath("offline_dict_${code}_v1.db")
            }
        }

        private val TAG_DISPLAY_MAP = mapOf(
            "zk" to "中考",
            "gk" to "高考",
            "cet4" to "CET4",
            "cet6" to "CET6",
            "ky" to "考研",
            "toefl" to "TOEFL",
            "ielts" to "IELTS",
            "gre" to "GRE"
        )

        fun cleanQuery(raw: String): String {
            return raw.trim()
                .replace('\u2019', '\'')
                .replace('\u2018', '\'')
                .replace('\u2013', '-')
                .replace('\u2014', '-')
                .trim { ch -> !ch.isLetterOrDigit() && ch != '\'' && ch != '-' }
                .removeSuffix("'s")
                .removeSuffix("'S")
                .trim()
        }

        fun generateMorphCandidates(word: String): List<Pair<String, String>> {
            val out = mutableListOf<Pair<String, String>>()
            if (word.length < 3 || word.contains(' ')) return out

            if (word.endsWith("ies") && word.length > 4) {
                out.add(word.dropLast(3) + "y" to "复数/三单")
            }
            if (word.endsWith("es") && word.length > 3) {
                out.add(word.dropLast(2) to "复数/三单")
                out.add(word.dropLast(1) to "复数/三单")
            }
            if (word.endsWith("s") && !word.endsWith("ss") && word.length > 3) {
                out.add(word.dropLast(1) to "复数/三单")
            }
            if (word.endsWith("ied") && word.length > 4) {
                out.add(word.dropLast(3) + "y" to "过去式/过去分词")
            }
            if (word.endsWith("ed") && word.length > 4) {
                val stem = word.dropLast(2)
                out.add(stem to "过去式/过去分词")
                out.add(stem + "e" to "过去式/过去分词")
                if (stem.length >= 2 && stem.last() == stem[stem.length - 2]) {
                    out.add(stem.dropLast(1) to "过去式/过去分词")
                }
            }
            if (word.endsWith("ing") && word.length > 5) {
                val stem = word.dropLast(3)
                out.add(stem to "现在分词")
                out.add(stem + "e" to "现在分词")
                if (stem.length >= 2 && stem.last() == stem[stem.length - 2]) {
                    out.add(stem.dropLast(1) to "现在分词")
                }
                if (stem.endsWith("y")) {
                    out.add(stem.dropLast(1) + "ie" to "现在分词")
                }
            }
            if (word.endsWith("ier") && word.length > 4) {
                out.add(word.dropLast(3) + "y" to "比较级")
            }
            if (word.endsWith("er") && word.length > 4) {
                val stem = word.dropLast(2)
                out.add(stem to "比较级/派生")
                out.add(stem + "e" to "比较级/派生")
                if (stem.length >= 2 && stem.last() == stem[stem.length - 2]) {
                    out.add(stem.dropLast(1) to "比较级")
                }
            }
            if (word.endsWith("iest") && word.length > 5) {
                out.add(word.dropLast(4) + "y" to "最高级")
            }
            if (word.endsWith("est") && word.length > 5) {
                val stem = word.dropLast(3)
                out.add(stem to "最高级")
                out.add(stem + "e" to "最高级")
            }
            if (word.endsWith("ly") && word.length > 4) {
                val stem = word.dropLast(2)
                out.add(stem to "副词形式")
                if (stem.endsWith("i")) {
                    out.add(stem.dropLast(1) + "y" to "副词形式")
                }
            }
            return out.distinctBy { it.first }
        }
    }

    suspend fun ensureReady(): Boolean = withContext(Dispatchers.IO) {
        if (db?.isOpen == true) return@withContext true
        mutex.withLock {
            if (db?.isOpen == true) return@withLock true
            runCatching {
                val targetFile = context.getDatabasePath(DB_FILE_NAME)
                if (!targetFile.exists() || targetFile.length() < 1_000_000L) {
                    targetFile.parentFile?.mkdirs()
                    val tempFile = File(targetFile.parentFile, "$DB_FILE_NAME.tmp")
                    context.assets.open(ASSET_GZ).use { rawIn ->
                        GZIPInputStream(rawIn, 32768).use { gzIn ->
                            FileOutputStream(tempFile).use { out ->
                                gzIn.copyTo(out, 32768)
                            }
                        }
                    }
                    if (targetFile.exists()) targetFile.delete()
                    tempFile.renameTo(targetFile)
                }
                val opened = SQLiteDatabase.openDatabase(
                    targetFile.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY
                )
                db = opened
                opened.rawQuery("SELECT COUNT(*) FROM words", null).use { c ->
                    if (c.moveToFirst()) cachedWordCount = c.getInt(0)
                }
                true
            }.getOrDefault(false)
        }
    }

    fun getWordCount(): Int = cachedWordCount

    fun closeLanguagePack(langCode: String) {
        val code = langCode.trim().lowercase()
        if (code == "en") return
        packDbs.remove(code)?.let { handle ->
            runCatching { if (handle.isOpen) handle.close() }
        }
        hotLookupCache.evictAll()
    }

    fun reloadLanguagePack(langCode: String) {
        closeLanguagePack(langCode)
        openPackDatabaseIfInstalled(langCode)
    }

    fun isLanguageAvailableOffline(lang: AppLanguage): Boolean {
        return when (lang) {
            AppLanguage.EN, AppLanguage.ZH -> true
            AppLanguage.AUTO -> true
            else -> {
                val f = dbFileForLanguage(context, lang.code)
                f.exists() && f.length() > 8192L
            }
        }
    }

    private fun openPackDatabaseIfInstalled(langCode: String): SQLiteDatabase? {
        val code = langCode.trim().lowercase()
        if (code == "en") return db
        packDbs[code]?.takeIf { it.isOpen }?.let { return it }
        val file = dbFileForLanguage(context, code)
        if (!file.exists() || file.length() < 8192L) return null
        return runCatching {
            val opened = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            packDbs[code] = opened
            opened
        }.getOrNull()
    }

    suspend fun lookup(
        rawQuery: String,
        sourceLang: AppLanguage = AppLanguage.EN,
        targetLang: AppLanguage = AppLanguage.ZH
    ): TranslationResult? = withContext(Dispatchers.IO) {
        val effectiveSrc = if (sourceLang == AppLanguage.AUTO) {
            LanguageSupport.detectLanguage(rawQuery, AppLanguage.EN)
        } else {
            sourceLang
        }

        val cleaned = LanguageSupport.cleanWord(rawQuery, effectiveSrc)
        if (cleaned.isEmpty()) return@withContext null
        val lower = cleaned.lowercase()

        val cacheKey = "${effectiveSrc.code}:${targetLang.code}:$lower"
        hotLookupCache.get(cacheKey)?.let { return@withContext it }

        // Reverse Chinese -> Foreign lookup when source text is Chinese!
        if (effectiveSrc == AppLanguage.ZH) {
            val rev = reverseLookupFromChinese(cleaned, targetLang)
            if (rev != null) hotLookupCache.put(cacheKey, rev)
            return@withContext rev
        }

        val database: SQLiteDatabase = if (effectiveSrc == AppLanguage.EN) {
            if (!ensureReady()) return@withContext null
            db ?: return@withContext null
        } else {
            openPackDatabaseIfInstalled(effectiveSrc.code) ?: return@withContext null
        }

        val rawHit = lookupInDatabase(database, cleaned, lower, effectiveSrc) ?: return@withContext null
        val adapted = adaptResultToTarget(rawHit, effectiveSrc, targetLang)
        hotLookupCache.put(cacheKey, adapted)
        adapted
    }

    private fun adaptResultToTarget(
        hit: TranslationResult,
        srcLang: AppLanguage,
        targetLang: AppLanguage
    ): TranslationResult {
        val packLabel = if (srcLang == AppLanguage.EN) "离线词典 (ECDICT)" else "离线词包 (${srcLang.label})"
        val primaryMeaning = when (targetLang) {
            AppLanguage.EN -> hit.englishDef.ifBlank { hit.chineseMeaning }
            AppLanguage.ZH -> hit.chineseMeaning.ifBlank { hit.englishDef }
            else -> hit.chineseMeaning.ifBlank { hit.englishDef }
        }
        return hit.copy(
            chineseMeaning = primaryMeaning,
            sourceLanguage = srcLang.code,
            targetLanguage = targetLang.code,
            sourceLabel = packLabel
        )
    }

    private suspend fun reverseLookupFromChinese(
        zhWord: String,
        targetLang: AppLanguage
    ): TranslationResult? {
        val targetDb: SQLiteDatabase? = when (targetLang) {
            AppLanguage.EN, AppLanguage.ZH, AppLanguage.AUTO -> {
                if (ensureReady()) db else null
            }
            else -> openPackDatabaseIfInstalled(targetLang.code) ?: (if (ensureReady()) db else null)
        }
        val sq = targetDb ?: return null
        val matches = mutableListOf<String>()
        runCatching {
            sq.rawQuery(
                "SELECT word, phonetic, translation FROM words WHERE translation LIKE ? LIMIT 6",
                arrayOf("%$zhWord%")
            ).use { c ->
                while (c.moveToNext()) {
                    val w = c.getString(0)
                    val ph = c.getString(1).orEmpty()
                    val tr = normalizeNewlines(c.getString(2)).lineSequence().firstOrNull().orEmpty()
                    val phStr = if (ph.isNotBlank()) " /$ph/" else ""
                    matches.add("• $w$phStr — $tr")
                }
            }
        }
        if (matches.isEmpty()) return null
        return TranslationResult(
            query = zhWord,
            displayWord = zhWord,
            lemma = zhWord,
            chineseMeaning = matches.joinToString("\n"),
            sourceLanguage = AppLanguage.ZH.code,
            targetLanguage = targetLang.code,
            sourceLabel = "离线反查词库"
        )
    }

    private fun lookupInDatabase(
        database: SQLiteDatabase,
        cleaned: String,
        lower: String,
        lang: AppLanguage
    ): TranslationResult? {
        // 1. Direct exact match
        val exact = queryWordExact(database, lower)
        val lemmaInfo = queryLemma(database, lower)

        if (exact != null) {
            val isPointerOnly = lemmaInfo != null &&
                lemmaInfo.first != lower &&
                exact.chineseMeaning.lines().all { line ->
                    val t = line.trim()
                    t.isEmpty() || (t.contains(lemmaInfo.first, ignoreCase = true) &&
                        (t.contains("的过去") || t.contains("的复数") || t.contains("的现在分词") ||
                            t.contains("的第三人称") || t.contains("的比较级") || t.contains("的最高级") ||
                            t.contains("分词") || t.contains("变形") || t.contains("变位")))
                }

            if (isPointerOnly && lemmaInfo != null) {
                val baseHit = queryWordExact(database, lemmaInfo.first)
                if (baseHit != null) {
                    return baseHit.copy(
                        query = cleaned,
                        displayWord = cleaned,
                        lemma = baseHit.displayWord.lowercase(),
                        formNote = "${baseHit.displayWord} 的${lemmaInfo.second}"
                    )
                }
            }

            val formNote = if (lemmaInfo != null && lemmaInfo.first != lower) {
                "亦为 ${lemmaInfo.first} 的${lemmaInfo.second}"
            } else {
                ""
            }
            return exact.copy(
                query = cleaned,
                lemma = exact.displayWord.lowercase(),
                formNote = formNote
            )
        }

        // 2. Lemma table lookup
        if (lemmaInfo != null) {
            val baseResult = queryWordExact(database, lemmaInfo.first)
            if (baseResult != null) {
                return baseResult.copy(
                    query = cleaned,
                    displayWord = cleaned,
                    lemma = baseResult.displayWord,
                    formNote = "${baseResult.displayWord} 的${lemmaInfo.second}"
                )
            }
        }

        // 3. Multilingual morphological stemming / de-inflection fallback (EN/JA/KO/DE/ES/FR/PT/IT/RU)
        for ((candidate, formLabel) in LanguageSupport.generateMorphCandidates(cleaned, lang)) {
            val candLower = candidate.lowercase()
            val hit = queryWordExact(database, candLower)
                ?: queryLemma(database, candLower)?.let { l -> queryWordExact(database, l.first) }
            if (hit != null) {
                return hit.copy(
                    query = cleaned,
                    displayWord = cleaned,
                    lemma = hit.displayWord,
                    formNote = "${hit.displayWord} · $formLabel"
                )
            }
        }

        // 4. Strip-word normalized fallback
        val sw = lower.replace(Regex("[^\\p{L}\\p{N}]"), "")
        if (sw.isNotEmpty() && sw != lower) {
            val swHit = queryBySw(database, sw)
            if (swHit != null) {
                return swHit.copy(query = cleaned)
            }
        }

        return null
    }

    private fun queryWordExact(database: SQLiteDatabase, wordLower: String): TranslationResult? {
        database.rawQuery(
            "SELECT word, phonetic, definition, translation, tag, collins, oxford FROM words WHERE word_lower = ? LIMIT 1",
            arrayOf(wordLower)
        ).use { c ->
            if (!c.moveToFirst()) return null
            val word = c.getString(0).orEmpty()
            val phonetic = c.getString(1).orEmpty()
            val definition = normalizeNewlines(c.getString(2).orEmpty())
            val translation = normalizeNewlines(c.getString(3).orEmpty())
            val tagRaw = c.getString(4).orEmpty()
            val collins = if (c.isNull(5)) 0 else c.getInt(5)
            val oxford = !c.isNull(6) && c.getInt(6) == 1

            val tags = tagRaw.split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .map { TAG_DISPLAY_MAP[it.lowercase()] ?: it }
                .distinct()

            return TranslationResult(
                query = word,
                displayWord = word,
                lemma = word,
                phoneticUs = phonetic,
                chineseMeaning = translation,
                englishDef = definition,
                tags = tags,
                collins = collins,
                oxford = oxford,
                isPhrase = word.contains(' '),
                sourceLabel = "离线词典 (ECDICT)"
            )
        }
    }

    private fun queryBySw(database: SQLiteDatabase, sw: String): TranslationResult? {
        database.rawQuery(
            "SELECT word, phonetic, definition, translation, tag, collins, oxford FROM words WHERE sw = ? LIMIT 1",
            arrayOf(sw)
        ).use { c ->
            if (!c.moveToFirst()) return null
            val word = c.getString(0).orEmpty()
            return TranslationResult(
                query = word,
                displayWord = word,
                lemma = word,
                phoneticUs = c.getString(1).orEmpty(),
                englishDef = normalizeNewlines(c.getString(2).orEmpty()),
                chineseMeaning = normalizeNewlines(c.getString(3).orEmpty()),
                tags = c.getString(4).orEmpty().split(Regex("\\s+")).filter { it.isNotBlank() }.map { TAG_DISPLAY_MAP[it.lowercase()] ?: it },
                collins = if (c.isNull(5)) 0 else c.getInt(5),
                oxford = !c.isNull(6) && c.getInt(6) == 1,
                isPhrase = word.contains(' '),
                sourceLabel = "离线词典 (ECDICT)"
            )
        }
    }

    private fun queryLemma(database: SQLiteDatabase, inflected: String): Pair<String, String>? {
        database.rawQuery(
            "SELECT base_word, form_type FROM lemmas WHERE inflected = ? LIMIT 1",
            arrayOf(inflected)
        ).use { c ->
            return if (c.moveToFirst()) {
                c.getString(0) to c.getString(1)
            } else {
                null
            }
        }
    }

    /**
     * Returns unambiguous grammatical inflections of [baseWordLower] (excluding standalone homonyms
     * like "evening" for "even" or "rose" for "rise"), cached in memory for O(1) reader highlighting.
     */
    fun getSafeInflections(baseWordLower: String, langCode: String = "en"): Set<String> {
        val clean = baseWordLower.trim().lowercase()
        if (clean.length < 2 || clean.contains(' ')) return emptySet()
        val cacheKey = "${langCode.lowercase()}:$clean"
        inflectionCache[cacheKey]?.let { return it }

        val database = (if (langCode.equals("en", true)) db else openPackDatabaseIfInstalled(langCode))
            ?: return emptySet()
        if (!database.isOpen) return emptySet()

        val result: Set<String> = runCatching {
            val out = HashSet<String>()
            database.rawQuery(
                """
                SELECT l.inflected, w.translation
                FROM lemmas l
                LEFT JOIN words w ON w.word_lower = l.inflected
                WHERE l.base_word = ?
                """.trimIndent(),
                arrayOf(clean)
            ).use { c ->
                while (c.moveToNext()) {
                    val inflected = c.getString(0)?.trim()?.lowercase().orEmpty()
                    if (inflected.length < 2) continue
                    val trans = if (c.isNull(1)) null else c.getString(1)
                    if (!langCode.equals("en", ignoreCase = true) ||
                        trans.isNullOrBlank() ||
                        trans.contains(clean, ignoreCase = true)
                    ) {
                        out.add(inflected)
                    }
                }
            }
            out
        }.getOrDefault(emptySet())

        if (database.isOpen) {
            inflectionCache[cacheKey] = result
        }
        return result
    }

    private fun normalizeNewlines(raw: String): String {
        return raw.replace("\\n", "\n").replace("\r\n", "\n").trim()
    }
}

