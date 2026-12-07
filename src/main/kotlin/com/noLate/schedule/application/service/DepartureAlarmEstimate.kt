package com.noLate.schedule.application.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.noLate.global.observability.DepartureProviderBudget
import com.noLate.eta.application.port.TransitJourneyProvider
import com.noLate.eta.domain.TransitJourneySearchRequest
import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.schedule.application.SelectedRouteMetadata
import com.noLate.schedule.application.TrafficFailureReasons
import com.noLate.schedule.application.TrafficProviderClient
import com.noLate.schedule.application.TrafficRequest
import com.noLate.schedule.application.TrafficResult
import com.noLate.schedule.application.TransitTimingBasis
import com.noLate.schedule.application.fallbackResult
import com.noLate.schedule.domain.ScheduleDto
import com.noLate.schedule.domain.ScheduleTravelMode
import com.noLate.schedule.domain.TrafficSource
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class DepartureAlarmEstimate(
    private val road: TrafficProviderClient,
    private val transitProviders: List<TransitJourneyProvider>,
    private val clock: Clock,
    @Value("\${schedule.traffic.max-travel-minutes:1440}") private val maximumMinutes: Int,
) {
    fun prepare(memberId: Long, input: ScheduleDto, previous: ScheduleDto? = null): ScheduleDto {
        val marked = input.route?.path("departureAlarmOnly")?.asBoolean() == true
        val migrate = previous != null && !marked && input.notificationEnabled == true && input.allDay != true &&
            input.travelMode in setOf(ScheduleTravelMode.TRANSIT, ScheduleTravelMode.CAR) &&
            (previous.notificationEnabled != true || !sameTrip(input, previous))
        if (!marked && !migrate) return input
        val route = JsonNodeFactory.instance.objectNode().apply {
            put("departureAlarmOnly", true)
            put("departureCheckMode", "once")
            put("arrivalLeadMinutes", SelectedRouteMetadata.leadMinutes(input.route))
            input.route?.get("importedTicket")?.let { ticket ->
                put("schemaVersion", 3)
                set<JsonNode>("importedTicket", ticket)
            }
        }
        if (input.notificationEnabled != true) return input.copy(route = route, travelMinutes = null, departAt = null)
        val mode = input.travelMode
        val now = clock.instant()
        val appointment = input.parsedStart()
        val lead = SelectedRouteMetadata.leadMinutes(input.route)
        val origin = input.origin
        val destination = input.destination
        if (input.allDay == true || mode !in setOf(ScheduleTravelMode.TRANSIT, ScheduleTravelMode.CAR) ||
            origin?.lat == null || origin.lng == null || destination?.lat == null || destination.lng == null)
            throw BusinessException(ErrorCode.INVALID_INPUT, "출발 알림의 출발지, 도착지와 이동수단을 확인해 주세요.")
        if (previous?.notificationEnabled == true && previous.departAt != null && previous.travelMinutes != null &&
            sameTrip(input, previous)) {
            // Only the persisted server estimate can supply provenance. Editing notes cannot renew it.
            previous.route?.get("providerCheckedAt")?.asText()?.let { route.put("providerCheckedAt", it) }
            previous.route?.get("departureProvider")?.asText()?.let { route.put("departureProvider", it) }
            return input.copy(route = route, travelMinutes = previous.travelMinutes, departAt = previous.departAt)
        }
        if (appointment <= now) throw BusinessException(ErrorCode.INVALID_INPUT, "미래 일정에 출발 알림을 설정해 주세요.")
        val target = appointment.minusSeconds(lead * 60L)
        val request = TrafficRequest(origin.lat, origin.lng, destination.lat, destination.lng, requireNotNull(mode),
            fallbackTravelMinutes = 1, evaluatedAt = now, plannedDepartureAt = target, targetArrivalAt = target, maxTravelMinutes = maximumMinutes)
        val result = DepartureProviderBudget.run(input.id, memberId, "save", singleTmapLookup = true) { calculate(request) }
        if (!result.accepted) throw BusinessException(ErrorCode.EXTERNAL_SERVICE_UNAVAILABLE,
            "이동 시간을 확인하지 못했어요. 다시 시도하거나 출발 알림을 끄고 저장해 주세요.")
        val fetchedAt = result.fetchedAt ?: now
        // Keep the exact clock from a road prediction, including seconds. Transit uses the selected duration.
        val departure = result.recommendedDepartureAt ?: target.minusSeconds(result.travelMinutes * 60L)
        route.put("providerCheckedAt", fetchedAt.toString())
        route.put("departureProvider", "TMAP")
        return input.copy(route = route, travelMinutes = result.travelMinutes, departAt = maxOf(now, departure).toString())
    }

    private fun sameTrip(input: ScheduleDto, previous: ScheduleDto) =
        input.travelMode == previous.travelMode && input.parsedStart() == previous.parsedStart() &&
            input.origin?.lat == previous.origin?.lat && input.origin?.lng == previous.origin?.lng &&
            input.destination?.lat == previous.destination?.lat && input.destination?.lng == previous.destination?.lng &&
            SelectedRouteMetadata.leadMinutes(input.route) == SelectedRouteMetadata.leadMinutes(previous.route)

    private fun ScheduleDto.parsedStart(): Instant = runCatching { Instant.parse(startAt) }
        .recoverCatching { java.time.LocalDateTime.parse(startAt).atZone(java.time.ZoneId.of("Asia/Seoul")).toInstant() }
        .getOrElse { throw BusinessException(ErrorCode.INVALID_INPUT, "일정 시각을 확인해 주세요.") }

    fun calculate(request: TrafficRequest): TrafficResult {
        request.liveRefreshBlockedReason?.let { return request.fallbackResult(it) }
        if (request.travelMode == ScheduleTravelMode.CAR)
            return road.getTravelMinutes(request.copy(selectedRouteJson = null, selectedRouteOption = "0", singleRoadLookup = true))
        if (request.travelMode != ScheduleTravelMode.TRANSIT)
            return request.fallbackResult(TrafficFailureReasons.unsupportedMode(request.travelMode))
        val target = requireNotNull(request.targetArrivalAt)
        val requested = maxOf(request.evaluatedAt, request.plannedDepartureAt ?: target)
        val minute = requested.truncatedTo(ChronoUnit.MINUTES)
        val searchAt = if (minute == requested) minute else minute.plusSeconds(60)
        val search = TransitJourneySearchRequest(originLat = request.originLat, originLng = request.originLng,
            destinationLat = request.destinationLat, destinationLng = request.destinationLng,
            departureAt = searchAt, maxTravelMinutes = request.maxTravelMinutes)
        val provider = transitProviders.singleOrNull { it.providerId.equals("tmap", ignoreCase = true) }
            ?: return request.fallbackResult(TrafficFailureReasons.PROVIDER_UNAVAILABLE)
        val journey = try {
            provider.search(search).filter { it.totalMinutes in 1..request.maxTravelMinutes }.minByOrNull { it.totalMinutes }
        } catch (ex: java.util.concurrent.CancellationException) {
            throw ex
        } catch (_: RuntimeException) {
            null
        } ?: return request.fallbackResult(TrafficFailureReasons.PROVIDER_UNAVAILABLE)
        val minutes = journey.totalMinutes
        val departure = maxOf(request.evaluatedAt, target.minusSeconds(minutes * 60L))
        return TrafficResult(minutes, TrafficSource.LIVE_PROVIDER, journey.fetchedAt, stale = false,
            recommendedDepartureAt = departure, predictedArrivalAt = departure.plusSeconds(minutes * 60L),
            transitTimingBasis = TransitTimingBasis.ROUTE_ESTIMATE_ONLY)
    }
}
