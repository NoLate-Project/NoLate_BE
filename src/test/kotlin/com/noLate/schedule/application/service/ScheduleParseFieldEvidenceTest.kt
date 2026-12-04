package com.noLate.schedule.application.service

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.schedule.application.*
import com.noLate.schedule.domain.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class ScheduleParseFieldEvidenceTest {
    private val rules = ScheduleTextParserService()
    private val unavailable = object : ScheduleAiParser {
        override fun parse(text: String, referenceDate: String) = ScheduleAiParseOutcome(false)
    }

    @TestFactory
    fun `field corpus preserves values evidence and review scope without an AI provider`(): List<DynamicTest> {
        val cases = jacksonObjectMapper().readTree(javaClass.getResourceAsStream("/schedule/parse-field-corpus.json"))
        return cases.map { case -> DynamicTest.dynamicTest(case["id"].asText()) {
            val text = case["text"].asText()
            val type = ScheduleParseInputType.valueOf(case["inputType"].asText())
            val result = ScheduleHybridParserService(rules, unavailable).parse(text, type, "2026-12-05", 60)
            fun expected(key: String) = case[key].takeUnless { it.isNull }?.asText()
            assertEquals(expected("date"), result.date, "date")
            assertEquals(expected("time"), result.time, "time")
            assertEquals(expected("destination"), result.destination?.name, "destination")
            expected("title")?.let { assertEquals(it, result.title, "title") }
            val fields = requireNotNull(result.fieldEvidence)
            val reviews = case["review"].map { it.asText() }
            for ((key, field) in mapOf("date" to fields.date, "time" to fields.time, "destination" to fields.destination)) {
                if (key in reviews) assertTrue(field.status != ScheduleFieldStatus.CONFIRMED, key)
                else if (expected(key) == null) assertEquals(ScheduleFieldStatus.ABSENT, field.status, key)
                else assertEquals(ScheduleFieldStatus.CONFIRMED, field.status, key)
                field.evidence.forEach { assertTrue(text.contains(it), "Evidence must quote original source: $it") }
            }
            if (fields.destination.status == ScheduleFieldStatus.ABSENT) assertFalse("destination" in result.missingFields)
            if (result.date != null && result.time != null) {
                val instant = LocalDate.parse(result.date).atTime(LocalTime.parse(result.time)).atZone(ZoneId.of("Asia/Seoul")).toInstant()
                assertEquals(instant.toString(), result.startAt)
            } else assertNull(result.startAt)
            if (type in setOf(ScheduleParseInputType.SHARE_TEXT, ScheduleParseInputType.CONVERSATION)) assertEquals(text, result.notes)
        } }
    }

    @Test
    fun `high confidence cannot introduce absent fields or fabricate evidence on any channel`() {
        val ai = object : ScheduleAiParser {
            override fun parse(text: String, referenceDate: String) = ScheduleAiParseOutcome(true, ScheduleAiParseResult(
                date = "2026-12-25", dateConfidence = 1.0, dateEvidence = "크리스마스",
                time = "17:00", timeConfidence = 1.0, timeEvidence = "오후 5시",
                destinationName = "강남역", destinationConfidence = 1.0, destinationEvidence = "강남역에서",
                title = "리포트 회의", titleConfidence = 1.0, titleEvidence = "리포트 회의",
            ))
        }
        for (type in ScheduleParseInputType.entries) {
            val result = ScheduleHybridParserService(rules, ai).parse("보고서 작성", type, "2026-12-05", 60)
            assertEquals(type == ScheduleParseInputType.TEXT, result.aiAttempted)
            assertNull(result.date)
            assertNull(result.time)
            assertNull(result.startAt)
            assertNull(result.destination)
            assertNotEquals("리포트 회의", result.title)
        }
    }

    @Test
    fun `AI cannot restore canceled values change another field or attach an unwritten address`() {
        val ai = object : ScheduleAiParser {
            override fun parse(text: String, referenceDate: String) = ScheduleAiParseOutcome(true, ScheduleAiParseResult(
                date = "2026-12-09", dateConfidence = 1.0, dateEvidence = "수요일",
                time = "07:00", timeConfidence = 1.0, timeEvidence = "오후 7시",
                destinationName = "모노룸", destinationAddress = "서울 강남구 가짜로 123",
                destinationConfidence = 1.0, destinationEvidence = "모노룸에서",
            ))
        }
        val text = "수요일 말고 목요일 오후 7시 말고 8시 모노룸에서 보고서 작성"
        val result = ScheduleHybridParserService(rules, ai).parse(text, ScheduleParseInputType.TEXT, "2026-12-05", 60)
        assertEquals("2026-12-10", result.date)
        assertEquals("20:00", result.time)
        assertEquals("모노룸", result.destination?.name)
        assertNull(result.destination?.address)
        assertEquals(ScheduleFieldSource.AI, result.fieldEvidence?.destination?.source)
        assertTrue(result.fieldEvidence?.date?.reasonCodes?.contains("SELF_CORRECTION") == true)
    }

    @Test
    fun `a grounded AI activity title is independent from a missing optional place`() {
        val ai = object : ScheduleAiParser {
            override fun parse(text: String, referenceDate: String) = ScheduleAiParseOutcome(true, ScheduleAiParseResult(
                title = "보고서 작성", titleConfidence = 0.99, titleEvidence = "보고서 작성",
                date = "2027-01-01", dateConfidence = 1.0, dateEvidence = "보고서 작성",
                time = "08:00", timeConfidence = 1.0, timeEvidence = "보고서 작성",
            ))
        }
        val result = ScheduleHybridParserService(rules, ai).parse(
            "2026-12-09 오후 3시 보고서 작성", ScheduleParseInputType.TEXT, "2026-12-05", 60,
        )
        assertEquals("보고서 작성", result.title)
        assertFalse(result.titleDerivedFromTimeOrPlace)
        assertEquals(ScheduleFieldSource.AI, result.fieldEvidence?.title?.source)
        assertEquals("2026-12-09", result.date)
        assertEquals("15:00", result.time)
        assertNull(result.destination)
        assertEquals(ScheduleFieldStatus.ABSENT, result.fieldEvidence?.destination?.status)
        val absent = ScheduleHybridParserService(rules, ai).parse("보고서 작성", ScheduleParseInputType.TEXT, "2026-12-05", 60)
        assertNull(absent.date)
        assertNull(absent.time)
    }

    @Test
    fun `an explicit time range remains a range while its date is corrected`() {
        val result = ScheduleHybridParserService(rules, unavailable).parse(
            "수요일 말고 목요일 오후 3시부터 5시까지 회사에서 회의", ScheduleParseInputType.CONVERSATION, "2026-12-05", 60,
        )
        assertEquals("2026-12-10T06:00:00Z", result.startAt)
        assertEquals("2026-12-10T08:00:00Z", result.endAt)
        assertTrue(result.hasExplicitEndTime)
        assertEquals(ScheduleFieldStatus.CONFIRMED, result.fieldEvidence?.time?.status, result.toString())
    }
}
