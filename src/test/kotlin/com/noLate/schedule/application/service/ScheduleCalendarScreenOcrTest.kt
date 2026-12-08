package com.noLate.schedule.application.service

import com.noLate.schedule.application.ScheduleAiParseOutcome
import com.noLate.schedule.application.ScheduleAiParseResult
import com.noLate.schedule.application.ScheduleAiParser
import com.noLate.schedule.domain.ScheduleFieldStatus
import com.noLate.schedule.domain.ScheduleParseInputType
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

class ScheduleCalendarScreenOcrTest {
    private val rules = ScheduleTextParserService()

    @Test
    fun `calendar preserves the source activity spelling without correcting report words`() {
        val title = "오알켐 구미공장 주긴보고"
        val source = screen(title = "할일/계획 ] $title")
        val result = rules.parse(source, ScheduleParseInputType.IMAGE_OCR, "2026-12-08", 60)
        assertEquals(title, result.title)
        assertEquals("2026-12-10", result.date)
        assertNull(result.time)
        assertEquals(source, result.notes)
    }

    @TestFactory
    fun `calendar layout variations retain activity and separate temporal fields`(): List<DynamicTest> {
        data class Case(val name: String, val date: String, val title: String, val time: String? = null, val place: String? = null)
        val title = "테스트제조 구미공장 주간보고"
        val cases = listOf(
            Case("plain date range", "2026.12.10 ~ 2026.12.10", "[할일/계획] $title"),
            Case("short weekday date range", "2026.12.10 (목) ~ 2026.12.10 (목)", "[할일/계획] $title"),
            Case("full weekday date range", "2026.12.10 목요일 ~ 2026.12.10 목요일", "[할일/계획] $title"),
            Case("period label", "기간 : 2026.12.10 ~ 2026.12.10", "[할일/계획] $title"),
            Case("date label and weekday", "일시 : 2026.12.10 (목)", "[할일/계획] $title"),
            Case("time on separate row", "2026.12.10\n시간 : 오후 5시", "[할일/계획] $title", "17:00"),
            Case("colon clock", "2026.12.10 12:30", "[할일/계획] $title", "12:30"),
            Case("morning clock", "2026.12.10 오전 9시", "[할일/계획] $title", "09:00"),
            Case("category bullet", "2026.12.10 ~ 2026.12.10", "[● 할일/계획] $title"),
            Case("OCR category delimiters", "2026.12.10 ~ 2026.12.10", "[• 할일/계획 1 $title"),
            Case("category on its own row", "2026.12.10 ~ 2026.12.10", "[할일/계획]\n$title"),
            Case("wrapped activity", "2026.12.10 ~ 2026.12.10", "[할일/계획] 테스트제조\n구미공장 주간보고"),
            Case("explicit title label", "2026.12.10 ~ 2026.12.10", "제목 : $title"),
            Case("title before date", "제목 : $title\n2026.12.10 ~ 2026.12.10", ""),
            Case("place is not a title continuation", "2026.12.10 ~ 2026.12.10", "[할일/계획] $title\n장소 : 서울역", place = "서울역"),
            Case("bare title after labeled date", "기간 : 2026.12.10 ~ 2026.12.10", title),
            Case("bare title after short weekday", "2026.12.10 (목)", title),
        )
        return cases.map { case -> DynamicTest.dynamicTest(case.name) {
            val source = screen(date = case.date, title = case.title)
            val result = rules.parse(source, ScheduleParseInputType.IMAGE_OCR, "2026-12-08", 60)
            assertAll(
                { assertEquals(title, result.title) },
                { assertEquals("2026-12-10", result.date) },
                { assertEquals(case.time, result.time) },
                { assertEquals(case.place, result.destination?.name) },
                { assertEquals(source.trim(), result.notes) },
            )
        } }
    }

    // Photograph layout reproduced with fictional names; no original photo is committed.
    private fun screen(date: String = "2026.12.10 ~ 2026.12.10", title: String = "[할일/계획] 테스트제조 구미공장 중간보고") = """
        전자결재
        일정
        게시판
        업무문의
        일정
        $date
        $title
        [등록자] 담당가 부장 등록일: 2026.12.03 18:30
        [참여자]
        담당나 주임
        담당다 대리
        [알림]
        [파일첨부]
        상세정보
        닫기
    """.trimIndent()

