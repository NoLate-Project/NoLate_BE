package com.noLate.eta.simulator

import com.fasterxml.jackson.databind.JsonNode
import com.noLate.calendar.application.CalendarCacheWriter
import com.noLate.calendar.infrastructure.KasiCalendarClient
import com.noLate.calendar.infrastructure.KasiHoliday
import com.noLate.eta.infrastructure.seoul.SeoulTimetableServiceDay
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/** Test-classpath only. The caller must verify H2 before providing its writer. */
internal class RealCalendarEvidenceBootstrap(
    private val serviceDay: SeoulTimetableServiceDay,
    private val client: KasiCalendarClient,
    private val writer: CalendarCacheWriter,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** Reuse a complete public calendar already fetched by another H2 simulator during the same run. */
    fun reuse(date: LocalDate, receipt: JsonNode, days: JsonNode): Map<String, Any?> {
        val month = YearMonth.from(date)
        val receivedAt = LocalDateTime.parse(receipt.path("receivedAt").asText())
        val now = LocalDateTime.ofInstant(clock.instant(), ZoneId.of("Asia/Seoul"))
        require(receipt.path("source").asText() == "ACTUAL_KASI_MONTH_FETCH_IN_H2" &&
            receipt.path("productionDatabaseModified").isBoolean && !receipt.path("productionDatabaseModified").asBoolean() &&
            YearMonth.from(LocalDate.parse(receipt.path("date").asText())) == month &&
            receivedAt in now.minusDays(7)..now)
        require(days.isArray && days.map { it.path("date").asText() } ==
            (1..month.lengthOfMonth()).map { month.atDay(it).toString() })
        val holidays = days.flatMap { day ->
            val entries = day.path("holidays")
            require(entries.isArray)
            entries.map { holiday ->
                val name = holiday.path("name").asText()
                val type = holiday.path("type").asText()
                require(name.isNotBlank() && type.isNotBlank())
                KasiHoliday(LocalDate.parse(day.path("date").asText()), name, type)
            }
        }
        val dates = receipt.path("holidayDates")
        require(dates.isArray && holidays.map { it.date.toString() }.toSet() == dates.map { it.asText() }.toSet())
        writer.replaceHolidayMonth(month, holidays, receivedAt)
        return mapOf("source" to "REUSED_ACTUAL_KASI_MONTH_FROM_ISOLATED_H2", "date" to date,
            "weekTag" to checkNotNull(serviceDay.weekTag(date)), "receivedAt" to receivedAt,
            "additionalKasiCalls" to 0, "holidayDates" to dates, "productionDatabaseModified" to false)
    }

    fun prepare(date: LocalDate): Map<String, Any?> {
        val existing = serviceDay.weekTag(date)
        if (existing != null) return mapOf("source" to "EXISTING_VERIFIED_SERVICE_DAY", "date" to date,
            "weekTag" to existing, "additionalKasiCalls" to 0)
        check(client.isAvailable()) { "Actual KASI evidence is required; no weekday guess is allowed" }
        // Fetch once before marking freshness. An API failure or incomplete page must abort;
        // do not turn an unsuccessful response into an empty/ordinary working day.
        val holidays = client.fetchHolidayMonth(YearMonth.from(date))
        val receivedAt = LocalDateTime.ofInstant(clock.instant(), ZoneId.of("Asia/Seoul"))
        writer.replaceHolidayMonth(YearMonth.from(date), holidays, receivedAt)
        val verified = checkNotNull(serviceDay.weekTag(date)) { "Fetched holiday evidence did not verify the service day" }
        return mapOf("source" to "ACTUAL_KASI_MONTH_FETCH_IN_H2", "date" to date, "weekTag" to verified,
            "receivedAt" to receivedAt, "additionalKasiCalls" to 1,
            "holidayDates" to holidays.map { it.date }.distinct(), "productionDatabaseModified" to false)
    }
}
