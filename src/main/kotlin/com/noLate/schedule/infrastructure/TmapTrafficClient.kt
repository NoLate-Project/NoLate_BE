package com.noLate.schedule.infrastructure

import com.noLate.admin.observeCalls
import com.noLate.admin.ApiUsage
import com.noLate.admin.ProviderCall
import com.noLate.global.observability.DepartureProviderBudget
import com.fasterxml.jackson.databind.JsonNode
import com.noLate.global.observability.EtaProviderMetricOutcome
import com.noLate.global.observability.NoLateOperationalMetrics
import com.noLate.global.observability.recordSafely
import com.noLate.schedule.application.EtaTravelTimePolicy
import com.noLate.schedule.application.TrafficFailureReasons
import com.noLate.schedule.application.TrafficProviderClient
import com.noLate.schedule.application.TrafficRequest
import com.noLate.schedule.application.TrafficResult
import com.noLate.schedule.application.fallbackResult
import com.noLate.schedule.domain.ScheduleTravelMode
import com.noLate.schedule.domain.TrafficSource
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.MediaType
import org.springframework.http.client.ClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.client.ResourceAccessException
import com.noLate.global.config.externalHttpRequestFactory
import java.net.SocketTimeoutException
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Component
@ConditionalOnProperty(prefix = "schedule.traffic.tmap", name = ["enabled"], havingValue = "true")
class TmapTrafficClient(
    @Value("\${schedule.traffic.tmap.app-key}") private val appKey: String,
    @Value("\${schedule.traffic.tmap.base-url}") baseUrl: String,
    private val clock: Clock = Clock.systemUTC(),
    requestFactory: ClientHttpRequestFactory = externalHttpRequestFactory(),
    @Value("\${schedule.traffic.max-travel-minutes:1440}")
    private val maxTravelMinutes: Int = EtaTravelTimePolicy.DEFAULT_MAX_TRAVEL_MINUTES,
    private val operationalMetrics: NoLateOperationalMetrics? = null,
    private val apiUsage: ApiUsage? = null,
) : TrafficProviderClient {
    init {
        EtaTravelTimePolicy.requireValidMaximum(maxTravelMinutes)
    }

    private val restClient = RestClient.builder()
        .requestInterceptor(DepartureProviderBudget.interceptor())
        .observeCalls(apiUsage, ProviderCall.TMAP_CAR)
        .baseUrl(baseUrl)
        .defaultHeader("appKey", appKey)
        .requestFactory(requestFactory)
        .build()

    override fun getTravelMinutes(request: TrafficRequest): TrafficResult {
        require(request.maxTravelMinutes == maxTravelMinutes) {
            "TrafficRequest와 TMAP client의 이동 시간 상한이 일치해야 합니다."
        }
        request.liveRefreshBlockedReason?.let { return request.fallbackResult(it) }

        if (request.travelMode == ScheduleTravelMode.BIKE) {
            return request.fallbackResult(
                TrafficFailureReasons.unsupportedMode(request.travelMode)
            )
        }
        if (request.travelMode == ScheduleTravelMode.TRANSIT) {
            return request.fallbackResult(TrafficFailureReasons.TRANSIT_ITINERARY_REFRESH_UNSUPPORTED)
        }
        if (
            request.travelMode in setOf(
                ScheduleTravelMode.CAR,
                ScheduleTravelMode.ETC,
                ScheduleTravelMode.WALK,
            ) &&
            !request.selectedRouteJson.isNullOrBlank() &&
            request.selectedRouteOption == null
        ) {
            return request.fallbackResult(TrafficFailureReasons.SELECTED_ROUTE_OPTION_MISSING)
        }

        val providerStartedAt = System.nanoTime()
        return runCatching {
            getLiveEstimate(request)
        }.fold(
            onSuccess = { result ->
                operationalMetrics.recordSafely {
                    recordEtaProviderCall(
                        EtaProviderMetricOutcome.SUCCESS,
                        System.nanoTime() - providerStartedAt,
                    )
                }
                result
            },
            onFailure = { exception ->
                val failureReason = providerFailureReason(exception)
                operationalMetrics.recordSafely {
                    recordEtaProviderCall(
                        failureReason.metricOutcome(),
                        System.nanoTime() - providerStartedAt,
                    )
                }
                request.fallbackResult(failureReason)
            },
        )
    }

    private fun getLiveEstimate(request: TrafficRequest): TrafficResult {
        val deadline = request.targetArrivalAt?.takeIf {
            request.travelMode == ScheduleTravelMode.CAR && it > request.evaluatedAt
        }
        if (deadline != null && request.plannedDepartureAt?.isAfter(request.evaluatedAt) == true) {
            val reference = predictionClock.format(deadline)
            val body = mapOf("routesInfo" to mapOf(
                "departure" to mapOf("lat" to request.originLat.toString(), "lon" to request.originLng.toString(),
                    "name" to "출발지", "depSearchFlag" to "03"),
                "destination" to mapOf("lat" to request.destinationLat.toString(), "lon" to request.destinationLng.toString(),
                    "name" to "도착지", "destSearchFlag" to "03"),
                "predictionType" to "departure", "predictionTime" to reference,
                "searchOption" to (request.selectedRouteOption ?: "0").padStart(2, '0'), "trafficInfo" to "Y",
            ))
            val response = restClient.post()
                .uri("/tmap/routes/prediction?version=1&reqCoordType=WGS84GEO&resCoordType=WGS84GEO")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve().body(JsonNode::class.java)
            val properties = response?.path("features")?.firstOrNull()?.path("properties")
            val seconds = travelSeconds(properties)
            val minutes = validatedTmapTravelMinutes(seconds, maxTravelMinutes, request.travelMode)
            val departure = providerInstant(properties, "departureTime")
            val arrival = providerInstant(properties, "arrivalTime")
            require(arrival == deadline.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
            require(java.time.Duration.between(departure, arrival).seconds == seconds.toLong())
            if (departure >= request.evaluatedAt) {
                return TrafficResult(travelMinutes = minutes, source = TrafficSource.LIVE_PROVIDER,
                    fetchedAt = Instant.now(clock), stale = false,
                    recommendedDepartureAt = departure, predictedArrivalAt = arrival)
            }
            // The arrival deadline is already out of reach. Use the one prediction to suggest
            // leaving now, without buying another route or presenting the old deadline as an ETA.
            if (request.singleRoadLookup) {
                return TrafficResult(minutes, TrafficSource.LIVE_PROVIDER, Instant.now(clock), stale = false,
                    recommendedDepartureAt = request.evaluatedAt,
                    predictedArrivalAt = request.evaluatedAt.plusSeconds(kotlin.math.ceil(seconds).toLong()))
            }
        }

        val properties = currentRoute(request)?.path("features")?.firstOrNull()?.path("properties")
        val seconds = travelSeconds(properties)
        val minutes = validatedTmapTravelMinutes(seconds, maxTravelMinutes, request.travelMode)
        // This endpoint describes leaving now. Only the dated prediction can recommend waiting.
        val departure = deadline?.let { request.evaluatedAt }
        return TrafficResult(travelMinutes = minutes, source = TrafficSource.LIVE_PROVIDER,
            fetchedAt = Instant.now(clock), stale = false, recommendedDepartureAt = departure,
            predictedArrivalAt = departure?.plusSeconds(kotlin.math.ceil(seconds).toLong()))
    }

    private fun travelSeconds(properties: JsonNode?): Double =
        properties?.path("totalTime")?.takeIf { it.isNumber }?.asDouble()
            ?: error("Tmap 응답에 totalTime이 없습니다.")

    private fun providerInstant(properties: JsonNode?, field: String): Instant =
        requireNotNull(runCatching {
            OffsetDateTime.parse(properties?.path(field)?.asText(), predictionClock).toInstant()
        }.getOrNull()) { "Tmap 응답의 시각이 올바르지 않습니다." }

    private fun currentRoute(request: TrafficRequest): JsonNode? {
        val path = when (request.travelMode) {
            ScheduleTravelMode.CAR,
            ScheduleTravelMode.ETC -> "/tmap/routes"
            ScheduleTravelMode.WALK -> "/tmap/routes/pedestrian"
            ScheduleTravelMode.TRANSIT -> error("대중교통 동일 itinerary 실시간 갱신은 지원하지 않습니다.")
            ScheduleTravelMode.BIKE -> error("자전거 실시간 ETA는 지원하지 않습니다.")
        }
        val form = linkedMapOf(
            "startX" to request.originLng.toString(),
            "startY" to request.originLat.toString(),
            "endX" to request.destinationLng.toString(),
            "endY" to request.destinationLat.toString(),
            "reqCoordType" to "WGS84GEO",
            "resCoordType" to "WGS84GEO",
            "startName" to "출발지",
            "endName" to "도착지",
            "trafficInfo" to "Y",
        ).apply {
            request.selectedRouteOption?.let { put("searchOption", it) }
        }.entries.joinToString("&") { (key, value) ->
            "$key=${java.net.URLEncoder.encode(value, Charsets.UTF_8)}"
        }

        return restClient.post()
            .uri("$path?version=1&format=json")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(form)
            .retrieve()
            .body(JsonNode::class.java)
    }

    private fun providerFailureReason(exception: Throwable): String {
        val causes = generateSequence(exception) { it.cause }.toList()
        return when {
            causes.any { it is SocketTimeoutException } -> TrafficFailureReasons.PROVIDER_TIMEOUT
            causes.any { it is RestClientResponseException } -> TrafficFailureReasons.PROVIDER_HTTP_ERROR
            causes.any { it is ResourceAccessException } -> TrafficFailureReasons.PROVIDER_UNAVAILABLE
            causes.any { it is IllegalStateException || it is IllegalArgumentException } ->
                TrafficFailureReasons.PROVIDER_INVALID_RESPONSE
            else -> TrafficFailureReasons.PROVIDER_UNAVAILABLE
        }
    }
}

private val predictionClock = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ").withZone(ZoneId.of("Asia/Seoul"))

private fun String.metricOutcome(): EtaProviderMetricOutcome =
    when (substringBefore(':')) {
        "PROVIDER_TIMEOUT" -> EtaProviderMetricOutcome.TIMEOUT
        "PROVIDER_HTTP_ERROR" -> EtaProviderMetricOutcome.HTTP_ERROR
        "PROVIDER_INVALID_RESPONSE" -> EtaProviderMetricOutcome.INVALID_RESPONSE
        else -> EtaProviderMetricOutcome.UNAVAILABLE
    }

internal fun validatedTmapTravelMinutes(
    totalTimeSeconds: Double,
    maxTravelMinutes: Int,
    travelMode: ScheduleTravelMode,
): Int {
    require(
        travelMode in setOf(
            ScheduleTravelMode.CAR,
            ScheduleTravelMode.ETC,
            ScheduleTravelMode.WALK,
            ScheduleTravelMode.TRANSIT,
        )
    ) {
        "지원하지 않는 TMAP 이동 수단입니다."
    }
    val minutes = EtaTravelTimePolicy.normalizeMinutes(totalTimeSeconds / 60.0, maxTravelMinutes)
        ?: error("TMAP 이동 시간은 유한한 양수이며 제품 상한 이하여야 합니다.")
    return minutes
}
