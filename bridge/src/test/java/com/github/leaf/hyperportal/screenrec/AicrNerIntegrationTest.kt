// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import com.github.leaf.hyperportal.ocr.AicrNerEntity
import com.github.leaf.hyperportal.smart.SmartActionMatcher
import com.github.leaf.hyperportal.smart.SmartRuleStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AicrNerIntegrationTest {

    private class FakeProbe(
        private val installed: Set<String> = setOf("com.autonavi.minimap", "com.baidu.netdisk"),
    ) : SmartActionMatcher.PackageProbe {
        override fun isPackageInstalled(packageName: String?): Boolean = packageName in installed
        override fun resolveViewPackages(uri: String?): List<String> = emptyList()
        override fun resolveOpenActivity(uri: String?, packageName: String?): String? = null
        override fun resolveDefaultBrowser(): String = "com.android.browser"
        override fun resolveDefaultDialer(): String = "com.android.contacts"
        override fun resolveDefaultMail(): String = "com.android.email"
        override fun getAppLabel(packageName: String?): String = when (packageName) {
            "com.baidu.netdisk" -> "百度网盘"
            "com.autonavi.minimap" -> "高德地图"
            else -> packageName.orEmpty()
        }
    }

    private fun sampleRules(): SmartRuleStore.Rules {
        val baidu = SmartRuleStore.Rule(
            "百度网盘",
            "url",
            listOf("pan\\.baidu\\.com"),
            "com.baidu.netdisk",
            null,
            null,
            null,
            null,
            null,
            null,
            listOf(SmartRuleStore.CustomVar("dplink", "match", "link", "\\/1(.*)", "", "", 1)),
            listOf(
                SmartRuleStore.RuleBranch(
                    "bdnetdisk://n/action.SHARE_LINK?surl=【dplink】",
                    null,
                ),
            ),
        )
        return SmartRuleStore.Rules(SmartRuleStore.defaultConfig(), listOf(baidu), emptyList())
    }

    @Test
    fun matchNerEntity_locationFiltersProvincesAndMatchesPois() {
        val probe = FakeProbe()
        val rules = sampleRules()

        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_LOC, "北京", rules, probe))
        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_LOC, "广东", rules, probe))
        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_LOC, "上海", rules, probe))
        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_LOC, "12345", rules, probe))
        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_LOC, "太古里", rules, probe)) // 3 chars, no cue

        val station = SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_LOC, "北京南站", rules, probe)
        assertNotNull(station)
        assertEquals(SmartActionMatcher.TYPE_URL, station!!.type)
        assertEquals("address", station.scenario)
        assertEquals("com.autonavi.minimap", station.packageName)
        assertEquals("导航 · 北京南站", station.label)
        assertTrue(station.targetUri.startsWith("amapuri://search/general"))

        val threeCharCue = SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_LOC, "虹桥站", rules, probe)
        assertNotNull(threeCharCue)
        assertEquals("address", threeCharCue!!.scenario)
    }

    @Test
    fun matchNerEntity_phoneAndMailAndIgnoredTypes() {
        val probe = FakeProbe()
        val rules = sampleRules()

        val hotline = SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_TEL, "10086", rules, probe)
        assertNotNull(hotline)
        assertEquals(SmartActionMatcher.TYPE_DIAL, hotline!!.type)
        assertEquals("tel:10086", hotline.targetUri)
        assertEquals("phone", hotline.scenario)

        val mobile = SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_TEL, "138-0013-8000", rules, probe)
        assertNotNull(mobile)
        assertEquals("tel:13800138000", mobile!!.targetUri)

        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_TEL, "1234", rules, probe))

        val mail = SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_MAIL, "test@example.com", rules, probe)
        assertNotNull(mail)
        assertEquals(SmartActionMatcher.TYPE_MAIL, mail!!.type)
        assertEquals("mailto:test@example.com", mail.targetUri)
        assertEquals("email", mail.scenario)

        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_ID, "110101199001011234", rules, probe))
        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_BCN, "6222021001112223334", rules, probe))
    }

    @Test
    fun matchNerEntity_urlDelegatesToShortXRules() {
        val probe = FakeProbe()
        val rules = sampleRules()

        val baidu = SmartActionMatcher.matchNerEntity(
            AicrNerEntity.TYPE_URL,
            "https://pan.baidu.com/s/1abcXYZ",
            rules,
            probe,
        )
        assertNotNull(baidu)
        assertEquals("cloud_rule", baidu!!.scenario)
        assertEquals("com.baidu.netdisk", baidu.packageName)

        val plain = SmartActionMatcher.matchNerEntity(
            AicrNerEntity.TYPE_URL,
            "example.org/docs",
            rules,
            probe,
        )
        assertNotNull(plain)
        assertEquals("url", plain!!.scenario)
        assertEquals("http://example.org/docs", plain.targetUri)

        val fallback = SmartActionMatcher.matchNerEntity(
            AicrNerEntity.TYPE_URL,
            "docs.example.invalid/path",
            rules,
            probe,
        )
        assertNotNull(fallback)
        assertEquals("url", fallback!!.scenario)
        assertEquals("https://docs.example.invalid/path", fallback.targetUri)
    }

    @Test
    fun matchNerEntity_scheduleAcceptsFutureNaturalLanguageAndRejectsPast() {
        val probe = FakeProbe()
        val rules = sampleRules()

        val tonight = SmartActionMatcher.matchNerEntity(
            AicrNerEntity.TYPE_SCHEDULER,
            "今晚8点半聚餐",
            rules,
            probe,
        )
        assertNotNull(tonight)
        assertEquals(SmartActionMatcher.TYPE_SCHEDULE, tonight!!.type)
        assertEquals("schedule", tonight.scenario)
        assertTrue(tonight.targetUri.startsWith("schedule://"))

        val tomorrowMorning = SmartActionMatcher.matchNerEntity(
            AicrNerEntity.TYPE_SCHEDULER,
            "明早开会",
            rules,
            probe,
        )
        assertNotNull(tomorrowMorning)
        assertEquals(SmartActionMatcher.TYPE_SCHEDULE, tomorrowMorning!!.type)

        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_SCHEDULER, "昨天 22:49", rules, probe))
        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_SCHEDULER, "2天前", rules, probe))
        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_SCHEDULER, "03-20", rules, probe))
    }

    @Test
    fun matchNerEntity_expressTrainAndFlight() {
        val probe = FakeProbe()
        val rules = sampleRules()

        val express = SmartActionMatcher.matchNerEntity(
            AicrNerEntity.TYPE_ENO,
            "SF1234567890123",
            rules,
            probe,
        )
        assertNotNull(express)
        assertEquals("express", express!!.scenario)
        assertTrue(express.label.startsWith("查快递"))

        val train = SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_TRAIN, "g1234", rules, probe)
        assertNotNull(train)
        assertEquals("train", train!!.scenario)
        assertEquals("查车次 · G1234", train.label)

        val flight = SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_FLN, "CA1234", rules, probe)
        assertNotNull(flight)
        assertEquals("flight", flight!!.scenario)
        assertEquals("查航班 · CA1234", flight.label)

        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_ENO, "SHORT12", rules, probe))
        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_TRAIN, "X999", rules, probe))
        assertNull(SmartActionMatcher.matchNerEntity(AicrNerEntity.TYPE_FLN, "123456", rules, probe))
    }

    private fun makeLine(index: Int, text: String, top: Float, left: Float = 0f, width: Float = 400f): RecLine {
        val step = width / text.length.coerceAtLeast(1)
        val chars = text.mapIndexed { ci, ch ->
            RecChar(index, ci, ch.toString(), FRect(left + ci * step, top, left + (ci + 1) * step, top + 40f))
        }
        return RecLine(index, index, text, FRect(left, top, left + width, top + 40f), chars, isParagraphEnd = true)
    }

    @Test
    fun withNerEntities_mapsOffsetsSlicesSubLineAndFiltersCommentMeta() {
        val probe = FakeProbe()
        val rules = sampleRules()
        val line0 = makeLine(0, "2天前 北京南站 回复", top = 0f, width = 440f)
        val line1 = makeLine(1, "去北京南站接我", top = 60f, width = 280f) // 7 chars, 40px each
        val line2 = makeLine(2, "快递号SF1234567890", top = 120f, width = 300f)
        val line3 = makeLine(3, "明天下午在杭州东站", top = 180f, width = 360f)
        val line4 = makeLine(4, "二楼集合", top = 240f, width = 160f)

        val input = ScreenRecDocument.buildNerInputText(listOf(line0, line1, line2, line3, line4))
        val l0LocStart = input.indexOf("北京南站")
        val l1LocStart = input.indexOf("北京南站", startIndex = line0.text.length)
        val expressStart = input.indexOf("SF1234567890")
        val wrappedStart = input.indexOf("杭州东站")
        val wrappedEnd = input.indexOf("二楼集合") + 4

        val nerEntities = listOf(
            AicrNerEntity("北京南站", AicrNerEntity.TYPE_LOC, l0LocStart, l0LocStart + 4),
            AicrNerEntity("北京南站", AicrNerEntity.TYPE_LOC, l1LocStart, l1LocStart + 4),
            AicrNerEntity("SF1234567890", AicrNerEntity.TYPE_ENO, expressStart, expressStart + 12),
            AicrNerEntity("杭州东站\n二楼集合", AicrNerEntity.TYPE_LOC, wrappedStart, wrappedEnd),
        )

        val ruleEntity = RecEntity(
            text = "去北京南站",
            bounds = FRect(0f, 60f, 160f, 100f),
            lineIndex = 1,
            start = 0,
            end = 5,
            matchResult = SmartActionMatcher.MatchResult(
                SmartActionMatcher.TYPE_URL,
                "custom",
                "打开应用",
                "com.example.app",
                null,
                "https://example.com",
                null,
                "cloud_rule",
            ),
        )

        val baseDoc = ScreenRecDocument(listOf(line0, line1, line2, line3, line4), listOf(ruleEntity))
        val enriched = baseDoc.withNerEntities(nerEntities) { ner ->
            SmartActionMatcher.matchNerEntity(ner.type, ner.text, rules, probe)
        }

        // Line 0 comment meta filtered out; line 1 ShortX cloud_rule kept over overlapping NER LOC;
        // line 2 express added with sub-line sliced bounds; line 3 wrapped entity anchored on line 3.
        assertEquals(3, enriched.entities.size)
        assertTrue(enriched.entities.any { it.matchResult?.scenario == "cloud_rule" && it.lineIndex == 1 })
        val expressEntity = enriched.entities.first { it.matchResult?.scenario == "express" }
        assertEquals(2, expressEntity.lineIndex)
        assertTrue(expressEntity.bounds.left > line2.bounds.left + 10f)
        assertEquals("SF1234567890", expressEntity.text)

        val wrappedEntity = enriched.entities.first { it.lineIndex == 3 }
        assertEquals("address", wrappedEntity.matchResult?.scenario)
        assertEquals("杭州东站 二楼集合", wrappedEntity.text)
        assertEquals(line3.bounds.top, wrappedEntity.bounds.top, 0.01f)
    }

    @Test
    fun withNerEntities_filtersYesterdayAndSlashCommentMeta() {
        val probe = FakeProbe()
        val rules = sampleRules()
        val line0 = makeLine(0, "昨天 22:49 福建 回复", top = 0f, width = 320f)
        val line1 = makeLine(1, "03-20 广东 回复", top = 60f, width = 260f)
        val line2 = makeLine(2, "CA1234明天起飞", top = 120f, width = 300f)
        val input = ScreenRecDocument.buildNerInputText(listOf(line0, line1, line2))

        val nerEntities = listOf(
            AicrNerEntity("昨天 22:49", AicrNerEntity.TYPE_SCHEDULER, 0, 8),
            AicrNerEntity("03-20", AicrNerEntity.TYPE_SCHEDULER, input.indexOf("03-20"), input.indexOf("03-20") + 5),
            AicrNerEntity("CA1234", AicrNerEntity.TYPE_FLN, input.indexOf("CA1234"), input.indexOf("CA1234") + 6),
        )
        val enriched = ScreenRecDocument(listOf(line0, line1, line2), emptyList()).withNerEntities(nerEntities) { ner ->
            SmartActionMatcher.matchNerEntity(ner.type, ner.text, rules, probe)
        }
        assertEquals(1, enriched.entities.size)
        assertEquals("flight", enriched.entities[0].matchResult?.scenario)
    }

    @Test
    fun examPaperLines_doNotTriggerAddressFallback_andDetectQuestionScene() {
        val probe = FakeProbe()
        val rules = sampleRules()
        val examLines = listOf(
            "西北大学《数字电路》2022-2023学年",
            "第一学期期末试卷",
            "题号",
            "一、单项选择题（每题2分，共20分）",
            "1. 在数字电路中，最基本的逻辑运算是什么？",
            "A. 与（AND）",
            "B. 或（OR）",
            "C. 非（NOT）",
            "D. 异或（XOR）",
            "4. 在数字电路中，以下哪个器件不是存储器件？",
            "6. 以下哪个不是数字电路中的计数器类型？（",
            "输入信号",
        )
        for (line in examLines) {
            assertNull("unexpected match for: $line", SmartActionMatcher.match(line, rules, probe))
        }

        val question = SmartActionMatcher.detectScreenQuestionScene(examLines)
        assertNotNull(question)
        assertEquals(SmartActionMatcher.TYPE_ASK_AI, question!!.type)
        assertEquals("解答题目", question.label)
        assertEquals("question", question.scenario)
        assertNull(question.copyText)
        assertTrue(question.targetUri.startsWith("askai://question?prompt="))

        // Normal social feed / chat lines must not trigger question mode.
        assertNull(
            SmartActionMatcher.detectScreenQuestionScene(
                listOf("今天天气真好", "重庆我太想去了", "2天前 广东 回复", "展开20条回复"),
            ),
        )
    }

    @Test
    fun matchSelectedQuestion_detectsSingleQuizAndRejectsPlainText() {
        val selected = SmartActionMatcher.matchSelectedQuestion(
            "4. 在数字电路中，以下哪个器件不是存储器件？\nA. RAM\nB. ROM\nC. 计数器\nD. 寄存器",
        )
        assertNotNull(selected)
        assertEquals(SmartActionMatcher.TYPE_ASK_AI, selected!!.type)
        assertEquals("解答题目", selected.label)
        assertNull(selected.copyText)

        assertNull(SmartActionMatcher.matchSelectedQuestion("你好世界"))
        assertNull(SmartActionMatcher.matchSelectedQuestion("今天下午两点一起去喝咖啡吧"))
    }

    @Test
    fun withNerEntities_successfulEmptyNerDropsWeakRegexAddressOnly() {
        val probe = FakeProbe()
        val rules = sampleRules()
        val line0 = makeLine(0, "北京市海淀区中关村大街1号", top = 0f)
        val line1 = makeLine(1, "13800138000", top = 60f)
        val line2 = makeLine(2, "明天下午3点开会", top = 120f)
        val line3 = makeLine(3, "https://pan.baidu.com/s/1abc", top = 180f)

        val entities = listOf(
            RecEntity(
                "北京市海淀区中关村大街1号",
                line0.bounds,
                0,
                0,
                13,
                SmartActionMatcher.MatchResult(SmartActionMatcher.TYPE_URL, "address", "搜索地址", "com.autonavi.minimap", null, "amapuri://search", null, "address"),
            ),
            RecEntity(
                "13800138000",
                line1.bounds,
                1,
                0,
                11,
                SmartActionMatcher.MatchResult(SmartActionMatcher.TYPE_DIAL, "phone", "拨打电话", "com.android.contacts", null, "tel:13800138000", null, "phone"),
            ),
            RecEntity(
                "明天下午3点开会",
                line2.bounds,
                2,
                0,
                8,
                SmartActionMatcher.MatchResult(SmartActionMatcher.TYPE_SCHEDULE, "schedule", "智能日程", null, null, "schedule://1", null, "schedule"),
            ),
            RecEntity(
                "https://pan.baidu.com/s/1abc",
                line3.bounds,
                3,
                0,
                28,
                SmartActionMatcher.MatchResult(SmartActionMatcher.TYPE_URL, "百度网盘", "打开百度网盘", "com.baidu.netdisk", null, "bdnetdisk://s", null, "cloud_rule"),
            ),
        )
        val enriched = ScreenRecDocument(listOf(line0, line1, line2, line3), entities)
            .withNerEntities(emptyList(), nerSucceeded = true) { ner ->
                SmartActionMatcher.matchNerEntity(ner.type, ner.text, rules, probe)
            }
        assertEquals(3, enriched.entities.size)
        assertTrue(enriched.entities.none { it.matchResult?.ruleName == "address" })
        assertTrue(enriched.entities.any { it.matchResult?.scenario == "phone" })
        assertTrue(enriched.entities.any { it.matchResult?.scenario == "schedule" })
        assertTrue(enriched.entities.any { it.matchResult?.scenario == "cloud_rule" })
    }
}
