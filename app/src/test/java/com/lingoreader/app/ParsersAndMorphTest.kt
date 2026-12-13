package com.lingoreader.app

import com.lingoreader.app.data.model.AppLanguage
import com.lingoreader.app.parser.EpubParser
import com.lingoreader.app.parser.MarkdownParser
import com.lingoreader.app.parser.TxtParser
import com.lingoreader.app.translation.LanguageSupport
import com.lingoreader.app.translation.OfflineDictionary
import com.lingoreader.app.translation.OnlineTranslator
import com.lingoreader.app.tts.DecodedMonoAudio
import com.lingoreader.app.tts.NovelAudiobookPlayer
import com.lingoreader.app.tts.VoiceAudioUtils
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsersAndMorphTest {

    @Test
    fun txtParserSplitsChaptersCleanly() {
        val sample = """
            Chapter 1: Dawn
            First paragraph line one.
            Still first paragraph.

            Second paragraph here.

            Chapter 2: Dusk
            Another chapter begins.
        """.trimIndent()

        val parsed = TxtParser.parseText(sample, "Test Story")
        assertEquals(2, parsed.chapters.size)
        assertEquals("Chapter 1: Dawn", parsed.chapters[0].title)
        assertEquals("Chapter 2: Dusk", parsed.chapters[1].title)
        assertTrue(parsed.chapters[0].htmlContent.contains("First paragraph line one. Still first paragraph."))
    }

    @Test
    fun markdownParserRendersRichFormattingAndEscapesHtml() {
        val md = """
            # Sample Title

            > A **bold** quote with *italics* and `inline_code`.

            - First item
            - Second <script>alert(1)</script> item

            | Word | Meaning |
            | --- | --- |
            | subtle | 微妙的 |
        """.trimIndent()

        val parsed = MarkdownParser.parseMarkdown(md, "Fallback")
        assertEquals("Sample Title", parsed.title)
        val html = parsed.chapters.first().htmlContent
        assertTrue(html.contains("<h1>Sample Title</h1>"))
        assertTrue(html.contains("<strong>bold</strong>"))
        assertTrue(html.contains("<em>italics</em>"))
        assertTrue(html.contains("<code>inline_code</code>"))
        assertTrue(html.contains("<table>"))
        assertFalse(html.contains("<script>alert(1)</script>"))
        assertTrue(html.contains("&lt;script&gt;"))
    }

    @Test
    fun epubBodyExtractorStripsScripts() {
        val raw = "<html><head><title>Ch1</title></head><body><h1>Hello</h1><script>evil()</script><p>World</p></body></html>"
        val body = EpubParser.extractBodyHtml(raw)
        assertTrue(body.contains("<h1>Hello</h1>"))
        assertTrue(body.contains("<p>World</p>"))
        assertFalse(body.contains("evil()"))
    }

    @Test
    fun offlineDictionaryCleaningAndMorphology() {
        assertEquals("serendipity", OfflineDictionary.cleanQuery("“serendipity,”"))
        assertEquals("author", OfflineDictionary.cleanQuery("author’s"))
        val ingCandidates = OfflineDictionary.generateMorphCandidates("running").map { it.first }
        assertTrue("run" in ingCandidates)
        val iesCandidates = OfflineDictionary.generateMorphCandidates("studies").map { it.first }
        assertTrue("study" in iesCandidates)
    }

    @Test
    fun youdaoRichJsonParserExtractsAllSensesAndMetadata() {
        val sampleJson = """
            {
              "ec": {
                "word": [{
                  "return-phrase": "charge",
                  "ukphone": "tʃɑːdʒ",
                  "usphone": "tʃɑːrdʒ",
                  "trs": [
                    {"tr": [{"l": {"i": ["v. 充电；控告，指控；收费"]}}]},
                    {"tr": [{"l": {"i": ["n. 费用；电量；掌管"]}}]}
                  ],
                  "wfs": [
                    {"wf": {"name": "过去式", "value": "charged"}},
                    {"wf": {"name": "复数", "value": "charges"}}
                  ]
                }]
              },
              "expand_ec": {
                "word": [{
                  "pos": "v.",
                  "transList": [{
                    "trans": "充电",
                    "content": {
                      "detailPos": "vt.&vi.",
                      "sents": [{"sentOrig": "Forgot to <b>charge</b> the battery.", "sentTrans": "忘了给电池充电。", "source": "柯林斯"}]
                    }
                  }]
                }]
              },
              "collins": {
                "collins_entries": [{
                  "entries": {
                    "entry": [{
                      "tran_entry": [{
                        "pos_entry": {"pos": "V-T", "pos_tips": "及物动词"},
                        "tran": "If you <b>charge</b> someone an amount of money. 收费",
                        "exam_sents": {"sent": [{"eng_sent": "They charge $10.", "chn_sent": "他们收费10美元。"}]}
                      }]
                    }]
                  }
                }]
              },
              "phrs": {
                "phrs": [{"phr": {"headword": {"l": {"i": "in charge of"}}, "trs": [{"tr": {"l": {"i": "负责；主管"}}}]}}]
              },
              "syno": {
                "synos": [{"syno": {"pos": "n.", "tran": "费用", "ws": [{"w": "fee"}, {"w": "cost"}]}}]
              },
              "rel_word": {
                "rels": [{"rel": {"pos": "n.", "words": [{"word": "charger", "tran": "充电器"}]}}]
              },
              "blng_sents_part": {
                "sentence-pair": [{"sentence": "Free of charge.", "sentence-translation": "免费。"}]
              }
            }
        """.trimIndent()

        val parsed = OnlineTranslator.parseYoudaoJson("charge", sampleJson)
        assertNotNull(parsed)
        assertEquals("tʃɑːdʒ", parsed!!.phoneticUk)
        assertEquals("tʃɑːrdʒ", parsed.phoneticUs)
        assertTrue(parsed.chineseMeaning.contains("充电"))
        assertTrue(parsed.chineseMeaning.contains("费用"))
        assertEquals(2, parsed.wordForms.size)
        assertEquals(1, parsed.senseGroups.size)
        assertEquals("Forgot to charge the battery.", parsed.senseGroups[0].senses[0].examples[0].english)
        assertEquals(1, parsed.collinsSenses.size)
        assertEquals("If you charge someone an amount of money. 收费", parsed.collinsSenses[0].explanation)
        assertEquals("in charge of", parsed.phrases[0].phrase)
        assertEquals(listOf("fee", "cost"), parsed.synonyms[0].words)
        assertEquals("charger", parsed.relatedWords[0].words[0].word)
        assertEquals(1, parsed.examples.size)
        assertTrue(parsed.isRichLoaded)
    }

    @Test
    fun multilingualAutoDetectionCoversAll10Languages() {
        assertEquals(
            AppLanguage.EN,
            LanguageSupport.detectLanguage("The quick brown fox jumps over the lazy dog and they have their books.")
        )
        assertEquals(
            AppLanguage.ZH,
            LanguageSupport.detectLanguage("今天我们在图书馆里安静地阅读一本非常有趣的小说。")
        )
        assertEquals(
            AppLanguage.JA,
            LanguageSupport.detectLanguage("私は毎日図書館で日本の小説を読みます。")
        )
        assertEquals(
            AppLanguage.KO,
            LanguageSupport.detectLanguage("오늘 도서관에서 재미있는 한국어 소설을 읽었습니다.")
        )
        assertEquals(
            AppLanguage.DE,
            LanguageSupport.detectLanguage("Ich habe das Buch in der großen Bibliothek für meine Freunde gefunden und nicht vergessen.")
        )
        assertEquals(
            AppLanguage.ES,
            LanguageSupport.detectLanguage("¿Dónde están los libros que compramos para una biblioteca más grande?")
        )
        assertEquals(
            AppLanguage.FR,
            LanguageSupport.detectLanguage("C'est dans la bibliothèque que nous avons trouvé les livres pour l'amour de la lecture.")
        )
        assertEquals(
            AppLanguage.PT,
            LanguageSupport.detectLanguage("Não temos informações suficientes sobre os livros que estão na biblioteca também.")
        )
        assertEquals(
            AppLanguage.IT,
            LanguageSupport.detectLanguage("Questo libro non è nella biblioteca della città, ma anche gli studenti sono qui.")
        )
        assertEquals(
            AppLanguage.RU,
            LanguageSupport.detectLanguage("Сегодня мы читали очень интересную книгу в большой городской библиотеке.")
        )
    }

    @Test
    fun multilingualMorphologyRestoresBaseFormsAcrossLanguages() {
        // Japanese: Ichidan, Godan, I-adjective, Irregular te-form
        val jaEat = LanguageSupport.generateMorphCandidates("食べました", AppLanguage.JA).map { it.first }
        assertTrue("食べる" in jaEat)
        val jaRead = LanguageSupport.generateMorphCandidates("読みます", AppLanguage.JA).map { it.first }
        assertTrue("読む" in jaRead)
        val jaNeg = LanguageSupport.generateMorphCandidates("読まない", AppLanguage.JA).map { it.first }
        assertTrue("読む" in jaNeg)
        val jaAdj = LanguageSupport.generateMorphCandidates("美しかった", AppLanguage.JA).map { it.first }
        assertTrue("美しい" in jaAdj)
        val jaGo = LanguageSupport.generateMorphCandidates("行って", AppLanguage.JA).map { it.first }
        assertTrue("行く" in jaGo)

        // Korean: particle stripping & ~하다 verb restoration
        val koNoun = LanguageSupport.generateMorphCandidates("도서관에서", AppLanguage.KO).map { it.first }
        assertTrue("도서관" in koNoun)
        val koVerb = LanguageSupport.generateMorphCandidates("공부했어요", AppLanguage.KO).map { it.first }
        assertTrue("공부하다" in koVerb)

        // German: umlaut plural & ge...t past participle
        val deNoun = LanguageSupport.generateMorphCandidates("Bücher", AppLanguage.DE).map { it.first }
        assertTrue("buch" in deNoun)
        val dePart = LanguageSupport.generateMorphCandidates("gemacht", AppLanguage.DE).map { it.first }
        assertTrue("machen" in dePart)

        // French: elision l' & verb conjugation & -aux plural
        val frElision = LanguageSupport.generateMorphCandidates("l'amour", AppLanguage.FR).map { it.first }
        assertTrue("amour" in frElision)
        val frVerb = LanguageSupport.generateMorphCandidates("parlaient", AppLanguage.FR).map { it.first }
        assertTrue("parler" in frVerb)
        val frPlural = LanguageSupport.generateMorphCandidates("chevaux", AppLanguage.FR).map { it.first }
        assertTrue("cheval" in frPlural)

        // Spanish & Portuguese & Italian & Russian
        val esVerb = LanguageSupport.generateMorphCandidates("hablando", AppLanguage.ES).map { it.first }
        assertTrue("hablar" in esVerb)
        val ptPlural = LanguageSupport.generateMorphCandidates("informações", AppLanguage.PT).map { it.first }
        assertTrue("informação" in ptPlural)
        val itElision = LanguageSupport.generateMorphCandidates("dell'acqua", AppLanguage.IT).map { it.first }
        assertTrue("acqua" in itElision)
        val ruCase = LanguageSupport.generateMorphCandidates("книгами", AppLanguage.RU).map { it.first }
        assertTrue("книга" in ruCase)
    }

    @Test
    fun audiobookSentenceExtractorSplitsMultilingualHtmlCleanly() {
        val html = """
            <h1>第一章 初遇</h1>
            <p>春风拂过山岗。书页在阳光下轻轻翻动！“你好吗？”她微笑着问。</p>
            <p>Mr. Smith walked into the quiet library. He opened an old book.</p>
            <p>私は<ruby>図書館<rt>としょかん</rt></ruby>で本を読みます。とても面白いです。</p>
        """.trimIndent()

        val sentences = NovelAudiobookPlayer.extractChapterSentences(html)
        assertTrue(sentences.size >= 6)
        assertEquals("第一章 初遇", sentences[0])
        assertTrue(sentences.any { it.contains("春风拂过山岗") })
        assertTrue(sentences.any { it.contains("Mr. Smith walked into the quiet library.") })
        // Ensure <rt> furigana was stripped so TTS doesn't read Kanji twice!
        assertTrue(sentences.any { it.contains("私は図書館で本を読みます") && !it.contains("としょかん") })
    }

    @Test
    fun voiceEmbeddingExtractorEstimatesPitchAndSerializesBinRoundTrip() {
        val sr = 24000
        val f0 = 200.0 // 200 Hz synthetic voiced tone
        val samples = FloatArray(sr) { n ->
            (0.6 * sin(2.0 * PI * f0 * n / sr)).toFloat()
        }
        val analysis = VoiceAudioUtils.analyzeVoiceAndBuildEmbedding(DecodedMonoAudio(samples, sr))
        assertEquals(256, analysis.embedding256.size)
        assertTrue("Expected F0 near 200Hz, got ${analysis.pitchHz}", analysis.pitchHz in 185f..215f)

        val tempBin = File.createTempFile("test_speaker", ".bin")
        try {
            VoiceAudioUtils.writeFloatEmbeddingBin(tempBin, analysis.embedding256)
            val loaded = VoiceAudioUtils.readFloatEmbeddingBin(tempBin)
            assertNotNull(loaded)
            assertEquals(256, loaded!!.size)
            assertEquals(analysis.embedding256[0], loaded[0], 1e-4f)
            assertEquals(analysis.embedding256[254], loaded[254], 1e-4f)
        } finally {
            tempBin.delete()
        }
    }
}
