package com.noLate.schedule.application.service

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.schedule.application.*
import com.noLate.schedule.domain.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever

class ScheduleReservationFormTest {
    private val mapper = jacksonObjectMapper()
    private val fixture = mapper.readTree(javaClass.getResourceAsStream("/schedule/maeve-reservation.json"))

    @Test
    fun `honorific labels split values and both booked services parse without AI`() {
        for (type in listOf(ScheduleParseInputType.SHARE_TEXT, ScheduleParseInputType.CONVERSATION)) {
            var calls = 0
            val service = ScheduleHybridParserService(ScheduleTextParserService(), object : ScheduleAiParser {
                override fun parse(text: String, referenceDate: String): ScheduleAiParseOutcome { calls++; return ScheduleAiParseOutcome(false) }
            })
            val text = fixture["text"].asText()
            val result = service.parse(text, type, "2026-12-07", 60)
            assertEquals(0, calls)
            assertEquals(fixture["title"].asText(), result.title)
            assertFalse(result.titleDerivedFromTimeOrPlace)
            assertEquals(fixture["date"].asText(), result.date)
            assertEquals(fixture["time"].asText(), result.time)
            assertEquals("2026-12-12T03:30:00Z", result.startAt)
            assertEquals(fixture["venue"].asText(), result.destination?.name)
            assertEquals("서울 중구", result.destination?.address)
            assertEquals(text.trim(), result.notes)
            assertFalse(result.hasExplicitEndTime)
        }
    }

    @Test
    fun `an empty optional multiline field never consumes the next question or section`() {
        val text = """
            예약자: 테스트
            촬영종류(본식스냅, DVD)
            : 본식스냅
            날짜: 2026-12-12
            시간: 12:30
            메이크업샵 주소:
            예식장 및 홀: 테스트웨딩홀
            앨범 받으실 주소:
            =========DVD촬영예약=========
            촬영종류(본식DVD, 프리웨딩DVD)
            : 본식DVD
        """.trimIndent()
        val result = ScheduleTextParserService().parse(text, ScheduleParseInputType.SHARE_TEXT, "2026-12-07", 60)
        assertEquals("테스트웨딩홀", result.destination?.name)
        assertNull(result.destination?.address)
        assertEquals("테스트 본식스냅·DVD 촬영", result.title)
        assertEquals(text, result.notes)
    }

    @Test
    fun `AI refines a region-only place without replacing a confirmed region date time or title`() {
        val text = fixture["text"].asText()
        val type = ScheduleParseInputType.SHARE_TEXT
        val rules = spy(ScheduleTextParserService())
        val complete = rules.parse(text, type, "2026-12-07", 60)
        val partial = complete.copy(destination = complete.destination?.copy(name = null))
        doReturn(partial).whenever(rules).parse(text, type, "2026-12-07", 60)
        var calls = 0
        val ai = object : ScheduleAiParser {
            override fun parse(text: String, referenceDate: String): ScheduleAiParseOutcome {
                calls++
                return ScheduleAiParseOutcome(true, ScheduleAiParseResult(
                    destinationName = fixture["venue"].asText(), destinationEvidence = fixture["venue"].asText(), destinationConfidence = 0.99,
                    destinationAddress = "서울 강남구 가짜로 123", date = "2027-01-01", dateConfidence = 1.0, time = "00:30", timeConfidence = 1.0,
                ))
            }
        }
        val result = ScheduleHybridParserService(rules, ai).parse(text, type, "2026-12-07", 60)
        assertEquals(1, calls)
        assertEquals(fixture["venue"].asText(), result.destination?.name)
        assertEquals("서울 중구", result.destination?.address)
        assertEquals(complete.title, result.title)
        assertEquals(complete.startAt, result.startAt)
        assertEquals(ScheduleParseSource.AI_ASSISTED, result.parseSource)
    }

    @Test
    fun `a region-only event without a written venue does not trigger a name lookup by AI`() {
        var calls = 0
        val service = ScheduleHybridParserService(ScheduleTextParserService(), object : ScheduleAiParser {
            override fun parse(text: String, referenceDate: String): ScheduleAiParseOutcome { calls++; return ScheduleAiParseOutcome(false) }
        })
        val result = service.parse("제목: 팀 회의\n날짜: 2026-12-12\n시간: 12:30\n행사지역: 서울 중구", ScheduleParseInputType.SHARE_TEXT, "2026-12-07", 60)
        assertEquals(0, calls)
        assertNull(result.destination?.name)
        assertEquals("서울 중구", result.destination?.address)
    }

    @Test
    fun `AI failure leaves an unresolved venue in review rather than confirming only its region`() {
        val text = fixture["text"].asText()
        val rules = spy(ScheduleTextParserService())
        val complete = rules.parse(text, ScheduleParseInputType.SHARE_TEXT, "2026-12-07", 60)
        doReturn(complete.copy(destination = complete.destination?.copy(name = null))).whenever(rules)
            .parse(text, ScheduleParseInputType.SHARE_TEXT, "2026-12-07", 60)
        val service = ScheduleHybridParserService(rules, object : ScheduleAiParser {
            override fun parse(text: String, referenceDate: String) = ScheduleAiParseOutcome(true, warning = "AI 분석에 실패해 규칙 분석 결과만 반환했습니다.")
        })
        val result = service.parse(text, ScheduleParseInputType.SHARE_TEXT, "2026-12-07", 60)
        assertTrue(result.needsReview)
        assertEquals(ScheduleFieldStatus.NEEDS_REVIEW, result.fieldEvidence?.destination?.status)
        assertNull(result.destination?.name)
        assertEquals("서울 중구", result.destination?.address)
    }
}
