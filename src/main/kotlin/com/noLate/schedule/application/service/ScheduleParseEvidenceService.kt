package com.noLate.schedule.application.service

import com.noLate.schedule.domain.*

/** One field policy for rule-only and AI-assisted results. No persistence or network calls. */
internal class ScheduleParseEvidenceService(private val rules: ScheduleTextParserService) {
    fun analyze(result: ScheduleParseDto, rule: ScheduleParseDto, text: String, type: ScheduleParseInputType): ScheduleParseFieldEvidenceDto {
        val corrected = rules.correctedFields(text)
        fun temporal(field: String, value: String?, ruleValue: String?): ScheduleFieldEvidenceDto {
            val evidence = rules.sourceEvidence(text, type, field)
            val relevantWarning = result.warnings.any { warning ->
                if (field == "date") {
                    listOf("날짜", "요일", "연도가 없어").any { it in warning } && "정정 표현" !in warning
                } else {
                    listOf("시간", "시각", "오전", "오후").any { it in warning } && "정정 표현" !in warning
                }
            }
            val reasons = buildList {
                if (value == null) add(if (evidence.isEmpty()) "MISSING_REQUIRED" else "UNRESOLVED_VALUE")
                if (relevantWarning) add("AMBIGUOUS_OR_INFERRED")
                if (field in corrected) add("SELF_CORRECTION")
                if (value != null && evidence.isEmpty()) add("NO_SOURCE_EVIDENCE")
                if (value != null && value != ruleValue) add("AI_EXTRACTED")
            }
            return ScheduleFieldEvidenceDto(
                status = if (value == null && evidence.isEmpty()) ScheduleFieldStatus.ABSENT else if (reasons.isNotEmpty()) ScheduleFieldStatus.NEEDS_REVIEW else ScheduleFieldStatus.CONFIRMED,
                source = if (value == null) ScheduleFieldSource.NONE else if (value == ruleValue) ScheduleFieldSource.RULE else ScheduleFieldSource.AI,
                evidence = evidence,
                reasonCodes = reasons,
            )
        }
        val place = result.destination?.name ?: result.destination?.address
        val placeEvidence = excerpt(text, place)
        val unresolvedPlace = Regex("""(?:장소|도착지|목적지|주소)\s*[:：]|\S+에서|(?:그|저|이)\s*(?:카페|식당|곳)|거기|어딘가""").containsMatchIn(text)
        val vaguePlaceInSource = Regex("""(?:^|\s)(?:그|저|이)\s+(?:카페|식당|곳)|거기|어딘가""").containsMatchIn(text)
        val ambiguousPlace = vaguePlaceInSource || place?.let { Regex("""^(?:그|저|이)\s*(?:카페|식당|곳)|거기|어딘가""").containsMatchIn(it) } == true ||
            result.warnings.any { "정정 표현" !in it && ("장소" in it || "목적지" in it) }
        val missingVenueName = result.destination?.name.isNullOrBlank() &&
            Regex("""(?:예식장[^\n:：]*|웨딩홀[^\n:：]*|행사장소)\s*[:：]\s*\S+""").containsMatchIn(text)
        val destination = ScheduleFieldEvidenceDto(
            status = when {
                place == null && !unresolvedPlace && !missingVenueName -> ScheduleFieldStatus.ABSENT
                place == null || ambiguousPlace || missingVenueName || placeEvidence.isEmpty() -> ScheduleFieldStatus.NEEDS_REVIEW
                else -> ScheduleFieldStatus.CONFIRMED
            },
            source = when {
                place == null -> ScheduleFieldSource.NONE
                result.destination == rule.destination -> ScheduleFieldSource.RULE
                else -> ScheduleFieldSource.AI
            },
            evidence = placeEvidence,
            reasonCodes = when {
                place == null && !unresolvedPlace && !missingVenueName -> listOf("NOT_MENTIONED")
                missingVenueName -> listOf("MISSING_PLACE_NAME")
                place == null || ambiguousPlace -> listOf("UNRESOLVED_PLACE")
                placeEvidence.isEmpty() -> listOf("NO_SOURCE_EVIDENCE")
                else -> emptyList()
            },
        )
        val titleEvidence = excerpt(text, result.title)
        return ScheduleParseFieldEvidenceDto(
            title = ScheduleFieldEvidenceDto(
                status = if (result.title == null) ScheduleFieldStatus.ABSENT else if (result.titleDerivedFromTimeOrPlace || titleEvidence.isEmpty()) ScheduleFieldStatus.NEEDS_REVIEW else ScheduleFieldStatus.CONFIRMED,
                source = when {
                    result.title == null -> ScheduleFieldSource.NONE
                    result.titleDerivedFromTimeOrPlace || titleEvidence.isEmpty() -> ScheduleFieldSource.DERIVED
                    result.title == rule.title -> ScheduleFieldSource.RULE
                    else -> ScheduleFieldSource.AI
                },
                evidence = titleEvidence,
                reasonCodes = if (result.titleDerivedFromTimeOrPlace || titleEvidence.isEmpty()) listOf("GENERATED_TITLE") else emptyList(),
            ),
            date = temporal("date", result.date, rule.date),
            time = temporal("time", result.time, rule.time),
            destination = destination,
        )
    }

    /** Whitespace-tolerant match; returned bytes still come from the original source. */
    fun excerpt(text: String, value: String?): List<String> {
        if (value.isNullOrBlank()) return emptyList()
        val pattern = value.filterNot(Char::isWhitespace).map { Regex.escape(it.toString()) }.joinToString("\\s*")
        return Regex(pattern, RegexOption.IGNORE_CASE).find(text)?.value?.let(::listOf) ?: emptyList()
    }
}
