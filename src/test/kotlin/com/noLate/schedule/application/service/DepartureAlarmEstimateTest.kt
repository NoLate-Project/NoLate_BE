package com.noLate.schedule.application.service

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.eta.application.port.TransitJourneyProvider
import com.noLate.eta.domain.TransitJourney
import com.noLate.eta.infrastructure.tmap.TmapTransitJourneyMapper
import com.noLate.eta.infrastructure.tmap.TmapTransitJourneyProvider
import com.noLate.route.infrastructure.TmapTransitRouteClient
import com.noLate.schedule.application.TrafficProviderClient
import com.noLate.schedule.infrastructure.TmapTrafficClient
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import com.noLate.schedule.domain.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class DepartureAlarmEstimateTest {
    private val now = Instant.parse("2026-12-07T05:00:00Z")
    private val road = mock<TrafficProviderClient>()
    private val transit = mock<TransitJourneyProvider>()
    private val odsay = mock<TransitJourneyProvider>()
    private val service = DepartureAlarmEstimate(road, listOf(transit, odsay), Clock.fixed(now, ZoneOffset.UTC), 1440)
    private fun trip(hours: Long) = ScheduleDto(title = "약속", startAt = now.plusSeconds(hours * 3600).toString(),
        travelMode = ScheduleTravelMode.TRANSIT, notificationEnabled = true,
        origin = SchedulePlaceDto("동작역", lat = 37.503, lng = 126.981),
        destination = SchedulePlaceDto("신림역", lat = 37.484, lng = 126.929),
        category = ScheduleCategoryDto(id = "1"), travelMinutes = 111, departAt = now.toString(),
        route = jacksonObjectMapper().readTree("""{"departureAlarmOnly":true,"arrivalLeadMinutes":10,"departureProvider":"TMAP","providerCheckedAt":"fake"}"""))

    @Test
    fun `a week ahead each mode uses one TMAP HTTP request and no extra call for a memo edit`() {
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val requests = CopyOnWriteArrayList<Pair<String, String>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            requests.add(path to exchange.requestBody.bufferedReader().use { it.readText() })
            val body = when (path) {
                "/transit/routes" -> """
                    {"metaData":{"plan":{"itineraries":[
                      {"totalTime":3000,"legs":[{"mode":"BUS","sectionTime":3000,"service":1,
                        "route":"A","start":{"name":"동작역"},"end":{"name":"신림역"}}]},
                      {"totalTime":2383,"legs":[{"mode":"SUBWAY","sectionTime":2383,"service":1,
                        "route":"B","start":{"name":"동작역"},"end":{"name":"신림역"}}]}
                    ]}}}
                """
                "/tmap/routes/prediction" -> """
                    {"features":[{"properties":{"totalTime":2383,
                      "departureTime":"2026-12-14T13:10:17+0900","arrivalTime":"2026-12-14T13:50:00+0900"}}]}
                """
                else -> "{}"
            }.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val provider = TmapTransitJourneyProvider(listOf(TmapTransitRouteClient("test", url)),
                TmapTransitJourneyMapper(), clock)
            val estimator = DepartureAlarmEstimate(TmapTrafficClient("test", url, clock), listOf(provider), clock, 1440)
            val input = trip(168)
            for ((mode, expected) in listOf(ScheduleTravelMode.TRANSIT to "04:10:00", ScheduleTravelMode.CAR to "04:10:17")) {
                val saved = estimator.prepare(1, input.copy(travelMode = mode))
                assertEquals(40, saved.travelMinutes)
                assertEquals(Instant.parse("2026-12-14T${expected}Z"), Instant.parse(saved.departAt))
                assertEquals("TMAP", saved.route?.path("departureProvider")?.asText())
                assertFalse(saved.route!!.has("features") || saved.route!!.has("metaData"))
                val edited = estimator.prepare(1, saved.copy(notes = "메모만 변경"), saved)
                assertEquals(saved.departAt, edited.departAt)
            }
            assertEquals(listOf("/transit/routes", "/tmap/routes/prediction"), requests.map { it.first })
            val mapper = jacksonObjectMapper()
            assertEquals("202612141350", mapper.readTree(requests[0].second).path("searchDttm").asText())
            assertEquals("2026-12-14T13:50:00+0900",
                mapper.readTree(requests[1].second).at("/routesInfo/predictionTime").asText())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `changing the arrival lead recalculates departure without moving the appointment`() {
        whenever(transit.providerId).thenReturn("tmap")
        whenever(transit.search(any())).thenReturn(listOf(
            TransitJourney("tmap", now, now, now.plusSeconds(2400), 40, emptyList(), now)))
        val original = service.prepare(1, trip(48))
        val input = original.copy(route = jacksonObjectMapper().readTree(
            """{"departureAlarmOnly":true,"arrivalLeadMinutes":150}"""))
        val updated = service.prepare(1, input, original)
        assertEquals(original.startAt, updated.startAt)
        assertEquals(150, updated.route?.path("arrivalLeadMinutes")?.asInt())
        assertEquals(Instant.parse(original.departAt).minusSeconds(140 * 60L), Instant.parse(updated.departAt))
        val disabled = service.prepare(1, input.copy(notificationEnabled = false))
        assertEquals(150, disabled.route?.path("arrivalLeadMinutes")?.asInt())
        assertNull(disabled.departAt)
        verify(transit, times(2)).search(any())
        verify(odsay, never()).search(any())
        verifyNoInteractions(road)
    }

    @Test
    fun `transit estimate uses a two and a half hour lead exactly once`() {
        whenever(transit.providerId).thenReturn("tmap")
        whenever(transit.search(any())).thenReturn(listOf(
            TransitJourney("tmap", now, now, now.plusSeconds(2400), 40, emptyList(), now)))
        val appointment = trip(5).copy(route = jacksonObjectMapper().readTree(
            """{"departureAlarmOnly":true,"arrivalLeadMinutes":150}"""))
        val saved = service.prepare(1, appointment)
        assertEquals(appointment.startAt, saved.startAt)
        assertEquals(now.plusSeconds(110 * 60), Instant.parse(saved.departAt))
        verify(transit).search(argThat { departureAt == now.plusSeconds(150 * 60) })
    }

    @Test
    fun `a future trip never falls back to ODsay when TMAP is missing or returns no candidates`() {
        whenever(odsay.providerId).thenReturn("odsay")
        val withoutTmap = DepartureAlarmEstimate(road, listOf(odsay), Clock.fixed(now, ZoneOffset.UTC), 1440)
        assertThrows(com.noLate.global.error.BusinessException::class.java) { withoutTmap.prepare(1, trip(168)) }
        whenever(transit.providerId).thenReturn("tmap")
        whenever(transit.search(any())).thenReturn(emptyList())
        assertThrows(com.noLate.global.error.BusinessException::class.java) { service.prepare(1, trip(168)) }
        verify(transit).search(any())
        verify(odsay, never()).search(any())
        verifyNoInteractions(road)
    }

    @Test
    fun `a near transit trip uses TMAP only and keeps its original acquisition time during edits`() {
        whenever(transit.providerId).thenReturn("tmap")
        whenever(odsay.providerId).thenReturn("odsay")
        val fetched = now.minusSeconds(25)
        whenever(transit.search(any())).thenReturn(listOf(
            TransitJourney("tmap", now, now, now.plusSeconds(2400), 40, emptyList(), fetched)))
        val saved = service.prepare(1, trip(3))
        assertEquals("TMAP", saved.route?.get("departureProvider")?.asText())
        assertEquals(fetched.toString(), saved.route?.get("providerCheckedAt")?.asText())
        assertEquals(now.plusSeconds(130 * 60), Instant.parse(saved.departAt))
        val edited = service.prepare(1, trip(3).copy(notes = "수정"), saved)
        assertEquals(saved.route, edited.route)
        assertEquals(saved.departAt, edited.departAt)
        verify(transit, times(1)).search(any())
        verify(odsay, never()).search(any())
        verifyNoInteractions(road)
    }
}
