package com.noLate.route.infrastructure

import com.noLate.admin.observeCalls
import com.noLate.admin.ApiUsage
import com.noLate.admin.ProviderCall
import com.noLate.global.observability.DepartureProviderBudget
import com.fasterxml.jackson.databind.JsonNode
import com.noLate.route.application.TransitRouteProvider
import com.noLate.route.domain.TransitRouteRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import com.noLate.eta.resilience.EtaCalculationDeadline
import com.noLate.eta.resilience.EtaDeadlineAwareClientHttpRequestFactory
import org.springframework.http.client.ClientHttpRequestFactory
import java.time.Duration

@Component
// Shared by the departure alarm estimator and existing route integrations.
@ConditionalOnProperty(prefix = "routing.tmap", name = ["transit-enabled"], havingValue = "true")
class TmapTransitRouteClient(
    @Value("\${routing.tmap.app-key}") appKey: String,
    @Value("\${routing.tmap.base-url}") baseUrl: String,
    calculationDeadline: EtaCalculationDeadline = EtaCalculationDeadline(),
    requestFactory: ClientHttpRequestFactory = EtaDeadlineAwareClientHttpRequestFactory(
        calculationDeadline = calculationDeadline,
        // 일반 검색의 기존 timeout은 보존하고 ETA 재조회에서는 남은 계산 예산으로 제한한다.
        configuredConnectTimeout = Duration.ofSeconds(3),
        configuredReadTimeout = Duration.ofSeconds(8),
    ),
    private val apiUsage: ApiUsage? = null,
) : TransitRouteProvider {
    private val restClient = RestClient.builder()
        .requestInterceptor(DepartureProviderBudget.interceptor())
        .observeCalls(apiUsage, ProviderCall.TMAP_TRANSIT)
        .baseUrl(baseUrl)
        .defaultHeader("appKey", appKey)
        .requestFactory(requestFactory)
        .build()

    override fun providerId(): String = "tmap"

    override fun getRoutes(request: TransitRouteRequest): JsonNode = restClient.post()
        .uri("/transit/routes")
        .contentType(MediaType.APPLICATION_JSON)
        .body(
            linkedMapOf<String, Any>(
                "startX" to request.startX.toString(),
                "startY" to request.startY.toString(),
                "endX" to request.endX.toString(),
                "endY" to request.endY.toString(),
                "count" to request.count,
                "lang" to request.lang,
                "format" to request.format,
            ).apply {
                request.searchDttm?.let { put("searchDttm", it) }
            }
        )
        .retrieve()
        .body(JsonNode::class.java)
        ?: error("TMAP 대중교통 경로 응답이 비어 있습니다.")
}
