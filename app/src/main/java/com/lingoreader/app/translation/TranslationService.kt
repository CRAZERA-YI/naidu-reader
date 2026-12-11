package com.lingoreader.app.translation

import com.google.gson.Gson
import com.lingoreader.app.data.db.AppDatabaseHelper
import com.lingoreader.app.data.model.AppLanguage
import com.lingoreader.app.data.model.AppSettings
import com.lingoreader.app.data.model.OnlineEngine
import com.lingoreader.app.data.model.TranslationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class TranslationService(
    val offlineDictionary: OfflineDictionary,
    private val db: AppDatabaseHelper
) {
    private val gson = Gson()

    private fun cacheKeyFor(word: String, src: AppLanguage, tgt: AppLanguage): String {
        val w = word.trim().lowercase()
        return if (src == AppLanguage.EN && tgt == AppLanguage.ZH) w else "${src.code}:${tgt.code}:$w"
    }

    /**
     * Instant lookup (< 2ms): checks local SQLite rich cache first, then falls back to installed offline pack (.zdb).
     */
    suspend fun lookupWordFast(
        rawWord: String,
        sourceLang: AppLanguage = AppLanguage.EN,
        targetLang: AppLanguage = AppLanguage.ZH
    ): TranslationResult? = withContext(Dispatchers.IO) {
        val effSrc = if (sourceLang == AppLanguage.AUTO) {
            LanguageSupport.detectLanguage(rawWord, AppLanguage.EN)
        } else {
            sourceLang
        }
        val cleaned = LanguageSupport.cleanWord(rawWord, effSrc)
        if (cleaned.isEmpty()) return@withContext null

        // 1. Check local SQLite rich cache first
        loadCachedRich(cacheKeyFor(cleaned, effSrc, targetLang))?.let { return@withContext it }

        // 2. Query installed offline pack (built-in English ECDICT or downloaded JA/KO/DE/ES/FR/PT/IT/RU pack)
        val offline = offlineDictionary.lookup(cleaned, effSrc, targetLang)
        if (offline != null && offline.lemma.isNotBlank() && !offline.lemma.equals(cleaned, ignoreCase = true)) {
            val cachedLemma = loadCachedRich(cacheKeyFor(offline.lemma, effSrc, targetLang))
            if (cachedLemma != null) {
                return@withContext cachedLemma.copy(
                    query = cleaned,
                    displayWord = cleaned,
                    lemma = offline.lemma,
                    formNote = offline.formNote.ifBlank { cachedLemma.formNote }
                )
            }
        }
        offline
    }

    /**
     * Enrich or look up a word online across all 10 languages and arbitrary sourceLang <-> targetLang pairs,
     * persisting rich dictionary entries in SQLite for instant offline reuse.
     */
    suspend fun lookupWordOnline(
        rawWord: String,
        existingOffline: TranslationResult?,
        sourceLang: AppLanguage = AppLanguage.EN,
        targetLang: AppLanguage = AppLanguage.ZH
    ): TranslationResult = withContext(Dispatchers.IO) {
        val effSrc = if (sourceLang == AppLanguage.AUTO) {
            LanguageSupport.detectLanguage(rawWord, AppLanguage.EN)
        } else {
            sourceLang
        }
        val cleaned = LanguageSupport.cleanWord(rawWord, effSrc).ifBlank { rawWord.trim() }
        val lemma = existingOffline?.lemma?.takeIf { it.isNotBlank() } ?: ""

        // Case A: Translating into Chinese -> use Youdao rich multilingual dictionary (ec/jc/newjc/kc/fc/multle)
        if (targetLang == AppLanguage.ZH && effSrc != AppLanguage.ZH) {
            var youdao = OnlineTranslator.lookupYoudao(cleaned, effSrc)

            // If tapped word is inflected/conjugated (e.g. "食べました" -> "食べる", "habló" -> "hablar"), also try base candidate!
            if (youdao == null || (youdao.chineseMeaning.isBlank() && youdao.senseGroups.isEmpty())) {
                val baseCandidates = buildList {
                    if (lemma.isNotBlank() && !lemma.equals(cleaned, ignoreCase = true)) add(lemma to "")
                    addAll(LanguageSupport.generateMorphCandidates(cleaned, effSrc).take(4))
                }
                for ((cand, formLabel) in baseCandidates) {
                    val baseHit = OnlineTranslator.lookupYoudao(cand, effSrc)
                    if (baseHit != null && baseHit.chineseMeaning.isNotBlank()) {
                        youdao = baseHit.copy(
                            query = cleaned,
                            displayWord = cleaned,
                            lemma = cand,
                            formNote = if (formLabel.isNotBlank()) "$cand · $formLabel" else existingOffline?.formNote.orEmpty()
                        )
                        break
                    }
                }
            } else if (effSrc == AppLanguage.EN && lemma.isNotBlank() && !lemma.equals(cleaned, ignoreCase = true) &&
                youdao.collinsSenses.isEmpty() && youdao.senseGroups.isEmpty()
            ) {
                OnlineTranslator.lookupYoudao(lemma, AppLanguage.EN)?.let { baseYd ->
                    youdao = mergeYoudaoBase(inflected = youdao!!, base = baseYd)
                }
            }

            if (youdao != null) {
                val merged = mergeOfflineAndOnline(cleaned, existingOffline, youdao!!, effSrc, targetLang)
                saveCachedRich(cacheKeyFor(cleaned, effSrc, targetLang), merged)
                return@withContext merged
            }
        }

        // Case B: Arbitrary A <-> B mutual translation (e.g. JA -> EN, ES -> FR, ZH -> JA, or IT -> ZH fallback)
        val mutualOnline = OnlineTranslator.translateYoudaoMutual(cleaned, effSrc, targetLang)
            ?: OnlineTranslator.translateGoogle(cleaned, effSrc, targetLang)
            ?: OnlineTranslator.translateMyMemory(cleaned, effSrc, targetLang)

        if (mutualOnline != null) {
            val merged = mergeOfflineAndOnline(cleaned, existingOffline, mutualOnline, effSrc, targetLang)
            saveCachedRich(cacheKeyFor(cleaned, effSrc, targetLang), merged)
            return@withContext merged
        }

        if (existingOffline != null) return@withContext existingOffline

        val packHint = if (effSrc.isDownloadablePack && !offlineDictionary.isLanguageAvailableOffline(effSrc)) {
            "可在「设置 → 多语种离线语言包」下载${effSrc.label}词包以支持断网查词"
        } else {
            "离线词库未收录该词，且当前网络不可用"
        }
        TranslationResult(
            query = cleaned,
            displayWord = cleaned,
            sourceLanguage = effSrc.code,
            targetLanguage = targetLang.code,
            error = packHint
        )
    }

    private fun mergeYoudaoBase(inflected: TranslationResult, base: TranslationResult): TranslationResult {
        return base.copy(
            query = inflected.query,
            displayWord = inflected.displayWord,
            phoneticUk = inflected.phoneticUk.ifBlank { base.phoneticUk },
            phoneticUs = inflected.phoneticUs.ifBlank { base.phoneticUs },
            chineseMeaning = base.chineseMeaning.ifBlank { inflected.chineseMeaning },
            examples = if (base.examples.isNotEmpty()) base.examples else inflected.examples
        )
    }

    private fun mergeOfflineAndOnline(
        cleanedQuery: String,
        offline: TranslationResult?,
        online: TranslationResult,
        srcLang: AppLanguage,
        tgtLang: AppLanguage
    ): TranslationResult {
        if (offline == null) {
            return online.copy(
                query = cleanedQuery,
                lemma = online.lemma.ifBlank { online.displayWord },
                sourceLanguage = srcLang.code,
                targetLanguage = tgtLang.code
            )
        }
        val bestMeaning = when {
            tgtLang != AppLanguage.ZH && tgtLang != AppLanguage.EN ->
                online.chineseMeaning.ifBlank { offline.chineseMeaning }
            online.chineseMeaning.length >= offline.chineseMeaning.length && online.chineseMeaning.isNotBlank() ->
                online.chineseMeaning
            offline.chineseMeaning.isNotBlank() && online.chineseMeaning.isNotBlank() &&
                !offline.chineseMeaning.contains(online.chineseMeaning) ->
                "${online.chineseMeaning}\n${offline.chineseMeaning}"
            else -> online.chineseMeaning.ifBlank { offline.chineseMeaning }
        }

        return online.copy(
            query = cleanedQuery,
            displayWord = cleanedQuery,
            lemma = offline.lemma.ifBlank { online.lemma.ifBlank { online.displayWord } },
            formNote = offline.formNote.ifBlank { online.formNote },
            phoneticUk = online.phoneticUk.ifBlank { offline.phoneticUk },
            phoneticUs = online.phoneticUs.ifBlank { offline.phoneticUs },
            chineseMeaning = bestMeaning,
            englishDef = online.englishDef.ifBlank { offline.englishDef },
            tags = (online.tags + offline.tags).distinct(),
            collins = maxOf(offline.collins, online.collins),
            oxford = offline.oxford || online.oxford,
            isRichLoaded = true,
            sourceLanguage = srcLang.code,
            targetLanguage = tgtLang.code,
            sourceLabel = buildString {
                append(online.sourceLabel.ifBlank { "在线词典" })
                if (offline.chineseMeaning.isNotBlank() || offline.englishDef.isNotBlank()) {
                    append(" + 离线词库")
                }
            }
        )
    }

    private fun loadCachedRich(cacheKey: String): TranslationResult? {
        val json = db.getCachedDictJson(cacheKey) ?: return null
        return runCatching {
            val parsed = gson.fromJson(json, TranslationResult::class.java) ?: return null
            val safeSrc: String? = parsed.sourceLanguage
            val safeTgt: String? = parsed.targetLanguage
            parsed.copy(
                isRichLoaded = true,
                sourceLanguage = if (safeSrc.isNullOrBlank()) "en" else safeSrc,
                targetLanguage = if (safeTgt.isNullOrBlank()) "zh" else safeTgt
            )
        }.getOrNull()
    }

    private fun saveCachedRich(cacheKey: String, result: TranslationResult) {
        if (!result.hasRichDetails && result.chineseMeaning.isBlank()) return
        runCatching {
            db.putCachedDictJson(cacheKey, gson.toJson(result))
        }
    }

    /**
     * Translate a selected phrase, sentence, or free-form paragraph between any two languages (sourceLang <-> targetLang).
     */
    suspend fun translateSelection(
        rawText: String,
        contextSentence: String,
        settings: AppSettings,
        sourceLang: AppLanguage = AppLanguage.AUTO,
        targetLang: AppLanguage = AppLanguage.fromCode(settings.targetLanguage)
    ): TranslationResult = withContext(Dispatchers.IO) {
        val clean = rawText.trim().replace(Regex("\\s+"), " ")
        val effSrc = if (sourceLang == AppLanguage.AUTO) {
            LanguageSupport.detectLanguage(clean, AppLanguage.EN)
        } else {
            sourceLang
        }

        val isSingleToken = if (effSrc == AppLanguage.JA || effSrc == AppLanguage.ZH) {
            clean.length <= 6 && !clean.any { it in "。、！？，,.!?" }
        } else {
            clean.split(" ").filter { it.isNotBlank() }.size == 1
        }

        if (isSingleToken) {
            val fast = lookupWordFast(clean, effSrc, targetLang)
            if (fast != null && fast.isRichLoaded) return@withContext fast
            return@withContext lookupWordOnline(clean, fast, effSrc, targetLang)
        }

        val words = clean.split(" ").filter { it.isNotBlank() }
        val offlinePhrase = if (words.size <= 4) offlineDictionary.lookup(clean, effSrc, targetLang) else null

        if (settings.aiEnabled && settings.aiApiKey.isNotBlank()) {
            val aiRes = OnlineTranslator.translateWithAi(clean, contextSentence, settings, effSrc, targetLang)
            if (aiRes.isSuccess) {
                val aiText = aiRes.getOrThrow()
                return@withContext (offlinePhrase ?: TranslationResult(
                    query = clean,
                    displayWord = clean,
                    isPhrase = true,
                    sourceLanguage = effSrc.code,
                    targetLanguage = targetLang.code
                )).copy(
                    chineseMeaning = offlinePhrase?.chineseMeaning?.ifBlank { aiText } ?: aiText,
                    aiExplanation = if (offlinePhrase != null) aiText else "",
                    isRichLoaded = true,
                    sourceLabel = "AI 多语互译 (${effSrc.label} → ${targetLang.label})"
                )
            }
        }

        val youdaoDict = if (targetLang == AppLanguage.ZH && words.size <= 4 && clean.length <= 24) {
            OnlineTranslator.lookupYoudao(clean, effSrc)
        } else {
            null
        }

        val onlineSentence: TranslationResult? = when (settings.onlineEngine) {
            OnlineEngine.AUTO -> {
                if (youdaoDict != null && youdaoDict.chineseMeaning.isNotBlank()) {
                    youdaoDict
                } else {
                    OnlineTranslator.translateYoudaoMutual(clean, effSrc, targetLang)
                        ?: OnlineTranslator.translateMyMemory(clean, effSrc, targetLang)
                        ?: OnlineTranslator.translateGoogle(clean, effSrc, targetLang)
                }
            }
            OnlineEngine.MYMEMORY -> {
                OnlineTranslator.translateMyMemory(clean, effSrc, targetLang)
                    ?: OnlineTranslator.translateYoudaoMutual(clean, effSrc, targetLang)
                    ?: OnlineTranslator.translateGoogle(clean, effSrc, targetLang)
            }
            OnlineEngine.GOOGLE -> {
                OnlineTranslator.translateGoogle(clean, effSrc, targetLang)
                    ?: OnlineTranslator.translateYoudaoMutual(clean, effSrc, targetLang)
                    ?: OnlineTranslator.translateMyMemory(clean, effSrc, targetLang)
            }
            OnlineEngine.YOUDAO_ONLY -> {
                youdaoDict ?: OnlineTranslator.translateYoudaoMutual(clean, effSrc, targetLang)
            }
        }

        if (onlineSentence != null) {
            return@withContext onlineSentence.copy(
                examples = onlineSentence.examples.ifEmpty { youdaoDict?.examples.orEmpty() },
                phrases = onlineSentence.phrases.ifEmpty { youdaoDict?.phrases.orEmpty() },
                isPhrase = true,
                isRichLoaded = true,
                sourceLanguage = effSrc.code,
                targetLanguage = targetLang.code
            )
        }

        if (offlinePhrase != null) return@withContext offlinePhrase

        val glossary = buildOfflineGlossary(words, effSrc, targetLang)
        if (glossary.isNotBlank()) {
            return@withContext TranslationResult(
                query = clean,
                displayWord = clean,
                chineseMeaning = glossary,
                isPhrase = true,
                sourceLanguage = effSrc.code,
                targetLanguage = targetLang.code,
                sourceLabel = "离线逐词解析（当前无网络）"
            )
        }

        TranslationResult(
            query = clean,
            displayWord = clean,
            isPhrase = true,
            sourceLanguage = effSrc.code,
            targetLanguage = targetLang.code,
            error = "在线互译暂时不可用，请检查网络连接或在设置中下载对应离线语言包"
        )
    }

    suspend fun requestAiExplanation(
        text: String,
        contextSentence: String,
        settings: AppSettings,
        sourceLang: AppLanguage = AppLanguage.AUTO,
        targetLang: AppLanguage = AppLanguage.fromCode(settings.targetLanguage)
    ): Result<String> {
        return OnlineTranslator.translateWithAi(text, contextSentence, settings, sourceLang, targetLang)
    }

    private suspend fun buildOfflineGlossary(
        words: List<String>,
        srcLang: AppLanguage,
        tgtLang: AppLanguage
    ): String {
        val lines = mutableListOf<String>()
        val seen = HashSet<String>()
        for (raw in words) {
            val cleaned = LanguageSupport.cleanWord(raw, srcLang).lowercase()
            if (cleaned.length < 2 || !seen.add(cleaned)) continue
            val hit = offlineDictionary.lookup(cleaned, srcLang, tgtLang)
            if (hit != null && hit.chineseMeaning.isNotBlank()) {
                val firstLine = hit.chineseMeaning.lineSequence().firstOrNull().orEmpty()
                lines.add("• ${hit.displayWord}: $firstLine")
            }
            if (lines.size >= 8) break
        }
        return lines.joinToString("\n")
    }
}
