package com.noLate.schedule.domain

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

data class ScheduleCategoryDto(
    val id: String? = null,
    val title: String? = null,
    val color: String? = null,
    /**
     * Optional visibility metadata. Older clients can ignore these fields and
     * older request payloads remain valid because both default to null.
     */
    val shared: Boolean? = null,
    val sharePermission: ScheduleSharePermission? = null,
)

data class SchedulePlaceDto(
    val name: String? = null,
    val address: String? = null,
    val lat: Double? = null,
    val lng: Double? = null,
)

enum class ScheduleDepartureParticipantRole {
    OWNER,
    SHARED,
}

data class ScheduleDepartureParticipantDto(
    val memberId: Long,
    val email: String? = null,
    val role: ScheduleDepartureParticipantRole,
    val departed: Boolean,
    val departedAt: String? = null,
)

data class ScheduleDto(
    val id: Long? = null,
    val ownerMemberId: Long? = null,
    val calendarId: Long? = null,
    val scheduleType: ScheduleType? = null,
    val calendarContentModeOverride: ScheduleShareContentMode? = null,
    /** Effective permission for the member receiving this response. */
    val sharePermission: ScheduleSharePermission? = null,
    /** 직접 공유와 캘린더 공유를 합산한 유효 콘텐츠 모드다. */
    val shareContentMode: ScheduleShareContentMode? = null,
    /** 참여자 간 경로와 출발 상태 공유 권한. 개인 경로 사용 권한과 별개다. */
    val travelCollaborationEnabled: Boolean? = null,
    val title: String,
    val startAt: String,
    val endAt: String? = null,
    val hasEndTime: Boolean? = null,
    val allDay: Boolean? = null,
    val travelMinutes: Int? = null,
    val departAt: String? = null,
    val departedAt: String? = null,
    val myDepartedAt: String? = null,
    val departureParticipants: List<ScheduleDepartureParticipantDto> = emptyList(),
    /** 현재 로그인 사용자의 전체 이동 계획. 다른 참가자의 계획은 별도 권한 API로 조회한다. */
    val myTravelPlan: ScheduleTravelPlanDto? = null,
    /** 현재 사용자 계획의 설정/갱신 필요 상태. */
    val travelPlanStatus: ScheduleTravelPlanStatus? = null,
    /** 오너 또는 EDITOR인지 나타내는 응답 전용 권한 힌트. */
    val canViewAllTravelPlans: Boolean? = null,
    /** 일정 상세에서 사용하는 참가자별 이동 계획 요약. */
    val travelPlanParticipants: List<ScheduleTravelPlanParticipantDto> = emptyList(),
    val travelMode: ScheduleTravelMode? = null,
    val origin: SchedulePlaceDto? = null,
    val destination: SchedulePlaceDto? = null,
    val locationName: String? = null,
    val category: ScheduleCategoryDto,
    val notes: String? = null,
    val routeSetupRequired: Boolean? = null,
    val route: JsonNode? = null,
    val notificationEnabled: Boolean? = null,
    val notificationLeadMinutes: Int? = null,
    val notificationIntervalMinutes: Int? = null,
    val alertMode: ScheduleAlertMode? = null,
    val updatedAt: String? = null,
    val startReminder: ScheduleStartReminderDto? = null,
    /** 서버가 계산한 본인의 경로 및 출발 알림 사용 권한. */
    val personalTravelEnabled: Boolean? = null,
    val canMoveSchedule: Boolean? = null,
) {

    /** All-day schedules can carry an exclusive end date without a clock time. */
    internal fun usesSuppliedEndAt(): Boolean =
        (hasEndTime ?: (endAt != null)) || (allDay == true && endAt != null)

    /**
     * ScheduleDto의 값을 Schedule Entity로 변환한다.
     *
     * memberId는 DTO에 없기 때문에 외부에서 주입받는다.
     */
    fun toEntity(memberId: Long): Schedule {
        val parsedStartAt = parseInstant(startAt)
        val parsedHasEndTime = hasEndTime ?: (endAt != null)

        val parsedEndAt = if (usesSuppliedEndAt()) {
            parseInstant(requireNotNull(endAt) { "endAt is required." })
        } else {
            parsedStartAt
        }

        val schedule = Schedule(
            id = id,
            memberId = memberId,
            calendarId = calendarId,
            scheduleType = scheduleType ?: inferScheduleType(),
            calendarContentModeOverride = calendarContentModeOverride,
            title = title,
            startAt = parsedStartAt,
            endAt = parsedEndAt,
            hasEndTime = parsedHasEndTime,
            allDay = allDay ?: false,
            notes = notes?.takeIf { it.isNotBlank() },
            routeSetupRequired = routeSetupRequired ?: false,
        )

        schedule.updateCategorySnapshot(
            categoryId = requireNotNull(category.id) { "category.id is required." },
            title = requireNotNull(category.title) { "category.title is required." },
            color = requireNotNull(category.color) { "category.color is required." },
        )

        schedule.updateRoute(
            travelMinutes = travelMinutes,
            departAt = departAt?.let { parseInstant(it) },
            departedAt = departedAt?.let { parseInstant(it) },
            travelMode = travelMode,
            locationName = locationName?.takeIf { it.isNotBlank() },
            originName = origin?.name?.takeIf { it.isNotBlank() },
            originAddress = origin?.address?.takeIf { it.isNotBlank() },
            originLat = origin?.lat,
            originLng = origin?.lng,
            destinationName = destination?.name?.takeIf { it.isNotBlank() },
            destinationAddress = destination?.address?.takeIf { it.isNotBlank() },
            destinationLat = destination?.lat,
            destinationLng = destination?.lng,
            routeJson = route?.toString(),
            notificationEnabled = notificationEnabled ?: false,
            notificationLeadMinutes = notificationLeadMinutes,
            notificationIntervalMinutes = notificationIntervalMinutes,
            alertMode = alertMode ?: ScheduleAlertMode.STANDARD,
        )

        return schedule
    }

    companion object {
        private val seoulZone: ZoneId = ZoneId.of("Asia/Seoul")

        fun fromEntity(
            schedule: Schedule,
            objectMapper: ObjectMapper,
            zoneId: ZoneId = seoulZone,
        ): ScheduleDto {
            val category = schedule.categorySnapshot
            val routeInfo = schedule.route

            return ScheduleDto(
                id = schedule.id,
                ownerMemberId = schedule.memberId,
                calendarId = schedule.calendarId,
                scheduleType = schedule.scheduleType,
                calendarContentModeOverride = schedule.calendarContentModeOverride,
                title = schedule.title,
                startAt = schedule.startAt.toString(),
                endAt = schedule.endAt.toString(),
                hasEndTime = schedule.hasEndTime,
                allDay = schedule.allDay,
                travelMinutes = routeInfo?.travelMinutes,
                departAt = routeInfo?.departAt?.toString(),
                departedAt = routeInfo?.departedAt?.toString(),
                travelMode = routeInfo?.travelMode,
                origin = routeInfo?.let {
                    toPlace(
                        name = it.originName,
                        address = it.originAddress,
                        lat = it.originLat,
                        lng = it.originLng,
                    )
                },
                destination = routeInfo?.let {
                    toPlace(
                        name = it.destinationName,
                        address = it.destinationAddress,
                        lat = it.destinationLat,
                        lng = it.destinationLng,
                    )
                },
                locationName = routeInfo?.locationName,
                category = ScheduleCategoryDto(
                    id = category?.categoryId,
                    title = category?.title,
                    color = category?.color,
                ),
                notes = schedule.notes,
                routeSetupRequired = schedule.routeSetupRequired,
                route = parseRoute(objectMapper, routeInfo?.routeJson),
                notificationEnabled = routeInfo?.notificationEnabled ?: false,
                notificationLeadMinutes = routeInfo?.notificationLeadMinutes,
                notificationIntervalMinutes = routeInfo?.notificationIntervalMinutes,
                alertMode = routeInfo?.alertMode ?: ScheduleAlertMode.STANDARD,
                updatedAt = (schedule.updateDt ?: schedule.updatedAt)
                    ?.atZone(zoneId)
                    ?.toInstant()
                    ?.toString(),
            )
        }

        private fun toPlace(
            name: String?,
            address: String?,
            lat: Double?,
            lng: Double?,
        ): SchedulePlaceDto? {
            if (name == null && address == null && lat == null && lng == null) {
                return null
            }

            return SchedulePlaceDto(
                name = name,
                address = address,
                lat = lat,
                lng = lng,
            )
        }

        private fun parseRoute(
            objectMapper: ObjectMapper,
            routeJson: String?,
        ): JsonNode? {
            if (routeJson.isNullOrBlank()) {
                return null
            }

            return objectMapper.readTree(routeJson)
        }

        private fun parseInstant(value: String): Instant {
            return runCatching { Instant.parse(value) }
                .recoverCatching { OffsetDateTime.parse(value).toInstant() }
                .recoverCatching { LocalDateTime.parse(value).atZone(seoulZone).toInstant() }
                .getOrElse {
                    throw IllegalArgumentException("날짜 형식이 올바르지 않습니다. value=$value")
                }
        }

        private fun ScheduleDto.inferScheduleType(): ScheduleType =
            if (
                destination != null || origin != null || route != null ||
                travelMinutes != null || departAt != null || routeSetupRequired == true
            ) {
                ScheduleType.ROUTE
            } else {
                ScheduleType.NORMAL
            }
    }
}
