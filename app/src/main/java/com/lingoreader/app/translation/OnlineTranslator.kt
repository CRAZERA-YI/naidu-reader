package com.lingoreader.app.translation

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lingoreader.app.data.model.AppLanguage
import com.lingoreader.app.data.model.AppSettings
import com.lingoreader.app.data.model.CollinsSense
import com.lingoreader.app.data.model.DetailedSense
import com.lingoreader.app.data.model.ExampleSentence
import com.lingoreader.app.data.model.PhraseItem
import com.lingoreader.app.data.model.RelatedWordEntry
import com.lingoreader.app.data.model.RelatedWordGroup
import com.lingoreader.app.data.model.SenseGroup
import com.lingoreader.app.data.model.SynonymGroup
import com.lingoreader.app.data.model.TranslationResult
import com.lingoreader.app.data.model.WordForm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object OnlineTranslator {

    private const val CONNECT_TIMEOUT_MS = 5500
    private const val READ_TIMEOUT_MS = 9000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

    private val YOUDAO_MOBILE_RESULT_REGEX =
        Regex("""id="translateResult"[^>]*>\s*<li>([\s\S]*?)</li>""", RegexOption.IGNORE_CASE)

    suspend fun lookupYoudao(
        query: String,
        sourceLang: AppLanguage = AppLanguage.EN
    ): TranslationResult? = withContext(Dispatchers.IO) {
        runCatching {
            val clean = query.trim()
            val effLang = if (sourceLang == AppLanguage.AUTO) {
                LanguageSupport.detectLanguage(clean, AppLanguage.EN)
            } else {
                sourceLang
            }
            val encoded = URLEncoder.encode(clean, "UTF-8")
            val leParam = if (effLang == AppLanguage.EN) "" else "&le=${effLang.youdaoCode}"
            val body = httpGet("https://dict.youdao.com/jsonapi?q=$encoded$leParam")
            parseYoudaoJson(clean, body, effLang)
        }.getOrNull()
    }

    /**
     * Parses Youdao rich dictionary API across English (ec/expand_ec/collins) AND
     * Japanese (jc/newjc), Korean (kc/longchao-kc), French (fc), German/Spanish/Portuguese/Russian (multle).
     */
    fun parseYoudaoJson(
        query: String,
        body: String,
        sourceLang: AppLanguage = AppLanguage.EN
    ): TranslationResult? {
        val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return null

        var ukPhone = ""
        var usPhone = ""
        var returnPhrase = ""
        val meanings = mutableListOf<String>()
        val tags = mutableListOf<String>()
        val wordForms = mutableListOf<WordForm>()
        val senseGroups = mutableListOf<SenseGroup>()
        val collinsSenses = mutableListOf<CollinsSense>()
        val phrases = mutableListOf<PhraseItem>()
        val synonyms = mutableListOf<SynonymGroup>()
        val relatedWords = mutableListOf<RelatedWordGroup>()
        val webTranslations = mutableListOf<String>()
        val examples = mutableListOf<ExampleSentence>()
        val englishDefs = mutableListOf<String>()

        // 1. Primary English EC dictionary
        root.obj("ec")?.arr("word")?.firstOrNull()?.asObjOrNull()?.let { wordObj ->
            returnPhrase = wordObj.str("return-phrase")
            ukPhone = wordObj.str("ukphone")
            usPhone = wordObj.str("usphone")

            wordObj.arr("trs")?.forEach { trElem ->
                val trObj = trElem.asObjOrNull() ?: return@forEach
                trObj.arr("tr")?.forEach { inner ->
                    inner.asObjOrNull()?.obj("l")?.arr("i")?.forEach { line ->
                        val text = cleanHtml(line.asStrOrEmpty())
                        if (text.isNotEmpty() && text !in meanings) meanings.add(text)
                    }
                }
            }

            wordObj.arr("wfs")?.forEach { wfElem ->
                val wf = wfElem.asObjOrNull()?.obj("wf") ?: return@forEach
                val name = wf.str("name")
                val value = wf.str("value")
                if (name.isNotEmpty() && value.isNotEmpty()) wordForms.add(WordForm(name, value))
            }
        }

        // 1B. Japanese Dictionary (jc + newjc JLPT tags & exam sentences)
        root.obj("jc")?.arr("word")?.firstOrNull()?.asObjOrNull()?.let { wordObj ->
            if (returnPhrase.isEmpty()) {
                returnPhrase = wordObj.obj("return-phrase")?.obj("l")?.str("i").orEmpty()
            }
            val ph = wordObj.str("phone")
            if (ph.isNotEmpty() && usPhone.isEmpty()) usPhone = ph
            extractMultilingualTrs(wordObj.arr("trs"), meanings, senseGroups, examples)
        }
        root.obj("newjc")?.let { njc ->
            njc.arr("exam_type")?.forEach { et ->
                val badge = et.asStrOrEmpty()
                if (badge.isNotEmpty() && badge !in tags) tags.add("JLPT $badge")
            }
            njc.obj("word")?.let { wObj ->
                val kana = wObj.obj("head")?.str("pjm").orEmpty()
                val tone = wObj.obj("head")?.str("tone").orEmpty()
                if (kana.isNotEmpty() && usPhone.isEmpty()) {
                    usPhone = if (tone.isNotEmpty()) "$kana $tone" else kana
                }
            }
            njc.obj("ja_exam_sents")?.arr("sents")?.take(4)?.forEach { sElem ->
                val sObj = sElem.asObjOrNull() ?: return@forEach
                val jaSent = cleanHtml(sObj.str("sent"))
                val zhSent = cleanHtml(sObj.str("sentTrans"))
                val lvl = sObj.str("level")
                if (jaSent.isNotEmpty() && zhSent.isNotEmpty()) {
                    examples.add(ExampleSentence(jaSent, zhSent, if (lvl.isNotEmpty()) "JLPT $lvl 真题" else "日语真题"))
                }
            }
        }

        // 1C. Korean Dictionary (kc + longchao-kc)
        for (koKey in listOf("kc", "longchao-kc")) {
            root.obj(koKey)?.arr("word")?.firstOrNull()?.asObjOrNull()?.let { wordObj ->
                if (returnPhrase.isEmpty()) {
                    returnPhrase = wordObj.obj("return-phrase")?.obj("l")?.str("i").orEmpty()
                }
                val ph = wordObj.str("phone")
                if (ph.isNotEmpty() && usPhone.isEmpty()) usPhone = ph
                extractMultilingualTrs(wordObj.arr("trs"), meanings, senseGroups, examples)
            }
        }

        // 1D. French Dictionary (fc) & European / Russian Multilingual Dictionary (multle)
        for (euKey in listOf("fc", "multle")) {
            root.obj(euKey)?.arr("word")?.firstOrNull()?.asObjOrNull()?.let { wordObj ->
                if (returnPhrase.isEmpty()) {
                    returnPhrase = wordObj.obj("return-phrase")?.obj("l")?.str("i")
                        ?.ifBlank { wordObj.str("return-phrase") }.orEmpty()
                }
                val ph = wordObj.str("phone")
                if (ph.isNotEmpty() && usPhone.isEmpty()) usPhone = ph
                extractMultilingualTrs(wordObj.arr("trs"), meanings, senseGroups, examples)
            }
        }

        // 2. Expanded EC
        root.obj("expand_ec")?.arr("word")?.forEach { wElem ->
            val wObj = wElem.asObjOrNull() ?: return@forEach
            val pos = wObj.str("pos").ifBlank { "释义" }
            val detailedList = mutableListOf<DetailedSense>()

            wObj.arr("transList")?.forEach { tElem ->
                val tObj = tElem.asObjOrNull() ?: return@forEach
                val trans = cleanHtml(tObj.str("trans"))
                if (trans.isEmpty()) return@forEach
                val contentObj = tObj.obj("content")
                val detailPos = contentObj?.str("detailPos").orEmpty()
                val senseExamples = mutableListOf<ExampleSentence>()
                contentObj?.arr("sents")?.take(2)?.forEach { sElem ->
                    val sObj = sElem.asObjOrNull() ?: return@forEach
                    val eng = cleanHtml(sObj.str("sentOrig"))
                    val chn = cleanHtml(sObj.str("sentTrans"))
                    val src = sObj.str("source")
                    if (eng.isNotEmpty() && chn.isNotEmpty()) {
                        senseExamples.add(ExampleSentence(eng, chn, src))
                    }
                }
                detailedList.add(DetailedSense(trans, detailPos, senseExamples))
            }
            if (detailedList.isNotEmpty()) senseGroups.add(SenseGroup(pos, detailedList))
        }

        // 3. Collins Bilingual Dictionary
        var collinsIdx = 1
        root.obj("collins")?.arr("collins_entries")?.forEach { ceElem ->
            val ceObj = ceElem.asObjOrNull() ?: return@forEach
            ceObj.obj("entries")?.arr("entry")?.forEach { entryElem ->
                val tranEntries = entryElem.asObjOrNull()?.arr("tran_entry") ?: return@forEach
                for (teElem in tranEntries) {
                    val teObj = teElem.asObjOrNull() ?: continue
                    val explanation = cleanHtml(teObj.str("tran"))
                    if (explanation.isEmpty()) continue
                    val posObj = teObj.obj("pos_entry")
                    val pos = posObj?.str("pos").orEmpty()
                    val posTips = posObj?.str("pos_tips").orEmpty()

                    val cExamples = mutableListOf<ExampleSentence>()
                    teObj.obj("exam_sents")?.arr("sent")?.take(2)?.forEach { sentElem ->
                        val sObj = sentElem.asObjOrNull() ?: return@forEach
                        val eng = cleanHtml(sObj.str("eng_sent"))
                        val chn = cleanHtml(sObj.str("chn_sent"))
                        if (eng.isNotEmpty() && chn.isNotEmpty()) {
                            cExamples.add(ExampleSentence(eng, chn, "柯林斯"))
                        }
                    }
                    collinsSenses.add(CollinsSense(collinsIdx++, pos, posTips, explanation, cExamples))
                }
            }
        }

        // 4. Phrases, Synonyms, Derivatives
        root.obj("phrs")?.arr("phrs")?.take(12)?.forEach { pElem ->
            val phrObj = pElem.asObjOrNull()?.obj("phr") ?: return@forEach
            val headword = cleanHtml(phrObj.obj("headword")?.obj("l")?.str("i").orEmpty())
            val tran = cleanHtml(phrObj.arr("trs")?.firstOrNull()?.asObjOrNull()?.obj("tr")?.obj("l")?.str("i").orEmpty())
            if (headword.isNotEmpty() && tran.isNotEmpty()) phrases.add(PhraseItem(headword, tran))
        }
        root.obj("syno")?.arr("synos")?.take(6)?.forEach { sElem ->
            val sObj = sElem.asObjOrNull()?.obj("syno") ?: return@forEach
            val pos = sObj.str("pos")
            val tran = cleanHtml(sObj.str("tran"))
            val ws = sObj.arr("ws")?.mapNotNull { w -> w.asObjOrNull()?.str("w")?.takeIf { it.isNotEmpty() } }.orEmpty()
            if (ws.isNotEmpty()) synonyms.add(SynonymGroup(pos, tran, ws))
        }
        root.obj("rel_word")?.arr("rels")?.forEach { rElem ->
            val relObj = rElem.asObjOrNull()?.obj("rel") ?: return@forEach
            val pos = relObj.str("pos")
            val entries = relObj.arr("words")?.mapNotNull { wElem ->
                val wObj = wElem.asObjOrNull() ?: return@mapNotNull null
                val w = wObj.str("word")
                val t = cleanHtml(wObj.str("tran"))
                if (w.isNotEmpty() && t.isNotEmpty()) RelatedWordEntry(w, t) else null
            }.orEmpty()
            if (entries.isNotEmpty()) relatedWords.add(RelatedWordGroup(pos, entries))
        }

        // 5. Web translations & bilingual sentences
        root.obj("web_trans")?.arr("web-translation")?.firstOrNull()?.asObjOrNull()
            ?.arr("trans")?.take(6)?.forEach { tElem ->
                val v = cleanHtml(tElem.asObjOrNull()?.str("value").orEmpty())
                if (v.isNotEmpty() && v !in webTranslations) webTranslations.add(v)
            }
        root.obj("ee")?.obj("word")?.arr("trs")?.forEach { posElem ->
            val posObj = posElem.asObjOrNull() ?: return@forEach
            val pos = posObj.str("pos")
            posObj.arr("tr")?.take(4)?.forEach { trElem ->
                val def = cleanHtml(trElem.asObjOrNull()?.obj("l")?.str("i").orEmpty())
                if (def.isNotEmpty()) englishDefs.add(if (pos.isNotEmpty()) "$pos $def" else def)
            }
        }
        root.obj("blng_sents_part")?.arr("sentence-pair")?.take(6)?.forEach { pairElem ->
            val obj = pairElem.asObjOrNull() ?: return@forEach
            val orig = cleanHtml(obj.str("sentence"))
            val trans = cleanHtml(obj.str("sentence-translation"))
            val src = obj.str("source")
            if (orig.isNotEmpty() && trans.isNotEmpty() && examples.none { it.english == orig }) {
                examples.add(ExampleSentence(orig, trans, src))
            }
        }

        if (meanings.isEmpty() && webTranslations.isNotEmpty()) {
            meanings.add(webTranslations.joinToString("；"))
        }
        if (meanings.isEmpty() && senseGroups.isEmpty() && collinsSenses.isEmpty() && examples.isEmpty()) {
            return null
        }

        val sourceParts = mutableListOf(if (sourceLang == AppLanguage.EN) "有道词典" else "有道${sourceLang.label}词典")
        if (collinsSenses.isNotEmpty()) sourceParts.add("柯林斯双解")

        return TranslationResult(
            query = query,
            displayWord = returnPhrase.ifBlank { query },
            phoneticUk = ukPhone,
            phoneticUs = usPhone,
            chineseMeaning = meanings.joinToString("\n"),
            englishDef = englishDefs.joinToString("\n"),
            tags = tags,
            senseGroups = senseGroups,
            collinsSenses = collinsSenses,
            wordForms = wordForms,
            phrases = phrases,
            synonyms = synonyms,
            relatedWords = relatedWords,
            webTranslations = webTranslations,
            examples = examples,
            isPhrase = query.trim().contains(' '),
            isRichLoaded = true,
            sourceLabel = sourceParts.joinToString(" · "),
            sourceLanguage = sourceLang.code,
            targetLanguage = AppLanguage.ZH.code
        )
    }

    private fun extractMultilingualTrs(
        trsArr: JsonArray?,
        meanings: MutableList<String>,
        senseGroups: MutableList<SenseGroup>,
        examples: MutableList<ExampleSentence>
    ) {
        if (trsArr == null) return
        for (trElem in trsArr) {
            val trGroup = trElem.asObjOrNull() ?: continue
            val pos = trGroup.str("pos")
            val detailed = mutableListOf<DetailedSense>()
            trGroup.arr("tr")?.forEach { innerElem ->
                val inner = innerElem.asObjOrNull() ?: return@forEach
                val lObj = inner.obj("l")
                val iElem = lObj?.get("i")
                val lines = mutableListOf<String>()
                when {
                    iElem != null && iElem.isJsonArray -> {
                        iElem.asJsonArray.forEach { item ->
                            val s = cleanHtml(item.asStrOrEmpty())
                            if (s.isNotEmpty()) lines.add(s)
                        }
                    }
                    iElem != null && iElem.isJsonPrimitive -> {
                        val s = cleanHtml(iElem.asString)
                        if (s.isNotEmpty()) lines.add(s)
                    }
                }
                val joined = lines.joinToString(" ")
                if (joined.isNotEmpty()) {
                    val displayLine = if (pos.isNotEmpty() && !joined.startsWith(pos)) "$pos $joined" else joined
                    if (displayLine !in meanings) meanings.add(displayLine)
                    detailed.add(DetailedSense(joined, pos))
                }
                // Extract embedded Korean / Japanese examples if present
                inner.obj("exam")?.arr("i")?.take(2)?.forEach { exElem ->
                    val exObj = exElem.asObjOrNull() ?: return@forEach
                    val fStr = exObj.obj("f")?.obj("l")?.get("i")?.let {
                        if (it.isJsonArray) it.asJsonArray.firstOrNull().asStrOrEmpty() else it.asStrOrEmpty()
                    }.orEmpty()
                    val nStr = exObj.obj("n")?.obj("l")?.get("i")?.let {
                        if (it.isJsonArray) it.asJsonArray.firstOrNull().asStrOrEmpty() else it.asStrOrEmpty()
                    }.orEmpty()
                    if (fStr.isNotBlank() && nStr.isNotBlank() && examples.size < 6) {
                        examples.add(ExampleSentence(cleanHtml(fStr), cleanHtml(nStr), "权威词典"))
                    }
                }
            }
            if (pos.isNotEmpty() && detailed.isNotEmpty()) {
                senseGroups.add(SenseGroup(pos, detailed))
            }
        }
    }

    /**
     * Ultra-fast domestic Youdao Mobile mutual translator (~40ms, zero proxy required).
     * Supports EN / JA / KO / FR / DE / ES / PT / RU / IT <-> ZH, plus automatic 2-hop A -> ZH -> B bridge!
     */
    suspend fun translateYoudaoMutual(
        text: String,
        sourceLang: AppLanguage,
        targetLang: AppLanguage
    ): TranslationResult? = withContext(Dispatchers.IO) {
        runCatching {
            val clean = text.trim().take(1200)
            if (clean.isEmpty()) return@runCatching null
            val effSrc = if (sourceLang == AppLanguage.AUTO) {
                LanguageSupport.detectLanguage(clean, AppLanguage.EN)
            } else {
                sourceLang
            }
            if (effSrc == targetLang) {
                return@runCatching TranslationResult(
                    query = clean,
                    displayWord = clean,
                    chineseMeaning = clean,
                    sourceLanguage = effSrc.code,
                    targetLanguage = targetLang.code,
                    isRichLoaded = true,
                    sourceLabel = "同语种原文"
                )
            }

            fun ydPairCode(lang: AppLanguage): String? = when (lang) {
                AppLanguage.ZH -> "ZH_CN"
                AppLanguage.EN -> "EN"
                AppLanguage.JA -> "JA"
                AppLanguage.KO -> "KR"
                AppLanguage.FR -> "FR"
                AppLanguage.DE -> "DE"
                AppLanguage.ES -> "SP"
                AppLanguage.PT -> "PT"
                AppLanguage.RU -> "RU"
                AppLanguage.IT -> "IT"
                AppLanguage.AUTO -> null
            }

            val srcCode = ydPairCode(effSrc)
            val tgtCode = ydPairCode(targetLang)

            val translated: String? = when {
                effSrc == AppLanguage.ZH && tgtCode != null -> {
                    queryYoudaoMobilePair(clean, "ZH_CN2$tgtCode") ?: queryYoudaoMobilePair(clean, "AUTO")
                }
                targetLang == AppLanguage.ZH && srcCode != null -> {
                    queryYoudaoMobilePair(clean, "${srcCode}2ZH_CN") ?: queryYoudaoMobilePair(clean, "AUTO")
                }
                srcCode != null && tgtCode != null -> {
                    // 2-hop fast domestic bridge: Foreign A -> ZH_CN -> Foreign B (~80ms)
                    val midZh = queryYoudaoMobilePair(clean, "${srcCode}2ZH_CN")
                        ?: queryYoudaoMobilePair(clean, "AUTO")
                    if (!midZh.isNullOrBlank()) {
                        queryYoudaoMobilePair(midZh, "ZH_CN2$tgtCode")
                    } else {
                        null
                    }
                }
                else -> queryYoudaoMobilePair(clean, "AUTO")
            }

            if (translated.isNullOrBlank()) return@runCatching null
            TranslationResult(
                query = clean,
                displayWord = clean,
                chineseMeaning = translated,
                isPhrase = clean.contains(' ') || clean.length > 12,
                isRichLoaded = true,
                sourceLabel = "有道多语互译 (${effSrc.label} → ${targetLang.label})",
                sourceLanguage = effSrc.code,
                targetLanguage = targetLang.code
            )
        }.getOrNull()
    }

    private fun queryYoudaoMobilePair(text: String, pairType: String): String? {
        val formBody = "inputtext=${URLEncoder.encode(text, "UTF-8")}&type=${URLEncoder.encode(pairType, "UTF-8")}"
        val conn = (URL("https://m.youdao.com/translate").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5000
            readTimeout = 7000
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            conn.outputStream.use { out ->
                out.write(formBody.toByteArray(Charsets.UTF_8))
            }
            if (conn.responseCode !in 200..299) return null
            val html = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val m = YOUDAO_MOBILE_RESULT_REGEX.find(html) ?: return null
            cleanHtml(m.groupValues[1]).takeIf { it.isNotBlank() }
        } finally {
            conn.disconnect()
        }
    }

    suspend fun translateMyMemory(
        text: String,
        sourceLang: AppLanguage = AppLanguage.EN,
        targetLang: AppLanguage = AppLanguage.ZH
    ): TranslationResult? = withContext(Dispatchers.IO) {
        runCatching {
            val clean = text.trim().take(500)
            val effSrc = if (sourceLang == AppLanguage.AUTO) {
                LanguageSupport.detectLanguage(clean, AppLanguage.EN)
            } else {
                sourceLang
            }
            if (effSrc == targetLang) return@runCatching null
            val encoded = URLEncoder.encode(clean, "UTF-8")
            val pair = "${effSrc.googleCode}|${targetLang.googleCode}"
            val body = httpGet("https://api.mymemory.translated.net/get?q=$encoded&langpair=${URLEncoder.encode(pair, "UTF-8")}")
            val root = JsonParser.parseString(body).asJsonObject
            val translated = root.obj("responseData")?.str("translatedText").orEmpty()
            if (translated.isBlank() || (translated.equals(clean, ignoreCase = true) && clean.length > 4)) {
                return@runCatching null
            }
            if (translated.contains("MYMEMORY WARNING", ignoreCase = true)) {
                return@runCatching null
            }
            TranslationResult(
                query = clean,
                displayWord = clean,
                chineseMeaning = translated,
                isPhrase = clean.contains(' '),
                isRichLoaded = true,
                sourceLabel = "MyMemory 多语互译 (${effSrc.label} → ${targetLang.label})",
                sourceLanguage = effSrc.code,
                targetLanguage = targetLang.code
            )
        }.getOrNull()
    }

    suspend fun translateGoogle(
        text: String,
        sourceLang: AppLanguage = AppLanguage.AUTO,
        targetLang: AppLanguage = AppLanguage.ZH
    ): TranslationResult? = withContext(Dispatchers.IO) {
        runCatching {
            val clean = text.trim().take(1500)
            val encoded = URLEncoder.encode(clean, "UTF-8")
            val sl = sourceLang.googleCode
            val tl = targetLang.googleCode
            val body = httpGet(
                "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sl&tl=$tl&dt=t&dt=bd&dt=rm&q=$encoded"
            )
            val root = JsonParser.parseString(body).asJsonArray
            val segments = root.get(0)?.takeIf { it.isJsonArray }?.asJsonArray ?: return@runCatching null
            val sb = StringBuilder()
            var translit = ""
            for (seg in segments) {
                if (!seg.isJsonArray) continue
                val arr = seg.asJsonArray
                if (arr.size() > 0 && !arr.get(0).isJsonNull) {
                    sb.append(arr.get(0).asString)
                }
                if (arr.size() > 3 && !arr.get(3).isJsonNull) {
                    translit = arr.get(3).asString.trim()
                }
            }

            // Parse POS dictionary if present (root[1])
            val senseGroups = mutableListOf<SenseGroup>()
            val meanings = mutableListOf<String>()
            if (root.size() > 1 && root.get(1).isJsonArray) {
                for (posEntry in root.get(1).asJsonArray) {
                    if (!posEntry.isJsonArray) continue
                    val pArr = posEntry.asJsonArray
                    val pos = if (pArr.size() > 0 && !pArr.get(0).isJsonNull) pArr.get(0).asString else ""
                    val wordsArr = if (pArr.size() > 1 && pArr.get(1).isJsonArray) pArr.get(1).asJsonArray else null
                    val glosses = wordsArr?.take(6)?.mapNotNull { it.asStrOrEmpty().takeIf { s -> s.isNotEmpty() } }.orEmpty()
                    if (glosses.isNotEmpty()) {
                        val line = if (pos.isNotBlank()) "$pos: ${glosses.joinToString("；")}" else glosses.joinToString("；")
                        meanings.add(line)
                        senseGroups.add(SenseGroup(pos.ifBlank { "释义" }, glosses.map { DetailedSense(it, pos) }))
                    }
                }
            }

            val primary = sb.toString().trim()
            val fullMeaning = if (meanings.isNotEmpty()) {
                (listOf(primary).filter { it.isNotBlank() } + meanings).distinct().joinToString("\n")
            } else {
                primary
            }
            if (fullMeaning.isBlank()) return@runCatching null

            val detectedSrc = if (root.size() > 2 && root.get(2).isJsonPrimitive) {
                AppLanguage.fromCode(root.get(2).asString).code
            } else {
                LanguageSupport.detectLanguage(clean).code
            }

            TranslationResult(
                query = clean,
                displayWord = clean,
                phoneticUs = translit,
                chineseMeaning = fullMeaning,
                senseGroups = senseGroups,
                isPhrase = clean.contains(' '),
                isRichLoaded = true,
                sourceLabel = "Google 多语词典",
                sourceLanguage = detectedSrc,
                targetLanguage = targetLang.code
            )
        }.getOrNull()
    }

    suspend fun translateWithAi(
        text: String,
        contextSentence: String,
        settings: AppSettings,
        sourceLang: AppLanguage = AppLanguage.AUTO,
        targetLang: AppLanguage = AppLanguage.ZH
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = settings.aiApiKey.trim()
            val baseUrl = settings.aiBaseUrl.trim().trimEnd('/')
            val model = settings.aiModel.trim().ifBlank { "deepseek-chat" }
            require(apiKey.isNotBlank()) { "请先在「设置」中填写 AI API Key" }
            require(baseUrl.isNotBlank()) { "请先在「设置」中填写 AI Base URL" }

            val endpoint = if (baseUrl.endsWith("/chat/completions")) baseUrl else "$baseUrl/chat/completions"
            val effSrc = if (sourceLang == AppLanguage.AUTO) {
                LanguageSupport.detectLanguage(text.ifBlank { contextSentence }, AppLanguage.EN)
            } else {
                sourceLang
            }

            val langSpecificTip = when (effSrc) {
                AppLanguage.JA -> "请标注汉字假名读音（振假名），指出动词/形容词活用原形与助词语法作用。"
                AppLanguage.KO -> "请指出韩语词干原形（~다）、汉字词来源（如有）以及附着助词/敬语词尾含义。"
                AppLanguage.DE -> "请标注名词阳性/阴性/中性冠词（der/die/das）、格变化/动词变位原形或复合词拆解。"
                AppLanguage.FR, AppLanguage.ES, AppLanguage.PT, AppLanguage.IT ->
                    "请标注动词原形与当前人称/时态变位（或名词阴阳性 m./f.）及省音搭配。"
                AppLanguage.RU -> "请标注俄语重音/原形及当前变格或动词体/变位说明。"
                else -> "请结合语境说明准确义项、词形变化与核心搭配。"
            }

            val isLongSentence = text.trim().length > 26 || text.trim().split(Regex("\\s+")).size >= 4
            val systemPrompt = if (isLongSentence) {
                "你是一位精通${effSrc.label}与${targetLang.label}的阅读导师。请用【${targetLang.label}】先给出准确自然的译文，再简明拆解1-2处核心词汇变位或语法结构（160字以内）。"
            } else {
                "你是一位精通${effSrc.label}与${targetLang.label}的词典助教。请用【${targetLang.label}】解释目标词在原句语境中的精准含义，并$langSpecificTip（160字以内）。"
            }

            val userPrompt = buildString {
                append("源语言：").append(effSrc.label).append(" → 目标语言：").append(targetLang.label)
                append("\n目标文本：").append(text.trim())
                if (contextSentence.isNotBlank() && contextSentence.trim() != text.trim()) {
                    append("\n所在原句：").append(contextSentence.trim())
                }
            }

            val payload = JsonObject().apply {
                addProperty("model", model)
                addProperty("temperature", 0.25)
                addProperty("max_tokens", 380)
                add("messages", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("role", "system")
                        addProperty("content", systemPrompt)
                    })
                    add(JsonObject().apply {
                        addProperty("role", "user")
                        addProperty("content", userPrompt)
                    })
                })
            }

            val respText = httpPostJson(endpoint, payload.toString(), apiKey)
            val respJson = JsonParser.parseString(respText).asJsonObject
            val content = respJson.arr("choices")
                ?.firstOrNull()?.asObjOrNull()
                ?.obj("message")
                ?.str("content")
                .orEmpty()

            if (content.isBlank()) throw IllegalStateException("AI 未返回有效译文")
            content
        }
    }

    private fun cleanHtml(raw: String): String {
        return raw
            .replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun JsonElement?.asObjOrNull(): JsonObject? =
        if (this != null && this.isJsonObject) this.asJsonObject else null

    private fun JsonElement?.asStrOrEmpty(): String =
        if (this != null && this.isJsonPrimitive) this.asString.trim() else ""

    private fun JsonObject.obj(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.arr(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonObject.str(key: String): String =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json, text/plain, */*")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code: ${text.take(120)}")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(urlStr: String, jsonBody: String, bearerToken: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Authorization", "Bearer $bearerToken")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(jsonBody)
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("AI 请求失败 (HTTP $code): ${text.take(160)}")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }
}
