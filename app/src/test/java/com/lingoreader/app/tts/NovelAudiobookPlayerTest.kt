package com.lingoreader.app.tts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelAudiobookPlayerTest {

    @Test
    fun extractChapterSegmentsPreservesEllipsisAndNaturalSentenceLength() {
        val html = """
            <p>他站在窗前，看着远处闪烁的霓虹灯，心里忽然涌起一阵莫名的烦躁，仿佛有什么事情正在悄然发生……</p>
            <p>“好。”“走！”</p>
        """.trimIndent()

        val segments = NovelAudiobookPlayer.extractChapterSegments(html)
        // Normal ~50-char sentence stays whole (not chopped at 42 chars), and ellipsis is NOT split mid-sentence
        assertEquals(3, segments.size)
        assertTrue(segments[0].text.contains("……"))
        assertEquals(PauseTier.PARAGRAPH, segments[0].pauseTier)
        assertEquals("“好。”", segments[1].text)
        assertEquals("“走！”", segments[2].text)
        assertEquals(PauseTier.PARAGRAPH, segments[2].pauseTier)
    }

    @Test
    fun extractChapterSegmentsSplitsLongRunOnCleanlyWithoutTinyOrphans() {
        val html = """
            <p>第一分句这里写得比较长而且带有丰富的环境描写，第二分句继续交代人物此刻内心复杂的纠结与犹豫，第三分句描写窗外淅淅沥沥的小雨敲打着玻璃窗台发出清脆声响，最后这句也算正常长度，结尾。</p>
        """.trimIndent()

        val segments = NovelAudiobookPlayer.extractChapterSegments(html)
        assertTrue(segments.size >= 2)
        // No tiny < 8-char orphan tail stub
        assertTrue(segments.last().text.length >= 8)
        // Mid-sentence chunks get CONTINUATION pause tier, final chunk gets PARAGRAPH pause tier
        assertEquals(PauseTier.CONTINUATION, segments.first().pauseTier)
        assertEquals(PauseTier.PARAGRAPH, segments.last().pauseTier)
    }

    @Test
    fun normalizeTextForTtsHandlesNovelPunctuationUnitsAndAcronyms() {
        val raw = "，他说：“今天气温37.5℃，涨幅50%，大约需要10-20分钟……哈利·波特打开APP看一眼RMB汇率”"
        val normalized = NovelAudiobookPlayer.normalizeTextForTts(raw)

        assertFalse(normalized.startsWith("，"))
        assertFalse(normalized.contains("“"))
        assertFalse(normalized.contains("·"))
        assertFalse(normalized.contains("……"))
        assertTrue(normalized.contains("37.5摄氏度"))
        assertTrue(normalized.contains("百分之50"))
        assertTrue(normalized.contains("10到20分钟"))
        assertTrue(normalized.contains("哈利 波特"))
        assertTrue(normalized.contains("APP"))
        assertTrue(normalized.contains("R M B"))
    }

    @Test
    fun findSentenceIndexForPageAnchorMatchesMidParagraphAndDisambiguatesDuplicates() {
        val sentences = listOf(
            "第一章 启程。",
            "他深吸了一口气。",
            "前面有一家不起眼的小酒馆，门口挂着一盏昏黄的灯笼。",
            "他走进酒馆，点了一杯热茶，坐在靠窗的位置静静等待。",
            "窗外风雪交加，夜色渐深。",
            "他深吸了一口气。",
            "决战的时刻终于还是到来了。"
        )

        // Page starts inside sentence 3, straddling a comma
        val midSnippet = "坐在靠窗的位置静静等待。窗外风雪交加"
        val idx1 = NovelAudiobookPlayer.findSentenceIndexForPageAnchor(
            sentences = sentences,
            snippet = midSnippet,
            charOffset = 75,
            totalChars = 110,
            fallbackRatio = 0.65f
        )
        assertEquals(3, idx1)

        // Duplicate sentence "他深吸了一口气。" near end (offset 92/110) must pick index 5, not index 1
        val dupIdx = NovelAudiobookPlayer.findSentenceIndexForPageAnchor(
            sentences = sentences,
            snippet = "他深吸了一口气。",
            charOffset = 88,
            totalChars = 110,
            fallbackRatio = 0.80f
        )
        assertEquals(5, dupIdx)

        // Empty snippet on page 3 must fall back proportionally by charOffset, never reset to 0
        val ratioIdx = NovelAudiobookPlayer.findSentenceIndexForPageAnchor(
            sentences = sentences,
            snippet = "",
            charOffset = 95,
            totalChars = 110,
            fallbackRatio = 0.86f
        )
        assertTrue(ratioIdx >= 5)
    }

    @Test
    fun insertNaturalClauseBreaksKeepsEveryClauseWithin19CjkAndNeverSplitsWords() {
        val raw = "林凡低头看了一眼手中那枚微微发烫而且散发着淡淡金光的古老玉佩并轻轻握紧了拳头。"
        val broken = NovelAudiobookPlayer.insertNaturalClauseBreaks(raw)

        assertTrue("Expected natural clause commas inserted in: $broken", broken.contains("，"))
        assertTrue("Word '散发着' must remain intact: $broken", broken.contains("散发着"))
        assertTrue("Word '古老玉佩' must remain intact: $broken", broken.contains("古老玉佩"))
        assertTrue("Word '拳头' must remain intact: $broken", broken.contains("拳头"))

        val subClauses = broken.split("，").map { it.trimEnd('。', '！', '？') }.filter { it.isNotEmpty() }
        assertTrue(subClauses.size >= 2)
        for (sc in subClauses) {
            val cjkLen = sc.count { it.code in 0x4E00..0x9FFF }
            assertTrue("Sub-clause '$sc' exceeds 19 CJK chars ($cjkLen)", cjkLen <= 19)
        }
    }

    @Test
    fun hybridSpeedSplitsHighSpeedSafelyBetweenOnnxAndAudioTrack() {
        assertEquals(1.0f, SherpaOnnxEngine.computeSynthesisSpeed(1.0f), 0.001f)
        assertEquals(1.0f, NovelAudiobookPlayer.computeTrackSpeedForOnnx(1.0f), 0.001f)

        assertEquals(1.15f, SherpaOnnxEngine.computeSynthesisSpeed(2.0f), 0.001f)
        assertEquals(2.0f / 1.15f, NovelAudiobookPlayer.computeTrackSpeedForOnnx(2.0f), 0.001f)

        assertEquals(1.15f, SherpaOnnxEngine.computeSynthesisSpeed(2.5f), 0.001f)
        assertEquals(2.5f / 1.15f, NovelAudiobookPlayer.computeTrackSpeedForOnnx(2.5f), 0.001f)

        assertEquals(0.80f, SherpaOnnxEngine.computeSynthesisSpeed(0.5f), 0.001f)
        assertEquals(0.5f / 0.80f, NovelAudiobookPlayer.computeTrackSpeedForOnnx(0.5f), 0.001f)
    }

    @Test
    fun pcmDiskCacheRoundTripPreservesSampleRateAndSamples() {
        val original = SynthesizedPcm(
            samples = shortArrayOf(0, 1234, -32768, 32767, -1, 42),
            sampleRate = 24000
        )
        val encoded = NovelAudiobookPlayer.encodePcmCacheBytes(original)
        val decoded = NovelAudiobookPlayer.decodePcmCacheBytes(encoded)

        assertEquals(24000, decoded?.sampleRate)
        assertArrayEquals(original.samples, decoded?.samples)

        // Reject truncated, odd-byte, or out-of-range sampleRate blobs cleanly
        assertNull(NovelAudiobookPlayer.decodePcmCacheBytes(ByteArray(4)))
        assertNull(NovelAudiobookPlayer.decodePcmCacheBytes(ByteArray(7)))
        val badSr = encoded.copyOf().apply {
            this[0] = 0; this[1] = 0; this[2] = 0; this[3] = 0
        }
        assertNull(NovelAudiobookPlayer.decodePcmCacheBytes(badSr))
    }

    @Test
    fun effectiveTrackSpeedCompensatesLiveSpeedChangesWithoutResynthesis() {
        assertEquals(1.0f, NovelAudiobookPlayer.computeEffectiveTrackSpeed(1.0f, 1.0f), 0.001f)
        assertEquals(2.0f, NovelAudiobookPlayer.computeEffectiveTrackSpeed(2.0f, 1.0f), 0.001f)
        assertEquals(2.0f / 1.15f, NovelAudiobookPlayer.computeEffectiveTrackSpeed(2.0f, 1.15f), 0.001f)
        assertEquals(1.0f / 1.15f, NovelAudiobookPlayer.computeEffectiveTrackSpeed(1.0f, 1.15f), 0.001f)
        assertEquals(0.5f / 1.0f, NovelAudiobookPlayer.computeEffectiveTrackSpeed(0.5f, 1.0f), 0.001f)
    }

    @Test
    fun prebufferTriggersAtTwoChunksOrTwoPointTwoSeconds() {
        val sr = 24000
        // 1 short 1.2s chunk stays buffered so comma boundary has cushion
        assertFalse(NovelAudiobookPlayer.shouldFlushPrebuffer(1, sr * 12 / 10, sr))
        // 1 long >= 2.2s chunk (e.g., disk cache hit or long clause) flushes immediately
        assertTrue(NovelAudiobookPlayer.shouldFlushPrebuffer(1, sr * 22 / 10, sr))
        // 2 short chunks flush immediately even if total < 2.2s
        assertTrue(NovelAudiobookPlayer.shouldFlushPrebuffer(2, sr * 18 / 10, sr))
    }

    @Test
    fun workerThreadAllocationScalesForDualAndSingleWorkerDevices() {
        val highSpec = SherpaOnnxEngine.computeWorkerThreadPlan(availableCores = 8, totalRamBytes = 6_000_000_000L)
        assertTrue(highSpec.dualWorkerEnabled)
        assertEquals(4, highSpec.primaryThreads)
        assertEquals(3, highSpec.preloadThreads)

        val lowRam = SherpaOnnxEngine.computeWorkerThreadPlan(availableCores = 8, totalRamBytes = 2_000_000_000L)
        assertFalse(lowRam.dualWorkerEnabled)
        assertEquals(4, lowRam.primaryThreads)
        assertEquals(0, lowRam.preloadThreads)

        val lowCore = SherpaOnnxEngine.computeWorkerThreadPlan(availableCores = 4, totalRamBytes = 8_000_000_000L)
        assertFalse(lowCore.dualWorkerEnabled)
        assertEquals(4, lowCore.primaryThreads)
        assertEquals(0, lowCore.preloadThreads)
    }

    @Test
    fun buildPreloadIndexOrderCoversRemainingChapterCleanly() {
        assertEquals(listOf(3, 4, 5), NovelAudiobookPlayer.buildPreloadIndexOrder(3, 6))
        assertEquals(listOf(0, 1), NovelAudiobookPlayer.buildPreloadIndexOrder(-2, 2))
        assertTrue(NovelAudiobookPlayer.buildPreloadIndexOrder(6, 6).isEmpty())
        assertTrue(NovelAudiobookPlayer.buildPreloadIndexOrder(0, 0).isEmpty())
    }

    @Test
    fun builtinPiperVoiceRoutingAndLegacyMigration() {
        val xiaoya = VoiceStudioManager.BUILT_IN_VOICES.first { it.id == "builtin_xiaoya_female" }
        val chaowen = VoiceStudioManager.BUILT_IN_VOICES.first { it.id == "builtin_chaowen_male" }
        assertEquals("xiaoya", VoiceStudioManager.resolveBuiltinSubdirName(xiaoya))
        assertEquals("chaowen", VoiceStudioManager.resolveBuiltinSubdirName(chaowen))

        val customDeepVoice = VoiceProfile(id = "v1", name = "Clone", isBuiltIn = false, pitchHz = 128f)
        assertEquals("chaowen", VoiceStudioManager.resolveBuiltinSubdirName(customDeepVoice))

        val ids = setOf("builtin_xiaoya_female", "builtin_chaowen_male")
        assertEquals("builtin_chaowen_male", VoiceStudioManager.migrateLegacyVoiceId("builtin_calm_male", ids))
        assertEquals("builtin_chaowen_male", VoiceStudioManager.migrateLegacyVoiceId("builtin_yunjian", ids))
        assertEquals("builtin_xiaoya_female", VoiceStudioManager.migrateLegacyVoiceId("builtin_neural", ids))
        assertEquals("builtin_chaowen_male", VoiceStudioManager.migrateLegacyVoiceId("builtin_chaowen_male", ids))
    }

    @Test
    fun extractChapterSegmentsDecodesNumericEntitiesAndIdeographicSpaces() {
        val html = "<p>&#8220;\u3000他轻轻推开木门&#x201D;，走进屋里。</p>"
        val segments = NovelAudiobookPlayer.extractChapterSegments(html)
        assertEquals(1, segments.size)
        assertEquals("“ 他轻轻推开木门”，走进屋里。", segments[0].text)
    }
}
