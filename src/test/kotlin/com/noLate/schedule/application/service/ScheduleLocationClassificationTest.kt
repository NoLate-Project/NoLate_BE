package com.noLate.schedule.application.service

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.schedule.application.ScheduleAiParseOutcome
import com.noLate.schedule.application.ScheduleAiParseResult
import com.noLate.schedule.application.ScheduleAiParser
import com.noLate.schedule.domain.ScheduleCategoryDto
import com.noLate.schedule.domain.ScheduleDto
import com.noLate.schedule.domain.ScheduleParseInputType
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ScheduleLocationClassificationTest {
    private val rules = ScheduleTextParserService()
    private val referenceDate = "2026-12-04"

    @Test
    fun `activity descriptions remain titles and never become places by word count`() {
        for (type in listOf(ScheduleParseInputType.VOICE_TRANSCRIPT, ScheduleParseInputType.CONVERSATION, ScheduleParseInputType.SHARE_TEXT)) {
            for (activity in listOf("위클리 리포트 준비", "보고서 작성", "주간 리포트 회의", "새 프로젝트 논의", "자료 번역")) {
                for (clock in listOf("", "오후 3시 ")) {
                    val result = rules.parse("수요일 $clock$activity", type, referenceDate, 60)
                    assertNull(result.destination, "$type: $clock$activity")
                    assertEquals(activity, result.title, "$type: $clock$activity")
                    assertEquals("2026-12-09", result.date)
                    assertEquals(if (clock.isEmpty()) null else "15:00", result.time)
                    assertFalse(result.titleDerivedFromTimeOrPlace)
                }
            }
        }
    }

    @Test
    fun `explicit places and task titles are extracted independently with or without a clock`() {
        val cases = listOf(
            Triple("회사에서 위클리 리포트 준비", "회사", "위클리 리포트 준비"),
            Triple("서울역에서 고객 미팅", "서울역", "고객 미팅"),
            Triple("카페 레이어드에서 보고서 작성", "카페 레이어드", "보고서 작성"),
            Triple("위클리 리포트 준비를 회사에서", "회사", "위클리 리포트 준비"),
        )
        for ((phrase, place, activity) in cases) {
            for (clock in listOf("", "오후 3시 ")) {
                val result = rules.parse("수요일 $clock$phrase", ScheduleParseInputType.VOICE_TRANSCRIPT, referenceDate, 60)
                assertEquals(place, result.destination?.name, phrase)
                assertEquals(activity, result.title, phrase)
            }
        }
        assertEquals("강남 용용선생", rules.parse("수요일 오후 7시 강남 용용선생 술약속", ScheduleParseInputType.VOICE_TRANSCRIPT, referenceDate, 60).destination?.name)
    }

    @Test
    fun `rules classify a clockless activity without consulting AI`() {
        for (place in listOf("위클리 리포트 준비", "리포트", "강남역")) {
            var calls = 0
            val service = ScheduleHybridParserService(rules, object : ScheduleAiParser {
                override fun parse(text: String, referenceDate: String): ScheduleAiParseOutcome {
                    calls++
                    return ScheduleAiParseOutcome(true, ScheduleAiParseResult(
                        time = "17:00", timeConfidence = 1.0,
                        destinationName = place, destinationConfidence = 1.0,
                        summary = "위클리 리포트 준비", summaryConfidence = 1.0,
                    ))
                }
            })
            val result = service.parse("수요일 위클리 리포트 준비", ScheduleParseInputType.VOICE_TRANSCRIPT, referenceDate, 60)
            assertEquals(0, calls)
            assertFalse(result.aiAttempted)
            assertNull(result.time)
            assertNull(result.startAt)
            assertNull(result.destination, place)
            assertEquals("위클리 리포트 준비", result.title)
        }
    }

    @Test
    fun `rules classify an explicit place without consulting AI for an unwritten clock`() {
        var calls = 0
        val service = ScheduleHybridParserService(rules, object : ScheduleAiParser {
            override fun parse(text: String, referenceDate: String): ScheduleAiParseOutcome {
                calls++
                return ScheduleAiParseOutcome(true, ScheduleAiParseResult(
                    destinationName = "회사", destinationConfidence = 1.0,
                    time = "18:00", timeConfidence = 1.0,
                ))
            }
        })
        val result = service.parse("수요일 회사에서 위클리 리포트 준비", ScheduleParseInputType.VOICE_TRANSCRIPT, referenceDate, 60)
        assertEquals(0, calls)
        assertEquals("회사", result.destination?.name)
        assertEquals("위클리 리포트 준비", result.title)
        assertNull(result.time)
    }

    @Test
    fun `an unavailable AI preserves correct rule classifications`() {
        val service = ScheduleHybridParserService(rules, object : ScheduleAiParser {
            override fun parse(text: String, referenceDate: String) = ScheduleAiParseOutcome(false)
        })
        val withoutPlace = service.parse("수요일 위클리 리포트 준비", ScheduleParseInputType.VOICE_TRANSCRIPT, referenceDate, 60)
        val withPlace = service.parse("수요일 회사에서 위클리 리포트 준비", ScheduleParseInputType.VOICE_TRANSCRIPT, referenceDate, 60)
        assertNull(withoutPlace.destination)
        assertEquals("위클리 리포트 준비", withoutPlace.title)
        assertEquals("회사", withPlace.destination?.name)
        assertEquals("위클리 리포트 준비", withPlace.title)
    }

    @Test
    fun `a timed activity can be persisted without inventing a location or departure alarm`() {
        val parsed = rules.parse("수요일 오후 3시 위클리 리포트 준비", ScheduleParseInputType.VOICE_TRANSCRIPT, referenceDate, 60)
        val saved = ScheduleDto(
            title = requireNotNull(parsed.title), startAt = requireNotNull(parsed.startAt), hasEndTime = false,
            destination = parsed.destination, notificationEnabled = false,
            category = ScheduleCategoryDto(id = "1", title = "개인", color = "#246BFE"),
        ).toEntity(1L).toDto(jacksonObjectMapper())
        assertEquals("위클리 리포트 준비", saved.title)
        assertNull(saved.destination)
        assertNull(saved.locationName)
        assertEquals("2026-12-09T06:00:00Z", saved.startAt)
        assertFalse(saved.notificationEnabled == true)
    }
}
