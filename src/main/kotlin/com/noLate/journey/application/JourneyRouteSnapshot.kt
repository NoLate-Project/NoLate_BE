package com.noLate.journey.application

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.journey.domain.JourneyLeg
import com.noLate.notification.domain.OpaquePushIdentifier
import com.noLate.schedule.domain.ScheduleTravelMode
import com.noLate.schedule.domain.SchedulePlaceDto
import com.noLate.schedule.domain.ScheduleTravelPlanDto
import com.noLate.schedule.domain.ScheduleTravelPlanStatus

data class JourneyRouteSnapshot @JvmOverloads constructor(
    val json: String, val legsJson: String, val fingerprint: String, val legs: List<JourneyLeg>,
    @get:com.fasterxml.jackson.annotation.JsonIgnore val owner: SavedPlanOwner? = null,
) {
    data class SavedPlanOwner(val scheduleId: Long, val memberId: Long)
    companion object {
        /** Rebuild only a server-persisted, previously admitted reroute snapshot. */
        fun fromReroute(json: String, expectedFingerprint: String, mapper: ObjectMapper): JourneyRouteSnapshot {
            if (json.toByteArray(Charsets.UTF_8).size !in 1..1_048_576 ||
                OpaquePushIdentifier.fingerprint(json) != expectedFingerprint)
                throw BusinessException(ErrorCode.INVALID_STATE, "새 경로 저장 내용이 변경되었습니다.")
            val route = runCatching { mapper.readTree(json) }.getOrNull()
                ?: throw BusinessException(ErrorCode.INVALID_STATE, "새 경로를 읽을 수 없습니다.")
            val legs = route.path("transitLegs")
            if (!legs.isArray || legs.size() !in 3..31 || legs.size() % 2 != 1 ||
                legs.withIndex().any { (index, leg) ->
                    leg.path("kind").asText() != if (index % 2 == 0) "WALK" else "BUS"
                }) throw BusinessException(ErrorCode.INVALID_STATE, "새 경로 구간이 올바르지 않습니다.")
            return JourneyRouteSnapshot(json, mapper.writeValueAsString(legs), expectedFingerprint, describe(legs))
        }

        fun from(plan: ScheduleTravelPlanDto, mapper: ObjectMapper): JourneyRouteSnapshot {
            if (plan.status != ScheduleTravelPlanStatus.READY || plan.travelMode != ScheduleTravelMode.TRANSIT) {
                throw BusinessException(ErrorCode.INVALID_STATE, "현재 사용할 수 있는 본인의 대중교통 경로가 필요합니다.")
            }
            val saved = plan.route ?: throw BusinessException(ErrorCode.INVALID_STATE, "저장된 대중교통 경로가 없습니다.")
            val route = withDestinationWalk(saved, plan.destination, mapper)
            val rawLegs = sequenceOf(
                route.path("transitLegs"), route.path("routeInfo").path("transitLegs"),
                route.path("transitJourney").path("legs"), route.path("selectedItinerary").path("legs"),
                route.path("itinerary").path("legs"), route.path("legs"),
            ).firstOrNull { it.isArray && !it.isEmpty }
                ?: throw BusinessException(ErrorCode.INVALID_STATE, "상세 구간이 있는 경로를 다시 선택해 주세요.")
            if (rawLegs.size() > 64) throw BusinessException(ErrorCode.INVALID_INPUT, "경로 구간이 너무 많습니다.")
            val normalized = mapper.createArrayNode()
            rawLegs.forEach { raw ->
                if (!raw.isObject) throw BusinessException(ErrorCode.INVALID_STATE, "경로 구간 형식이 올바르지 않습니다.")
                val leg = raw.deepCopy<ObjectNode>()
                val kind = raw.path("kind").asText().ifBlank { raw.path("mode").asText() }.uppercase()
                if (kind !in setOf("WALK", "BUS", "SUBWAY")) {
                    throw BusinessException(ErrorCode.INVALID_STATE, "이 경로는 아직 길안내를 지원하지 않습니다.")
                }
                leg.put("kind", kind)
                normalized.add(leg)
            }
            val legs = describe(normalized)
            if (legs.none { it.kind != "WALK" }) throw BusinessException(ErrorCode.INVALID_STATE, "대중교통 구간이 필요합니다.")
            val json = mapper.writeValueAsString(route)
            if (json.toByteArray(Charsets.UTF_8).size > 1_048_576) throw BusinessException(ErrorCode.INVALID_INPUT, "저장된 경로가 너무 큽니다.")
            val identity = mapper.writeValueAsString(listOf(saved, plan.origin, plan.destination, plan.travelMode))
            return JourneyRouteSnapshot(json, mapper.writeValueAsString(normalized), OpaquePushIdentifier.fingerprint(identity),
                legs, SavedPlanOwner(plan.scheduleId, plan.memberId))
        }

        private fun withDestinationWalk(saved: JsonNode, destination: SchedulePlaceDto?, mapper: ObjectMapper): JsonNode {
            val container = listOf(saved, saved.path("routeInfo")).singleOrNull { it.path("transitLegs").isArray } ?: return saved
            val legs = container.path("transitLegs")
            if (container.path("provider").asText() != "odsay" || container.path("source").asText() != "api" ||
                legs.size() !in 2..30 || legs.size() % 2 != 0 || legs.last().path("kind").asText() != "SUBWAY" ||
                legs.withIndex().any { (index, leg) -> if (index % 2 == 0) leg.path("kind").asText() != "WALK"
                    else leg.path("kind").asText() !in setOf("SUBWAY", "BUS") }) return saved
            val start = legs.last().path("endCoord")
            val latitude = start.path("lat").takeIf { it.isNumber }?.doubleValue() ?: return saved
            val longitude = start.path("lng").takeIf { it.isNumber }?.doubleValue() ?: return saved
            val endLat = destination?.lat ?: return saved
            val endLng = destination.lng ?: return saved
            if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0 || endLat !in -90.0..90.0 ||
                endLng !in -180.0..180.0 || (latitude == endLat && longitude == endLng)) return saved
            // Project an unresolved walk for provider lookup without changing the stored route or its identity.
            val route = saved.deepCopy<ObjectNode>()
            val projected = if (container === saved) route else route.path("routeInfo")
            (projected.path("transitLegs") as ArrayNode).addObject().apply {
                put("kind", "WALK")
                set<JsonNode>("startCoord", start.deepCopy<JsonNode>())
                set<JsonNode>("endCoord", mapper.createObjectNode().put("lat", endLat).put("lng", endLng))
            }
            return route
        }

        fun describe(legs: JsonNode): List<JourneyLeg> = legs.map { leg ->
            val kind = leg.path("kind").asText()
            val stops = if (kind == "WALK") null else {
                leg.path("stationCount").takeIf { it.isIntegralNumber && it.asInt() >= 0 }?.asInt()
                    ?: leg.path("passStops").takeIf { it.isArray && it.size() > 1 }?.let { it.size() - 1 }
            }
            JourneyLeg(kind, stops, leg.text("startName"), leg.text("endName"), leg.text("lineName"))
        }

        private fun JsonNode.text(field: String): String? = path(field).takeIf { it.isTextual }?.asText()?.take(100)?.takeIf(String::isNotBlank)
    }
}
