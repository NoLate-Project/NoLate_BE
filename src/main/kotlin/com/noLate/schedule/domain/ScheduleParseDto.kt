package com.noLate.schedule.domain

/**
 * 출발지가 어떤 경로로 결정되었는지 프론트에 알려준다.
 */
enum class ScheduleOriginSource {
    /** 사용자가 입력한 원문에서 출발지를 찾았다. */
    TEXT,

    /** 사용자가 계정에 저장한 기본 주소(기본 출발지)를 사용했다. */
    FAVORITE_DEFAULT,

    /** 출발지를 찾지 못해 사용자가 직접 선택해야 한다. */
    REQUIRED,
}

/**
 * 최종 분석 결과에 규칙 파서와 AI가 어느 정도 관여했는지 나타낸다.
 */
enum class ScheduleParseSource {
    /** 규칙 파서만으로 필수 일정 정보를 찾았다. */
    RULE,

    /** 규칙 파서가 놓친 값을 AI가 신뢰도 기준 이상으로 보완했다. */
    AI_ASSISTED,

    /** AI를 사용할 수 없거나 결과가 불충분해 규칙 결과만 반환했다. */
    RULE_FALLBACK,
}

/**
 * 빠른 일정 결과를 사용자가 어느 정도 신뢰해도 되는지 나타내는 보수적인 등급이다.
 *
 * HIGH는 적용 가능한 핵심 필드의 보수적인 점수가 90% 이상일 때만 사용한다.
 * 원문에 언급되지 않은 선택 장소는 합산에서 제외한다. 점수는 실측 정확도와 다르다.
 * REVIEW는 누락, 충돌, 낮은 미디어 인식 신뢰도처럼 저장 전 확인이 필요한 결과다.
 */
enum class ScheduleParseConfidenceLevel {
    HIGH,
    MEDIUM,
    REVIEW,
}

data class ScheduleFieldConfidenceDto(
    val date: Double = 0.0,
    val time: Double = 0.0,
    val destination: Double = 0.0,
)

data class ScheduleParseConfidenceDto(
    /** 0.0~1.0 범위의 핵심 필드 가중 평균이다. */
    val overall: Double,
    val level: ScheduleParseConfidenceLevel,

    /** 사진 OCR 또는 음성 STT 엔진이 준 입력 인식 참고값이다. 텍스트 입력에는 null이다. */
    val recognition: Double? = null,
    val fields: ScheduleFieldConfidenceDto,

    /** 점수를 낮추거나 사용자 확인을 요구한 이유다. */
    val reasons: List<String> = emptyList(),
)

/** ABSENT is a normal result for optional fields, not an extraction failure. */
enum class ScheduleFieldStatus { CONFIRMED, ABSENT, NEEDS_REVIEW }
enum class ScheduleFieldSource { RULE, AI, DERIVED, NONE }

data class ScheduleFieldEvidenceDto(
    val status: ScheduleFieldStatus,
    val source: ScheduleFieldSource = ScheduleFieldSource.NONE,
    /** Exact source excerpts, returned only to the caller; never added to telemetry. */
    val evidence: List<String> = emptyList(),
    val reasonCodes: List<String> = emptyList(),
)

data class ScheduleParseFieldEvidenceDto(
    val title: ScheduleFieldEvidenceDto,
    val date: ScheduleFieldEvidenceDto,
    val time: ScheduleFieldEvidenceDto,
    val destination: ScheduleFieldEvidenceDto,
)

/**
 * 자유 형식 일정 텍스트를 저장 폼에 반영하기 위한 미리보기 DTO다.
 *
 * 이 DTO는 일정을 즉시 저장하지 않는다. 프론트가 분석 결과와 경고를 보여주고
 * 사용자가 수정한 뒤 기존 일정 생성 API로 제출할 수 있도록 구조화된 값만 반환한다.
 */
data class ScheduleParseDto(
    /** 원문에서 찾았거나 분석 중 구성한 일정 제목이다. */
    val title: String? = null,

    /** 공유·붙여넣기는 원문 전체, 그 외 입력은 예약자·작가 배정 등의 부가 정보다. */
    val notes: String? = null,

    /** 사용자가 확인하기 쉬운 서울 시간대 기준 날짜와 시간이다. */
    val date: String? = null,
    val time: String? = null,

    /** 일정 생성 payload에 바로 쓸 수 있는 UTC ISO 시각이다. */
    val startAt: String? = null,
    val endAt: String? = null,

    /**
     * [endAt]이 원문의 명시적인 종료 시각(예: `3시부터 5시까지`)에서 온 값인지 나타낸다.
     * false면 [endAt]은 미리보기에 필요한 기본 지속 시간으로 계산된 값이다.
     */
    val hasExplicitEndTime: Boolean = false,

    /** 원문에서 추출한 출발지와 출발지 결정 상태다. */
    val origin: SchedulePlaceDto? = null,
    val originSource: ScheduleOriginSource = ScheduleOriginSource.REQUIRED,
    val originRequired: Boolean = true,

    /** 원문 또는 AI 보완으로 결정된 목적지다. */
    val destination: SchedulePlaceDto? = null,

    /** 분석 경로와 AI 호출 여부를 화면에 설명하기 위한 진단 정보다. */
    val parseSource: ScheduleParseSource = ScheduleParseSource.RULE,
    val aiAttempted: Boolean = false,
    val needsReview: Boolean = false,

    /** 추정 또는 검토가 필요한 이유와 누락 필드 목록이다. */
    val warnings: List<String> = emptyList(),
    val missingFields: List<String> = emptyList(),

    /** 원본 인식률과 일정 필드 신뢰도를 구분한 사용자 표시용 진단 정보다. */
    val confidence: ScheduleParseConfidenceDto? = null,

    /** 원문을 저장하지 않는 품질 피드백 연결용 임의 UUID다. */
    val analysisId: String? = null,

    /** 신뢰도 산식이 바뀌었을 때 점수를 같은 기준끼리 비교하기 위한 버전이다. */
    val confidenceVersion: String? = null,

    /** 별도의 제목이나 일정 목적이 없어 시각·장소만 조합한 제목인지 나타낸다. */
    val titleDerivedFromTimeOrPlace: Boolean = false,

    /** Additive contract; older clients can keep using warnings/missingFields. */
    val fieldEvidence: ScheduleParseFieldEvidenceDto? = null,
)

enum class QuickScheduleClientPlatform {
    IOS,
    ANDROID,
    UNKNOWN,
}

enum class QuickScheduleFeedbackOutcome {
    PENDING,
    SAVED,
    CANCELLED,
}

enum class QuickScheduleVerificationSignal {
    UNTOUCHED,
    USER_CONFIRMED,
    USER_CORRECTED,
}

data class QuickScheduleParseFeedbackDto(
    val outcome: QuickScheduleFeedbackOutcome,
    val date: QuickScheduleVerificationSignal = QuickScheduleVerificationSignal.UNTOUCHED,
    val time: QuickScheduleVerificationSignal = QuickScheduleVerificationSignal.UNTOUCHED,
    val destination: QuickScheduleVerificationSignal = QuickScheduleVerificationSignal.UNTOUCHED,
    val globalConfirmed: Boolean = false,
)
