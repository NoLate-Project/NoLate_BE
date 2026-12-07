package com.noLate.route.quickshare

import com.noLate.admin.observeCalls
import com.noLate.admin.ApiUsage
import com.noLate.admin.ProviderCall
import com.fasterxml.jackson.databind.JsonNode
import com.noLate.schedule.domain.ScheduleTravelMode
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.net.URLEncoder
import kotlin.math.ceil
import com.noLate.global.config.externalHttpRequestFactory

@Component
@ConditionalOnProperty(prefix = "routing.tmap", name = ["enabled"], havingValue = "true")
class TmapQuickShareRouteProvider(
    @Value("\${routing.tmap.app-key}") appKey: String,
    @Value("\${routing.tmap.base-url}") baseUrl: String,
    private val apiUsage: ApiUsage? = null,
) : QuickShareRouteProvider {
    private val restClient = RestClient.builder()
        .observeCalls(apiUsage, ProviderCall.TMAP_QUICK_SHARE)
        .baseUrl(baseUrl)
        .defaultHeader("appKey", appKey)
        .requestFactory(externalHttpRequestFactory())
        .build()

    override fun searchPlaces(query: String): List<QuickSharePlace> {
        val normalized = query.trim()
        require(normalized.length in 1..120) { "장소 검색어는 1~120자여야 합니다." }
        val encoded = URLEncoder.encode(normalized, Charsets.UTF_8)
        val response = restClient.get()
            .uri("/tmap/pois?version=1&format=json&count=5&reqCoordType=WGS84GEO&resCoordType=WGS84GEO&searchKeyword=$encoded")
            .retrieve()
            .body(JsonNode::class.java)
            ?: return emptyList()

        return response.path("searchPoiInfo").path("pois").path("poi")
            .takeIf { it.isArray }
            ?.mapNotNull { poi ->
                val lat = poi.path("noorLat").asText().toDoubleOrNull() ?: return@mapNotNull null
                val lng = poi.path("noorLon").asText().toDoubleOrNull() ?: return@mapNotNull null
                val name = poi.path("name").asText().trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val roadAddress = listOf(
                    poi.path("upperAddrName").asText(),
                    poi.path("middleAddrName").asText(),
                    poi.path("lowerAddrName").asText(),
                    poi.path("roadName").asText(),
                    poi.path("firstNo").asText(),
                ).filter { it.isNotBlank() }.joinToString(" ").ifBlank { null }
                QuickSharePlace(
                    name = name,
                    address = roadAddress,
                    lat = lat,
                    lng = lng,
                    providerPlaceId = poi.path("id").asText().takeIf { it.isNotBlank() },
                )
            }
            .orEmpty()
            .distinctBy { "${it.name}:${it.lat}:${it.lng}" }
    }

    override fun getRouteOptions(request: QuickShareRouteRequest): List<QuickShareRouteOption> =
        when (request.mode) {
            ScheduleTravelMode.CAR -> listOf("0", "1", "2").mapIndexedNotNull { index, option ->
                runCatching { roadRoute(request, option, index) }.getOrNull()
            }
            ScheduleTravelMode.WALK -> listOf("0", "4").mapIndexedNotNull { index, option ->
                runCatching { roadRoute(request, option, index) }.getOrNull()
            }
            // Transit routes are owned by the TMAP transit adapter in QuickShareRouteService.
            ScheduleTravelMode.TRANSIT -> emptyList()
            else -> emptyList()
        }.distinctBy { "${it.mode}:${it.minutes}:${it.distanceMeters}" }

    private fun roadRoute(
        request: QuickShareRouteRequest,
        searchOption: String,
        index: Int,
    ): QuickShareRouteOption {
        val pedestrian = request.mode == ScheduleTravelMode.WALK
        val path = if (pedestrian) "/tmap/routes/pedestrian" else "/tmap/routes"
        val form = linkedMapOf(
            "startX" to request.origin.lng.toString(),
            "startY" to request.origin.lat.toString(),
            "endX" to request.destination.lng.toString(),
            "endY" to request.destination.lat.toString(),
            "startName" to (request.origin.name ?: "출발지"),
            "endName" to (request.destination.name ?: "도착지"),
            "reqCoordType" to "WGS84GEO",
            "resCoordType" to "WGS84GEO",
            "searchOption" to searchOption,
            "trafficInfo" to "Y",
        ).entries.joinToString("&") { (key, value) ->
            "$key=${URLEncoder.encode(value, Charsets.UTF_8)}"
        }
        val response = restClient.post()
            .uri("$path?version=1&format=json")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(form)
            .retrieve()
            .body(JsonNode::class.java)
            ?: error("TMAP 경로 응답이 비어 있습니다.")
        val properties = response.path("features").firstOrNull()?.path("properties")
            ?: error("TMAP 경로 요약이 없습니다.")
        val seconds = properties.path("totalTime").takeIf { it.isNumber }?.asDouble()
            ?: error("TMAP 이동 시간이 없습니다.")
        val minutes = ceil(seconds / 60.0).toInt().coerceAtLeast(1)
        val distance = properties.path("totalDistance").takeIf { it.isNumber }?.asInt()
        val label = when {
            pedestrian && searchOption == "4" -> "편안한 도보 경로"
            pedestrian -> "추천 도보 경로"
            searchOption == "1" -> "무료도로 우선"
            searchOption == "2" -> "최소시간 경로"
            else -> "추천 자동차 경로"
        }
        return QuickShareRouteOption(
            id = "${request.mode.name.lowercase()}-$index-$minutes",
            mode = request.mode,
            minutes = minutes,
            distanceMeters = distance,
            fareWon = properties.path("totalFare").takeIf { it.isNumber }?.asInt(),
            summary = label,
            providerRouteOption = searchOption,
        )
    }

}