    @Test
    fun `calendar photo extracts activity instead of navigation and keeps complete OCR notes`() {
        val text = screen()
        val result = rules.parse(text, ScheduleParseInputType.IMAGE_OCR, "2026-12-08", 60)

        assertEquals("테스트제조 구미공장 중간보고", result.title)
        assertEquals("2026-12-10", result.date)
        assertNull(result.time, "A registration timestamp is not the event's start time")
        assertNull(result.startAt)
        assertNull(result.endAt)
        assertEquals(text, result.notes)
        assertNull(result.destination)
        assertFalse(result.titleDerivedFromTimeOrPlace)
        assertTrue(result.warnings.none { "서로 다른 날짜" in it })
    }

    @Test
    fun `calendar OCR tolerates misread category brackets without inventing missing characters`() {
        val text = screen(title = "1• 할일/계획 1 테스트 구미공짱 주보고")
            .replace("[등록자]", "[등록지]")
        val result = rules.parse(text, ScheduleParseInputType.IMAGE_OCR, "2026-12-08", 60)

        assertEquals("테스트 구미공짱 주보고", result.title)
        assertEquals("2026-12-10", result.date)
        assertNull(result.time)
        assertEquals(text, result.notes)
    }

    @Test
    fun `calendar title is preserved before spoken number normalization`() {
        listOf("오알켐", "오일", "삼일테크", "사월기획").forEach { company ->
            val title = "$company 구미공장 주간보고"
            val text = screen(title = "[할일/계획] $title")
            val result = rules.parse(text, ScheduleParseInputType.IMAGE_OCR, "2026-12-08", 60)
            assertEquals(title, result.title)
            assertEquals("2026-12-10", result.date)
            assertNull(result.time)
            assertEquals(listOf("2026.12.10 ~ 2026.12.10"), rules.sourceEvidence(text, ScheduleParseInputType.IMAGE_OCR, "date"))
            assertEquals(text, result.notes)
        }
    }

    @Test
    fun `calendar without event date never uses registration date`() {
        val result = rules.parse(screen(date = ""), ScheduleParseInputType.IMAGE_OCR, "2026-12-08", 60)
        assertNull(result.date)
        assertNull(result.time)
        assertEquals("테스트제조 구미공장 중간보고", result.title)
    }

    @Test
    fun `photo metadata label OCR errors cannot promote registration timestamp`() {
        val text = screen().replace("[등록자]", "음복지,").replace("등록일:", "등독일:")
        val result = rules.parse(text, ScheduleParseInputType.IMAGE_OCR, "2026-12-08", 60)
        assertEquals("2026-12-10", result.date)
        assertNull(result.time)
        assertEquals("테스트제조 구미공장 중간보고", result.title)
        assertEquals(text, result.notes)
    }

    @Test
    fun `event clock wins over later registration clock`() {
        val result = rules.parse(screen(date = "2026.12.10 오후 3시"), ScheduleParseInputType.IMAGE_OCR, "2026-12-08", 60)
        assertEquals("15:00", result.time)
        assertEquals("2026-12-10T06:00:00Z", result.startAt)
        assertTrue(result.warnings.none { "서로 다른 시간" in it })
    }

    @Test
    fun `hybrid preserves absent clock and source notes despite high confidence AI guesses`() {
        var calls = 0
        val ai = object : ScheduleAiParser {
            override fun parse(text: String, referenceDate: String): ScheduleAiParseOutcome {
                calls++
                return ScheduleAiParseOutcome(attempted = true, result = ScheduleAiParseResult(
                    time = "18:30", timeConfidence = 1.0, timeEvidence = "등록일: 2026.12.03 18:30",
                    summary = "축약한 보고 일정", summaryConfidence = 1.0,
                ))
            }
        }
        val text = screen()
        val result = ScheduleHybridParserService(rules, ai).parse(text, ScheduleParseInputType.IMAGE_OCR, "2026-12-08", 60)

        assertEquals(0, calls)
        assertEquals("테스트제조 구미공장 중간보고", result.title)
        assertEquals("2026-12-10", result.date)
        assertEquals(ScheduleFieldStatus.CONFIRMED, result.fieldEvidence?.date?.status)
        assertEquals(ScheduleFieldStatus.ABSENT, result.fieldEvidence?.time?.status)
        assertNull(result.time)
        assertEquals(text, result.notes)
        assertTrue(result.needsReview)
    }
}
