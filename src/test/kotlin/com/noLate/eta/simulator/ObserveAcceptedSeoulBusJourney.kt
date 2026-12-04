package com.noLate.eta.simulator

import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.transit.domain.SeoulBusRideService
import com.noLate.transit.domain.SeoulBusVehicleObservationStatus
import com.noLate.transit.domain.SeoulBusVehicleQuery
import com.noLate.transit.infrastructure.SeoulTransitArrivalClient
import com.noLate.transit.infrastructure.TransitProviderApplicationException
import com.noLate.transit.infrastructure.TransitProviderWireMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.time.Instant
import java.time.ZoneId
import java.util.Properties

/** Independent public stop-state observations for the specific bus bound by the isolated Worker. */
object ObserveAcceptedSeoulBusJourney {
    private const val MAX_HTTP_CALLS = 20
    private const val BOARDING_LATE_SECONDS = 120L
    private const val ALIGHTING_LATE_SECONDS = 360L
    private val seoul = ZoneId.of("Asia/Seoul")

    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2)
        val output = Path.of(args[0]).toRealPath()
        val evaluation = Path.of(args[1]).toRealPath()
        require(output.toString().startsWith("/private/tmp/nolate-accepted-bus-observation."))
        require(evaluation.parent.toString().startsWith("/private/tmp/nolate-eta-real-e2e.") &&
            evaluation.fileName.toString().matches(Regex("evaluation-[1-3]\\.json")))
        val mapper = jacksonObjectMapper().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        val worker = mapper.readTree(evaluation.toFile())
        require(worker.path("classification").asText() == "REAL_PROVIDER_ISOLATED_WORKER" &&
            worker.path("database").asText() == "H2_MEMORY_ONLY" && worker.path("providersMocked").isBoolean &&
            !worker.path("providersMocked").asBoolean() && worker.path("clockMode").asText() == "SYSTEM_WALL_CLOCK")
        val snapshot = worker.path("effectiveSnapshot")
        val direct = worker.path("publicDirectSeoulBus").isBoolean && worker.path("publicDirectSeoulBus").asBoolean()
        val initial = (direct || worker.path("mixedRouteOrder").asText() == "bus-rail") && snapshot.path("accepted").asBoolean() &&
            worker.path("source").asText() == "LIVE_PROVIDER" && worker.path("stale").isBoolean &&
            !worker.path("stale").asBoolean() && worker.path("failureReason").isNull
        require(!direct || (initial && snapshot.path("routeChanged").isBoolean && !snapshot.path("routeChanged").asBoolean()))
        val binding = snapshot.path(if (initial) "lastAcceptedSeoulBusJourney" else "plannedSeoulBusJourney")
        val ride = binding.path("rides").single()
        val service = mapper.treeToValue(ride.path("service"), SeoulBusRideService::class.java)
        val route = if (initial) snapshot.path("effectiveTransitRoute") else snapshot.path("plannedRouteUpdate").path("route")
        require(route.path("provider").asText() == "odsay" && route.path("identity") == binding.path("routeIdentity") &&
            route.path("departureAt") == binding.path("departureAt"))
        val bus = route.path("segments").single { it.path("kind").asText() == "BUS" }
        require(!direct || (bus.path("lineName").asText() == "360" &&
            route.path("segments").map { it.path("kind").asText() } == listOf("WALK", "BUS", "WALK")))
        require(bus.path("sequence") == ride.path("sequence"))
        val prediction = bus.path("busRidePrediction")
        val boarding = Instant.parse(prediction.path("boardingAt").asText())
        val alighting = Instant.parse(prediction.path("alightingAt").asText())
        val source = Instant.parse(prediction.path("sourceUpdatedAt").asText())
        val now = Instant.now()
        require(source <= boarding && boarding < alighting && now < alighting &&
            boarding.atZone(seoul).toLocalDate() == now.atZone(seoul).toLocalDate())
        if (initial) {
            val first = snapshot.path("firstBoardingObservation")
            require(first.path("provider").asText() == "seoul-bus" &&
                first.path("expectedBoardingAt").asText() == boarding.toString() &&
                first.path("sourceUpdatedAt").asText() == source.toString() &&
                source in now.minusSeconds(45)..now && boarding > now)
        }
        val due = positionReadPlan(boarding, alighting, now)
        require(due.isNotEmpty() && due.size + 1 <= MAX_HTTP_CALLS)
        val query = SeoulBusVehicleQuery(service.routeId, (service.boarding.order - 2).coerceAtLeast(1),
            (service.alighting.order + 1).coerceAtMost(999))
        val settings = Properties().apply { Files.newBufferedReader(Path.of("env.local.properties")).use(::load) }
        val registry = SimpleMeterRegistry()
        val metrics = TransitProviderWireMetrics(registry)
        Files.writeString(output.resolve("plan.json"), mapper.writeValueAsString(mapOf(
            "sourceEvaluation" to evaluation.toString(), "routeId" to service.routeId, "busNumber" to bus.path("lineName").asText(),
            "bindingSource" to if (initial) "ACCEPTED_INITIAL_ETA" else "PLANNED_ROUTE_UPDATE",
            "boardingStop" to service.boarding, "alightingStop" to service.alighting,
            "boardingPredictionAt" to boarding, "alightingPredictionAt" to alighting,
            "observationLateSeconds" to mapOf("boarding" to BOARDING_LATE_SECONDS, "alighting" to ALIGHTING_LATE_SECONDS),
            "plannedSnapshots" to due.size, "maximumHttpCalls" to MAX_HTTP_CALLS,
        )), CREATE_NEW)
        var completed = 0
        var failureCode: String? = null
        try {
            SeoulTransitArrivalClient(settings.getProperty("SEOUL_OPENAPI_KEY", ""), settings.getProperty("SEOUL_SUBWAY_API_KEY", ""),
                settings.getProperty("SEOUL_BUS_API_KEY", ""),
                settings.getProperty("SEOUL_SUBWAY_BASE_URL", "http://swopenAPI.seoul.go.kr/api/subway"),
                settings.getProperty("SEOUL_BUS_BASE_URL", "http://ws.bus.go.kr/api/rest"),
                allowInsecureHttp = settings.getProperty("SEOUL_ALLOW_INSECURE_HTTP") == "true", wireMetrics = metrics).use { client ->
                val catalog = client.getBusRouteStops(service.routeId)
                require(catalog.singleOrNull { service.boarding.matches(it) }?.direction == service.direction &&
                    catalog.singleOrNull { service.alighting.matches(it) }?.direction == service.direction)
                val stops = catalog.groupBy { it.stationId }
                Files.newBufferedWriter(output.resolve("positions.jsonl"), CREATE_NEW).use { stream ->
                    for (slot in due) {
                        val wait = slot.toEpochMilli() - System.currentTimeMillis()
                        if (wait > 0) Thread.sleep(wait)
                        check(Instant.now().atZone(seoul).toLocalDate() == now.atZone(seoul).toLocalDate())
                        val batch = client.getBusVehicleObservations(query)
                        check(batch.status != SeoulBusVehicleObservationStatus.CREDENTIAL_UNAVAILABLE && metrics.failureDiagnostics().isEmpty())
                        val matches = batch.observations.filter { service.matchesVehicle(it.vehicleId) }.mapNotNull { row ->
                            val stop = stops[row.lastStationId]?.singleOrNull()?.takeIf { it.direction == service.direction }
                                ?: return@mapNotNull null
                            mapOf("stationId" to stop.stationId, "order" to stop.sequence, "atStop" to row.atStop,
                                "sourceUpdatedAt" to row.sourceUpdatedAt, "receivedAt" to row.receivedAt)
                        }
                        stream.write(mapper.writeValueAsString(mapOf("scheduledAt" to slot, "matchedVehicleStates" to matches,
                            "status" to batch.status, "rejectedCount" to batch.rejectedCount)))
                        stream.newLine()
                        stream.flush()
                        completed++
                    }
                }
            }
        } catch (failure: Exception) {
            failureCode = if (failure is TransitProviderApplicationException) failure.code else failure.javaClass.simpleName
        } finally {
            val httpCalls = registry.find("nolate.eta.transit.provider.wire.duration").timers().sumOf { it.count() }
            Files.writeString(output.resolve("collection-report.json"), mapper.writeValueAsString(mapOf(
                "classification" to "PUBLIC_MATCHED_BUS_STOP_STATE_OBSERVATION", "completedSnapshots" to completed,
                "plannedSnapshots" to due.size, "physicalHttpCalls" to httpCalls, "maximumHttpCalls" to MAX_HTTP_CALLS,
                "failureCode" to failureCode, "physicalPassengerTripVerified" to false,
            )), CREATE_NEW)
            registry.close()
        }
        check(completed == due.size && failureCode == null) { "Public bus observation stopped without retry" }
    }

    internal fun positionReadPlan(boarding: Instant, alighting: Instant, now: Instant): List<Instant> {
        val serviceDate = now.atZone(seoul).toLocalDate()
        val closeReadOffsets = -60L..90L step 25
        // Preserve coverage around both stops and reserve five reads for a delayed alighting.
        return (closeReadOffsets.map(boarding::plusSeconds) + closeReadOffsets.map(alighting::plusSeconds) +
            (120L..ALIGHTING_LATE_SECONDS step 60).map(alighting::plusSeconds))
            .filter { it > now && it <= now.plusSeconds(3600) && it.atZone(seoul).toLocalDate() == serviceDate }
            .distinct().sorted()
    }
}
