package com.noLate.schedule.domain

/** 두 모드 모두 내 경로와 알림을 사용할 수 있다. 이동 정보의 참여자 간 공개 범위만 다르다. */
enum class ScheduleShareContentMode {
    SCHEDULE_ONLY,
    SCHEDULE_AND_TRAVEL;

    companion object {
        /** 직접 공유와 캘린더 공유가 겹치면 사용자가 잃는 기능이 없도록 더 넓은 모드를 택한다. */
        fun widest(
            first: ScheduleShareContentMode?,
            second: ScheduleShareContentMode?,
        ): ScheduleShareContentMode? = when {
            first == SCHEDULE_AND_TRAVEL || second == SCHEDULE_AND_TRAVEL -> SCHEDULE_AND_TRAVEL
            first == SCHEDULE_ONLY || second == SCHEDULE_ONLY -> SCHEDULE_ONLY
            else -> null
        }
    }
}

enum class ScheduleType {
    NORMAL,
    ROUTE,
}
