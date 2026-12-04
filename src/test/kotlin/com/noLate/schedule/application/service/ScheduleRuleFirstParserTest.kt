package com.noLate.schedule.application.service

import com.noLate.global.error.BusinessException
import com.noLate.schedule.application.*
import com.noLate.schedule.domain.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class ScheduleRuleFirstParserTest {
    private val rules = ScheduleTextParserService()

    private class CountingAi : ScheduleAiParser {
        var calls = 0
        var correctionCalls = 0
        var result: ScheduleAiParseResult? = null
        override fun parse(text: String, referenceDate: String): ScheduleAiParseOutcome {
            calls++
            return ScheduleAiParseOutcome(true, result)
        }
        override fun correctTranscript(candidates: List<ScheduleRecognitionAlternative>, referenceDate: String): ScheduleTranscriptCorrectionOutcome {
            correctionCalls++
            return ScheduleTranscriptCorrectionOutcome(true)
        }
    }

    @TestFactory
    fun `rule-resolved input and genuinely missing information never call AI`(): List<DynamicTest> = listOf(
        "수요일 오후 3시 위클리 리포트 준비",
        "수요일 오후 3시 회사에서 위클리 리포트 준비",
        "수요일 위클리 리포트 준비",
        "수요일 회사에서 위클리 리포트 준비",
        "오후 3시 보고서 작성",
        "수요일 아니 목요일 오후 3시 보고서 작성",
        "수요일 오후 7시 말고 8시 보고서 작성",
        "수요일 오후 7시 아니 목요일 오후 8시 회사에서 보고서 작성",
        "수요일 오후 3시부터 5시까지 회사에서 회의",
        "수요일 오후 3시 서울역",
        "수요일 7시 강남역 술약속",
        "수요일 목요일 오후 3시 회사에서 회의",
        "수요일 오후 3시 그 카페에서 보고서 작성",
    ).map { text -> DynamicTest.dynamicTest(text) {
        val ai = CountingAi()
        val result = ScheduleHybridParserService(rules, ai).parse(text, ScheduleParseInputType.VOICE_TRANSCRIPT, "2026-12-05", 60)
        assertEquals(0, ai.calls, result.toString())
        assertEquals(0, ai.correctionCalls)
        assertFalse(result.aiAttempted)
        assertEquals(ScheduleParseSource.RULE, result.parseSource)
        if ("3시" !in text && "7시" !in text) {
            assertNull(result.time)
            assertTrue(result.needsReview)
        }
    } }

    @Test
    fun `unparsed written fields use AI but resolved date and clock remain protected`() {
        val ai = CountingAi().apply {
            result = ScheduleAiParseResult(
                destinationName = "강남", destinationEvidence = "강남", destinationConfidence = 1.0,
                title = "고등학교친구 와 회식", titleEvidence = "고등학교친구 와 회식", titleConfidence = 0.99,
                date = "2027-01-01", dateEvidence = "20260530", dateConfidence = 1.0,
                time = "08:30", timeEvidence = "오후8시30분", timeConfidence = 1.0,
            )
        }
        val result = ScheduleHybridParserService(rules, ai).parse("20260530 강남 오후8시30분 고등학교친구 와 회식", "2026-01-01", 60)
        assertEquals(1, ai.calls)
        assertEquals("강남", result.destination?.name)
        assertEquals("2026-05-30", result.date)
        assertEquals("20:30", result.time)
        assertEquals(ScheduleParseSource.AI_ASSISTED, result.parseSource)
    }

    @Test
    fun `missing clock does not prevent assistance for an actually unparsed written place`() {
        val ai = CountingAi().apply {
            result = ScheduleAiParseResult(destinationName = "라움라운지", destinationEvidence = "라움라운지에서", destinationConfidence = 0.99,
                time = "17:00", timeEvidence = "라움라운지에서", timeConfidence = 1.0)
        }
        val result = ScheduleHybridParserService(rules, ai).parse("수요일 라움라운지에서 보고서 작성", ScheduleParseInputType.TEXT, "2026-12-05", 60)
        assertEquals(1, ai.calls)
        assertEquals("라움라운지", result.destination?.name)
        assertNull(result.time)
        assertNull(result.startAt)
    }

    @Test
    fun `a fully parsed primary voice transcript does not need model selection`() {
        val ai = CountingAi()
        val result = ScheduleHybridParserService(rules, ai).parse(
            "수요일 오후 3시 회사에서 보고서 작성", ScheduleParseInputType.VOICE_TRANSCRIPT, "2026-12-05", 60, 0.96,
            listOf(ScheduleRecognitionAlternative("수요일 오후 3시 회사에서 보고서 작성해줘", 0.94)),
        )
        assertEquals(0, ai.calls)
        assertEquals(0, ai.correctionCalls)
        assertEquals("회사", result.destination?.name)
        assertFalse(result.aiAttempted)
    }

    @Test
    fun `invalid input is rejected before any voice candidate model call`() {
        val ai = CountingAi()
        assertThrows(BusinessException::class.java) {
            ScheduleHybridParserService(rules, ai).parse(
                "수요일 보고서 작성", ScheduleParseInputType.VOICE_TRANSCRIPT, "2026-12-05", 0, 0.5,
                listOf(ScheduleRecognitionAlternative("수요일 오후 3시 보고서 작성", 0.95)),
            )
        }
        assertEquals(0, ai.calls)
        assertEquals(0, ai.correctionCalls)
    }
}
