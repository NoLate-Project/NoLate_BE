package com.noLate.schedule.infrastructure

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.schedule.application.*
import com.noLate.schedule.application.service.*
import com.noLate.schedule.domain.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import java.io.File

/** Explicit external task only. A private input file can override the anonymized fixture. */
@Tag("external")
class GroqReservationIntegrationTest {
    @Test
    fun `a real Groq response completes an incompletely parsed reservation and preserves confirmed fields`() {
        val key = System.getenv("GROQ_API_KEY").orEmpty()
        assumeTrue(key.isNotBlank(), "GROQ_API_KEY is required")
        val mapper = jacksonObjectMapper()
        val privateFixture = System.getenv("SCHEDULE_RESERVATION_FIXTURE")?.takeIf { it.isNotBlank() }
        val fixture = if (privateFixture != null) mapper.readTree(File(privateFixture)) else
            mapper.readTree(javaClass.getResourceAsStream("/schedule/maeve-reservation.json"))
        val text = fixture["text"].asText()
        val type = ScheduleParseInputType.SHARE_TEXT
        val rules = spy(ScheduleTextParserService())
        val complete = rules.parse(text, type, "2026-12-07", 60)
        assertEquals(fixture["title"].asText(), complete.title)
        assertEquals(fixture["venue"].asText(), complete.destination?.name)

        // Exercise the real fallback/merge boundary for an older or incomplete rule result.
        // The ordinary rule-first path is checked separately and does not force an AI call.
        val partial = complete.copy(destination = complete.destination?.copy(name = null))
        doReturn(partial).whenever(rules).parse(text, type, "2026-12-07", 60)
        val provider = GroqScheduleAiParser(mapper, true, key, System.getenv("GROQ_MODEL") ?: "openai/gpt-oss-20b",
            System.getenv("GROQ_BASE_URL") ?: "https://api.groq.com/openai/v1")
        var calls = 0
        var providerResult: ScheduleAiParseOutcome? = null
        val observedProvider = object : ScheduleAiParser {
            override fun parse(text: String, referenceDate: String): ScheduleAiParseOutcome {
                assertFalse(Regex("""01[016789][-\s]?\d{3,4}[-\s]?\d{4}""").containsMatchIn(text))
                assertFalse(Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""").containsMatchIn(text))
                calls++
                return provider.parse(text, referenceDate).also { providerResult = it }
            }
        }
        val result = ScheduleHybridParserService(rules, observedProvider).parse(text, type, "2026-12-07", 60)
        assertEquals(1, calls)
        assertNotNull(providerResult?.result, providerResult?.warning)
        assertEquals(fixture["date"].asText(), providerResult?.result?.date)
        assertEquals(fixture["time"].asText(), providerResult?.result?.time)
        assertEquals(fixture["venue"].asText(), providerResult?.result?.destinationName)
        assertTrue(providerResult?.result?.title?.contains("본식") == true)
        assertEquals(fixture["title"].asText(), result.title)
        assertEquals(fixture["date"].asText(), result.date)
        assertEquals(fixture["time"].asText(), result.time)
        assertEquals(fixture["venue"].asText(), result.destination?.name)
        assertEquals("서울 중구", result.destination?.address)
        assertEquals("2026-12-12T03:30:00Z", result.startAt)
        assertEquals(text.trim(), result.notes)
        assertTrue(result.aiAttempted)
        assertEquals(ScheduleParseSource.AI_ASSISTED, result.parseSource)
        println("LIVE_RESERVATION_VERIFIED " + mapper.writeValueAsString(mapOf(
            "title" to result.title, "date" to result.date, "time" to result.time, "venue" to result.destination?.name,
            "aiResponded" to true, "parseSource" to result.parseSource, "notesPreserved" to (result.notes == text.trim()),
        )))
    }
}
