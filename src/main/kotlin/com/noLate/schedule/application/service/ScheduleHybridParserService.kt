package com.noLate.schedule.application.service

import com.noLate.schedule.application.ScheduleAiParseResult
import com.noLate.schedule.application.ScheduleAiParser
import com.noLate.schedule.domain.ScheduleParseDto
import com.noLate.schedule.domain.ScheduleFieldStatus
import com.noLate.schedule.domain.ScheduleFieldConfidenceDto
import com.noLate.schedule.domain.ScheduleParseConfidenceDto
import com.noLate.schedule.domain.ScheduleParseConfidenceLevel
import com.noLate.schedule.domain.ScheduleParseInputType
import com.noLate.schedule.domain.ScheduleParseSource
import com.noLate.schedule.domain.SchedulePlaceDto
import com.noLate.schedule.domain.ScheduleRecognitionAlternative
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 빠르고 예측 가능한 규칙 파싱을 중심으로 처리하고, 필요한 경우에만 AI를 호출한다.
 *
 * 모든 입력과 음성 후보를 규칙으로 먼저 분석한다. 실제로 해석하지 못한 원문 항목만
 * AI 보완 대상으로 삼으며, 정보 부재·명시적 정정·사용자 확인을 모델 호출과 구분한다.
 */
@Service
class ScheduleHybridParserService(
    private val ruleParser: ScheduleTextParserService,
    private val aiParser: ScheduleAiParser,
) {
    private val evidenceService = ScheduleParseEvidenceService(ruleParser)
    private val seoulZone = ZoneId.of("Asia/Seoul")
    private val aiConfidenceThreshold = 0.65
    private val mediaRecognitionReviewThreshold = 0.78
    private val transcriptCorrectionConfidenceThreshold = 0.85

    /**
     * 저장하지 않고 분석 결과만 반환한다.
     *
     * 규칙 결과는 AI보다 우선하며, AI는 비어 있는 필드 중 신뢰도 기준을 통과한 값만 채운다.
     */
    fun parse(
        text: String?,
        referenceDate: String?,
        defaultDurationMinutes: Int?,
    ): ScheduleParseDto = parse(
        text = text,
        inputType = ScheduleParseInputType.TEXT,
        referenceDate = referenceDate,
        defaultDurationMinutes = defaultDurationMinutes,
    )

    fun parse(
        text: String?,
        inputType: ScheduleParseInputType,
        referenceDate: String?,
        defaultDurationMinutes: Int?,
        recognitionConfidence: Double? = null,
        recognitionAlternatives: List<ScheduleRecognitionAlternative> = emptyList(),
    ): ScheduleParseDto {
        val normalizedReferenceDate = referenceDate?.takeIf { it.isNotBlank() }
            ?: LocalDate.now(seoulZone).toString()
        // Validate and parse the primary text before any model call, including STT selection.
        val primaryRuleResult = ruleParser.parse(text, inputType, referenceDate, defaultDurationMinutes)
        val transcriptResolution = resolveVoiceTranscript(
            text = text,
            inputType = inputType,
            recognitionConfidence = recognitionConfidence,
            recognitionAlternatives = recognitionAlternatives,
            referenceDate = normalizedReferenceDate,
            primaryRuleResult = primaryRuleResult,
            defaultDurationMinutes = defaultDurationMinutes,
        )
        val effectiveText = transcriptResolution.text
        val ruleResult = if (effectiveText == text) primaryRuleResult else
            ruleParser.parse(effectiveText, inputType, referenceDate, defaultDurationMinutes)
        val normalizedRecognitionConfidence = transcriptResolution.recognitionConfidence
        val mediaRecognitionNeedsReview = inputType in setOf(
            ScheduleParseInputType.IMAGE_OCR,
            ScheduleParseInputType.VOICE_TRANSCRIPT,
        ) && normalizedRecognitionConfidence != null &&
            normalizedRecognitionConfidence < mediaRecognitionReviewThreshold
        val mediaRecognitionWarning = if (mediaRecognitionNeedsReview) {
            "사진·음성 인식 신뢰도가 낮아 원문 확인이 필요합니다."
        } else {
            null
        }

        val fallbackFields = aiFallbackFields(ruleResult, effectiveText.orEmpty(), inputType)
        if (fallbackFields.isEmpty()) {
            val warnings = (
                ruleResult.warnings +
                    listOfNotNull(transcriptResolution.warning, mediaRecognitionWarning)
                ).distinct()
            return ruleResult.copy(
                parseSource = if (transcriptResolution.applied) {
                    ScheduleParseSource.AI_ASSISTED
                } else {
                    ScheduleParseSource.RULE
                },
                aiAttempted = transcriptResolution.attempted,
                // 필수 필드가 모두 있어도 복수 후보나 정정 표현이 있다면 자동 확정하지 않는다.
                needsReview = ruleResult.date == null || ruleResult.time == null ||
                    mediaRecognitionNeedsReview || hasBlockingReviewWarning(warnings) ||
                    hasInferredMeridiemWarning(warnings) ||
                    transcriptResolution.applied,
                warnings = warnings,
            ).withFieldEvidence(ruleResult, effectiveText.orEmpty(), inputType).withConfidence(
                rule = ruleResult,
                inputType = inputType,
                recognitionConfidence = normalizedRecognitionConfidence,
            )
        }

        // 외부 서비스에는 연락처와 이메일을 제거한 텍스트만 전달한다.
        val normalizedText = effectiveText?.trim().orEmpty()
        val outcome = aiParser.parse(maskPersonalInformation(normalizedText), normalizedReferenceDate)
        val merged = outcome.result?.let {
            var contextualAiResult = normalizeAiTimeForContext(
                normalizeAiLocationRoles(it, normalizedText).onlyFields(fallbackFields),
                normalizedText,
            )
            // 시각이 없더라도 제목·장소는 보완한다. 모델이 없는 시각을 만들지는 못한다.
            if (inputType == ScheduleParseInputType.VOICE_TRANSCRIPT && !ruleParser.hasWrittenClock(normalizedText)) {
                contextualAiResult = contextualAiResult.copy(time = null, timeConfidence = 0.0)
            }
            merge(ruleResult, contextualAiResult, normalizedText, inputType, normalizedReferenceDate, defaultDurationMinutes ?: 60)
        } ?: ruleResult
        val aiFieldApplied = outcome.result != null && hasAiContribution(ruleResult, merged)
        val aiApplied = transcriptResolution.applied || aiFieldApplied
        val missingFields = calculateMissingFields(merged)
        val lowConfidenceWarning = if (outcome.result != null && !aiFieldApplied) {
            "AI 분석 결과의 신뢰도가 낮아 규칙 분석 결과만 반환했습니다."
        } else {
            null
        }
        val ambiguousAiMeridiemWarning = if (ruleResult.time == null || merged.time != ruleResult.time) buildAmbiguousAiMeridiemWarning(
            sourceText = normalizedText,
            parsedTime = merged.time,
            existingWarnings = merged.warnings,
        ) else null
        val warnings = (
            merged.warnings +
                listOfNotNull(
                    outcome.warning,
                    lowConfidenceWarning,
                    ambiguousAiMeridiemWarning,
                    mediaRecognitionWarning,
                    transcriptResolution.warning,
                )
            ).distinct()

        // 날짜·시간 누락과 후보 충돌은 검토 대상이다. 언급되지 않은 선택 장소는 오류가 아니다.
        return merged.copy(
            parseSource = if (aiApplied) {
                ScheduleParseSource.AI_ASSISTED
            } else {
                ScheduleParseSource.RULE_FALLBACK
            },
            aiAttempted = transcriptResolution.attempted || outcome.attempted,
            needsReview = missingFields.any { it in setOf("date", "time") } ||
                hasBlockingReviewWarning(warnings) ||
                hasInferredMeridiemWarning(warnings) ||
                mediaRecognitionNeedsReview ||
                transcriptResolution.applied,
            warnings = warnings,
            missingFields = missingFields,
        ).withFieldEvidence(ruleResult, normalizedText, inputType).withConfidence(
            rule = ruleResult,
            ai = outcome.result,
            inputType = inputType,
            recognitionConfidence = normalizedRecognitionConfidence,
        )
    }

    /**
     * 모델의 자기평가를 그대로 "정확도"로 노출하지 않고, 코드가 확인할 수 있는 근거만으로
     * 보수적인 필드 점수를 만든다. 미디어 입력은 OCR/STT 신뢰도가 전체 추출의 상한이며,
     * 신뢰도 자체가 없는 경우에는 자동 고신뢰 결과를 만들지 않는다.
     */
    private fun ScheduleParseDto.withConfidence(
        rule: ScheduleParseDto,
        inputType: ScheduleParseInputType,
        recognitionConfidence: Double?,
        ai: ScheduleAiParseResult? = null,
    ): ScheduleParseDto {
        val normalizedRecognition = normalizeRecognitionConfidence(recognitionConfidence)
        val recognitionCeiling = when {
            normalizedRecognition != null -> normalizedRecognition
            // 사진은 사용자가 OCR 문장을 직접 듣고 확인하는 단계가 없으므로 점수 미제공도 보수적으로 본다.
            inputType == ScheduleParseInputType.IMAGE_OCR -> UNKNOWN_MEDIA_CONFIDENCE
            // 음성 문장은 녹음 직후 화면에서 확인·수정된 텍스트다. STT가 점수를 제공하지 않았다는
            // 이유만으로 결정적 날짜·시간·장소 파싱까지 0~70%로 낮추지 않는다.
            else -> 1.0
        }

        fun score(
            value: String?,
            ruleValue: String?,
            aiConfidence: Double,
            baseRuleConfidence: Double,
            warningPenalty: Double = 1.0,
        ): Double {
            if (value.isNullOrBlank()) return 0.0
            val evidenceConfidence = if (!ruleValue.isNullOrBlank()) {
                baseRuleConfidence * warningPenalty
            } else {
                // LLM confidence is not calibrated against NoLate corrections yet. Keep it below
                // HIGH until production feedback proves that the band is statistically reliable.
                aiConfidence.takeIf { it.isFinite() }
                    ?.coerceIn(0.0, MAX_UNCALIBRATED_AI_CONFIDENCE)
                    ?: 0.0
            }
            return minOf(evidenceConfidence, recognitionCeiling).coerceIn(0.0, 1.0)
        }

        val datePenalty = when {
            warnings.any { "요일이 실제 날짜와 다릅니다" in it || "날짜 후보" in it } -> 0.55
            warnings.any { "연도가 없어" in it } -> 0.85
            fieldEvidence?.date?.reasonCodes?.contains("SELF_CORRECTION") == true -> 0.72
            else -> 1.0
        }
        val timePenalty = when {
            warnings.any { "오전·오후가 없어" in it || "오전/오후" in it } -> 0.60
            warnings.any { "시간 후보" in it } -> 0.55
            fieldEvidence?.time?.reasonCodes?.contains("SELF_CORRECTION") == true -> 0.72
            else -> 1.0
        }
        val destinationPenalty = when {
            warnings.any { "목적지" in it || "장소" in it } -> 0.65
            else -> 1.0
        }
        val fields = ScheduleFieldConfidenceDto(
            date = score(date, rule.date, ai?.dateConfidence ?: 0.0, 0.98, datePenalty),
            time = score(time, rule.time, ai?.timeConfidence ?: 0.0, 0.98, timePenalty),
            destination = score(
                destination?.name ?: destination?.address,
                rule.destination?.name ?: rule.destination?.address,
                ai?.destinationConfidence ?: 0.0,
                0.94,
                destinationPenalty,
            ),
        )
        val confidenceRequiresReview = needsReview || (
            inputType == ScheduleParseInputType.IMAGE_OCR && normalizedRecognition == null
        )
        val optionalPlaceAbsent = fieldEvidence?.destination?.status == ScheduleFieldStatus.ABSENT
        var overall = fields.date * DATE_CONFIDENCE_WEIGHT +
            fields.time * TIME_CONFIDENCE_WEIGHT +
            fields.destination * DESTINATION_CONFIDENCE_WEIGHT
        if (optionalPlaceAbsent) overall /= DATE_CONFIDENCE_WEIGHT + TIME_CONFIDENCE_WEIGHT
        if (confidenceRequiresReview) overall = minOf(overall, REVIEW_CONFIDENCE_CEILING)
        if (parseSource == ScheduleParseSource.AI_ASSISTED) {
            overall = minOf(overall, MAX_UNCALIBRATED_AI_CONFIDENCE)
        }
        overall = roundConfidence(overall)

        val everyCriticalFieldIsHigh = fields.date >= HIGH_CONFIDENCE_THRESHOLD &&
            fields.time >= HIGH_CONFIDENCE_THRESHOLD &&
            (optionalPlaceAbsent || fields.destination >= HIGH_CONFIDENCE_THRESHOLD)
        val level = when {
            confidenceRequiresReview || overall < MEDIUM_CONFIDENCE_THRESHOLD ->
                ScheduleParseConfidenceLevel.REVIEW
            overall >= HIGH_CONFIDENCE_THRESHOLD && everyCriticalFieldIsHigh ->
                ScheduleParseConfidenceLevel.HIGH
            else -> ScheduleParseConfidenceLevel.MEDIUM
        }
        val reasons = buildList {
            if (inputType == ScheduleParseInputType.IMAGE_OCR && normalizedRecognition == null) {
                add("사진 인식 신뢰도를 측정할 수 없어 원문 확인이 필요합니다.")
            }
            addAll(warnings)
            missingFields.forEach { field ->
                add(
                    when (field) {
                        "date" -> "날짜가 확인되지 않았습니다."
                        "time" -> "시간이 확인되지 않았습니다."
                        "destination" -> "목적지가 확인되지 않았습니다."
                        "origin" -> "출발지가 확인되지 않았습니다."
                        else -> "$field 항목이 확인되지 않았습니다."
                    },
                )
            }
            if (level != ScheduleParseConfidenceLevel.HIGH) {
                add("신뢰도가 90% 미만인 날짜·시간·장소를 확인해 주세요.")
            }
        }.distinct()

        return copy(
            needsReview = needsReview || level != ScheduleParseConfidenceLevel.HIGH,
            confidence = ScheduleParseConfidenceDto(
                overall = overall,
                level = level,
                recognition = normalizedRecognition?.let(::roundConfidence),
                fields = fields.copy(
                    date = roundConfidence(fields.date),
                    time = roundConfidence(fields.time),
                    destination = roundConfidence(fields.destination),
                ),
                reasons = reasons,
            ),
        )
    }

    private fun roundConfidence(value: Double): Double =
        kotlin.math.round(value.coerceIn(0.0, 1.0) * 100.0) / 100.0

    /**
     * 규칙 분석 이후 개선 가능한 음성 후보가 있거나 인식 신뢰도가 낮을 때만 AI가 선택한다.
     *
     * 모델에는 개인정보를 마스킹한 후보를 전달하고, 응답은 후보 인덱스로만 받는다. 선택된
     * 인덱스는 서버가 보관한 원본 후보에 다시 매핑하므로 AI가 후보에 없던 날짜·시간·장소를
     * 만들거나 여러 후보를 합칠 수 없다. 결과가 불확실하거나 범위를 벗어나면 원문을 유지한다.
     */
    private fun resolveVoiceTranscript(
        text: String?,
        inputType: ScheduleParseInputType,
        recognitionConfidence: Double?,
        recognitionAlternatives: List<ScheduleRecognitionAlternative>,
        referenceDate: String,
        primaryRuleResult: ScheduleParseDto,
        defaultDurationMinutes: Int?,
    ): VoiceTranscriptResolution {
        if (
            inputType != ScheduleParseInputType.VOICE_TRANSCRIPT ||
            recognitionAlternatives.isEmpty()
        ) {
            return VoiceTranscriptResolution(
                text = text,
                recognitionConfidence = normalizeRecognitionConfidence(recognitionConfidence),
            )
        }

        val originalText = text?.trim().orEmpty()
        if (originalText.isBlank()) {
            return VoiceTranscriptResolution(
                text = text,
                recognitionConfidence = normalizeRecognitionConfidence(recognitionConfidence),
            )
        }

        val candidates = buildList {
            add(
                ScheduleRecognitionAlternative(
                    text = originalText,
                    confidence = normalizeRecognitionConfidence(recognitionConfidence),
                ),
            )
            recognitionAlternatives
                .asSequence()
                .take(MAX_RECOGNITION_ALTERNATIVES)
                .mapNotNull(::normalizeRecognitionAlternative)
                .forEach(::add)
        }.distinctBy { it.text }
        if (candidates.size < 2) {
            return VoiceTranscriptResolution(
                text = text,
                recognitionConfidence = candidates.firstOrNull()?.confidence,
            )
        }

        val lowRecognition = normalizeRecognitionConfidence(recognitionConfidence)?.let { it < mediaRecognitionReviewThreshold } == true
        val mayRepairMissingField = candidates.drop(1).any { candidate ->
            val parsed = runCatching { ruleParser.parse(candidate.text, inputType, referenceDate, defaultDurationMinutes) }.getOrNull()
            parsed != null && (
                primaryRuleResult.date == null && parsed.date != null ||
                primaryRuleResult.time == null && parsed.time != null ||
                primaryRuleResult.destination == null && parsed.destination != null ||
                primaryRuleResult.titleDerivedFromTimeOrPlace && !parsed.titleDerivedFromTimeOrPlace
            )
        }
        if (!lowRecognition && !mayRepairMissingField && aiFallbackFields(primaryRuleResult, originalText, inputType).isEmpty()) {
            return VoiceTranscriptResolution(text = text, recognitionConfidence = candidates.first().confidence)
        }

        val maskedCandidates = candidates.map { candidate ->
            candidate.copy(text = maskPersonalInformation(candidate.text))
        }
        val outcome = aiParser.correctTranscript(maskedCandidates, referenceDate)
        val selectedIndex = outcome.result
            ?.takeIf {
                it.confidence.isFinite() &&
                    it.confidence >= transcriptCorrectionConfidenceThreshold
            }
            ?.selectedIndex
            ?.takeIf { it in candidates.indices }
        if (selectedIndex == null) {
            val warning = outcome.warning ?: if (outcome.attempted && outcome.result != null) {
                "음성 후보 보정 결과가 불확실해 첫 번째 인식 결과를 사용했습니다."
            } else {
                null
            }
            return VoiceTranscriptResolution(
                text = text,
                recognitionConfidence = candidates.first().confidence,
                attempted = outcome.attempted,
                warning = warning,
            )
        }
        if (selectedIndex == 0) {
            return VoiceTranscriptResolution(
                text = text,
                recognitionConfidence = candidates.first().confidence,
                attempted = outcome.attempted,
                warning = outcome.warning,
            )
        }

        return VoiceTranscriptResolution(
            text = candidates[selectedIndex].text,
            recognitionConfidence = candidates[selectedIndex].confidence,
            attempted = outcome.attempted,
            applied = true,
            warning = "AI가 다른 음성 인식 후보를 선택했습니다. 날짜·시간·장소를 확인해 주세요.",
        )
    }

    private fun normalizeRecognitionAlternative(
        alternative: ScheduleRecognitionAlternative,
    ): ScheduleRecognitionAlternative? {
        val normalizedText = alternative.text.trim().takeIf { it.isNotBlank() } ?: return null
        return ScheduleRecognitionAlternative(
            text = normalizedText,
            confidence = normalizeRecognitionConfidence(alternative.confidence),
        )
    }

    private fun normalizeRecognitionConfidence(value: Double?): Double? =
        value
            // Apple/Android 음성 API의 0 또는 음수는 실제 정확도 0%가 아니라 점수 미제공 값이다.
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.coerceIn(0.0, 1.0)

    private data class VoiceTranscriptResolution(
        val text: String?,
        val recognitionConfidence: Double? = null,
        val attempted: Boolean = false,
        val applied: Boolean = false,
        val warning: String? = null,
    )

    private enum class AiFallbackField { TITLE, DATE, TIME, ORIGIN, DESTINATION }

    /** Missing information is a user-input problem; only an unparsed source mention needs AI. */
    private fun aiFallbackFields(result: ScheduleParseDto, text: String, type: ScheduleParseInputType): Set<AiFallbackField> {
        val fields = evidenceService.analyze(result, result, text, type)
        // Field keys such as 행사지역 end in 역 but are not station names.
        val placeSource = text.lineSequence().joinToString("\n") { line ->
            val separator = line.indexOfAny(charArrayOf(':', '：'))
            if (separator in 1..36 && Regex("""제목|날짜|년도|요일|일시|시간|지역|장소|주소|출발지|도착지|목적지|예식장|웨딩홀|전화|이메일|성함|촬영종류""")
                    .containsMatchIn(line.take(separator))) line.drop(separator + 1) else line
        }
        val placeTokens = placeSource.split(Regex("""\s+""")).map { it.trim(':', '：', ',', '.') }.filter(ruleParser::hasNaturalPlaceEvidence)
        val writtenPlaceToken = placeTokens.isNotEmpty()
        val region = result.destination?.address.orEmpty().replace(" ", "")
        val writtenNameBeyondRegion = placeTokens.any { it.isNotBlank() && !region.contains(it.replace(" ", "")) }
        val vaguePlace = Regex("""(?:^|\s)(?:그|저|이)\s+(?:카페|식당|곳)|거기|어딘가""").containsMatchIn(text)
        return buildSet {
            if ((result.title == null || result.titleDerivedFromTimeOrPlace) && ruleParser.hasUnparsedActivity(text, type, result)) add(AiFallbackField.TITLE)
            if (result.date == null && fields.date.evidence.isNotEmpty()) add(AiFallbackField.DATE)
            if (result.time == null && fields.time.evidence.isNotEmpty()) add(AiFallbackField.TIME)
            if (!vaguePlace && (result.destination == null && (fields.destination.status == ScheduleFieldStatus.NEEDS_REVIEW || writtenPlaceToken) ||
                    result.destination != null && (isSuspiciousRuleDestination(result.destination) ||
                        result.destination.name.isNullOrBlank() && writtenNameBeyondRegion))) add(AiFallbackField.DESTINATION)
            if (result.origin == null && hasExplicitRouteOrOrigin(text)) add(AiFallbackField.ORIGIN)
        }
    }

    private fun ScheduleAiParseResult.onlyFields(fields: Set<AiFallbackField>): ScheduleAiParseResult = copy(
        title = title.takeIf { AiFallbackField.TITLE in fields },
        titleEvidence = titleEvidence.takeIf { AiFallbackField.TITLE in fields },
        summary = summary.takeIf { AiFallbackField.TITLE in fields },
        date = date.takeIf { AiFallbackField.DATE in fields },
        dateEvidence = dateEvidence.takeIf { AiFallbackField.DATE in fields },
        time = time.takeIf { AiFallbackField.TIME in fields },
        timeEvidence = timeEvidence.takeIf { AiFallbackField.TIME in fields },
        originName = originName.takeIf { AiFallbackField.ORIGIN in fields },
        originAddress = originAddress.takeIf { AiFallbackField.ORIGIN in fields },
        originEvidence = originEvidence.takeIf { AiFallbackField.ORIGIN in fields },
        destinationName = destinationName.takeIf { AiFallbackField.DESTINATION in fields },
        destinationAddress = destinationAddress.takeIf { AiFallbackField.DESTINATION in fields },
        destinationEvidence = destinationEvidence.takeIf { AiFallbackField.DESTINATION in fields },
    )

    private fun ScheduleParseDto.withFieldEvidence(rule: ScheduleParseDto, text: String, type: ScheduleParseInputType): ScheduleParseDto {
        val fields = evidenceService.analyze(this, rule, text, type)
        return copy(
            fieldEvidence = fields,
            missingFields = missingFields.filterNot { it == "destination" && fields.destination.status == ScheduleFieldStatus.ABSENT },
            needsReview = needsReview || listOf(fields.date, fields.time, fields.destination).any { it.status == ScheduleFieldStatus.NEEDS_REVIEW },
        )
    }

    /**
     * 일반적인 추정 경고와 달리 OCR 충돌은 잘못된 날짜를 조용히 저장할 수 있는 차단 사유다.
     * 문구 판별을 한곳에 모아 규칙 단독 결과와 AI 병합 결과가 같은 검토 정책을 사용하게 한다.
     */
    private fun hasBlockingReviewWarning(warnings: List<String>): Boolean =
        warnings.any { warning -> "확인이 필요" in warning }

    /** 오전·오후가 생략된 시각은 문맥으로 보정했더라도 저장 전에 사용자가 확인해야 한다. */
    private fun hasInferredMeridiemWarning(warnings: List<String>): Boolean =
        warnings.any { warning -> "오전·오후가 없어" in warning }

    private fun hasAiContribution(rule: ScheduleParseDto, merged: ScheduleParseDto): Boolean =
        rule.date != merged.date ||
            rule.time != merged.time ||
            rule.origin != merged.origin ||
            rule.destination != merged.destination ||
            rule.notes != merged.notes || rule.title != merged.title

    /**
     * 한국어의 `장소에서 약속`은 이동 출발지가 아니라 행사가 열리는 장소를 뜻하는 경우가 많다.
     * Groq가 한 장소만 있는 문장을 origin으로 반환했더라도 화살표, `출발`, `A에서 B까지` 같은
     * 실제 이동 근거가 없다면 그 장소를 destination으로 옮긴다. 명시적인 경로가 있는 문장은
     * 기존 역할을 보존해 출발지와 도착지가 뒤바뀌지 않도록 한다.
     */
    private fun normalizeAiLocationRoles(
        ai: ScheduleAiParseResult,
        sourceText: String,
    ): ScheduleAiParseResult {
        val hasOrigin = !ai.originName.isNullOrBlank() || !ai.originAddress.isNullOrBlank()
        val hasDestination = !ai.destinationName.isNullOrBlank() || !ai.destinationAddress.isNullOrBlank()
        if (!hasOrigin || hasDestination || hasExplicitRouteOrOrigin(sourceText)) return ai

        return ai.copy(
            originName = null,
            originAddress = null,
            originConfidence = 0.0,
            destinationName = ai.originName,
            destinationAddress = ai.originAddress,
            destinationConfidence = ai.originConfidence,
            destinationEvidence = ai.originEvidence,
            originEvidence = null,
        )
    }

    private fun hasExplicitRouteOrOrigin(text: String): Boolean =
        Regex("""(?:->|=>|→|➜|➡|출발지?|도착지?|.+에서\s+.+까지)""").containsMatchIn(text)

    /**
     * 모델이 `술약속`의 정정된 `8시`를 08:00으로 반환해도, 명시적인 오전 표현이 없고
     * 저녁 목적어가 있는 경우에는 규칙 파서와 동일하게 20:00으로 맞춘다. 숫자만 있다는
     * 이유로 모든 시간을 오후로 바꾸지 않고, 저녁 문맥과 1~11시가 함께 있을 때만 적용한다.
     */
    private fun normalizeAiTimeForContext(
        ai: ScheduleAiParseResult,
        sourceText: String,
    ): ScheduleAiParseResult {
        val parsedTime = ai.time?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: return ai
        if (parsedTime.hour !in 1..11) return ai

        val compactText = sourceText.replace(Regex("""\s+"""), "")
        val hasEveningContext = listOf(
            "저녁",
            "술",
            "술약속",
            "술자리",
            "회식",
            "데이트",
            "퇴근후",
            "한잔",
        ).any { it in compactText }
        val hasExplicitMorning = Regex(
            """(?:오전|아침|새벽)\s*(?:\d{1,2}|열두|열한|일곱|여덟|다섯|여섯|아홉|하나|둘|셋|넷|한|두|세|네|열)\s*시""",
        )
            .containsMatchIn(sourceText)
        if (!hasEveningContext || hasExplicitMorning) return ai

        return ai.copy(time = parsedTime.plusHours(12).toString())
    }

    /**
     * 규칙 파서가 확정한 값은 유지하고 AI는 누락된 값만 보완한다.
     *
     * 낮은 신뢰도의 추론이 사용자의 명시적 입력을 덮어쓰지 않게 하는 핵심 경계다.
     */
    private fun merge(
        rule: ScheduleParseDto,
        ai: ScheduleAiParseResult,
        sourceText: String,
        inputType: ScheduleParseInputType,
        referenceDate: String,
        durationMinutes: Int,
    ): ScheduleParseDto {
        fun groundedTemporal(value: String?, confidence: Double, excerpt: String?, field: String): String? {
            val candidate = value.takeConfident(confidence) ?: return null
            if (excerpt.isNullOrBlank() || evidenceService.excerpt(sourceText, excerpt).isEmpty()) return null
            val interpreted = runCatching { ruleParser.parse(excerpt, inputType, referenceDate, durationMinutes) }.getOrNull() ?: return null
            val expected = if (field == "date") interpreted.date else interpreted.time
            return candidate.takeIf { it == expected }
        }
        // Self-correction is resolved by typed rules. An AI value cannot resurrect a canceled
        // candidate, change a different field, or invent a date/time merely because it is valid.
        val date = rule.date ?: groundedTemporal(ai.date, ai.dateConfidence, ai.dateEvidence, "date")?.takeIf(::isValidDate)
        val time = rule.time ?: groundedTemporal(ai.time, ai.timeConfidence, ai.timeEvidence, "time")?.takeIf(::isValidTime)
        fun groundedPlace(name: String?, address: String?, excerpt: String?): SchedulePlaceDto? {
            if (excerpt != null && evidenceService.excerpt(sourceText, excerpt).isEmpty()) return null
            val writtenName = name?.takeIf { evidenceService.excerpt(sourceText, it).isNotEmpty() }
            val writtenAddress = address?.takeIf { evidenceService.excerpt(sourceText, it).isNotEmpty() }
            val place = toPlace(writtenName, writtenAddress) ?: return null
            if (excerpt != null && listOfNotNull(writtenName, writtenAddress).none { evidenceService.excerpt(excerpt, it).isNotEmpty() }) return null
            return place.takeIf { hasSourcePlaceEvidence(it, sourceText) }
        }
        // 규칙 파서가 "A -> B" 같은 이동 표현을 놓친 경우 AI가 보완한 출발지를 반영한다.
        // 단, 사용자가 명시한 규칙 결과를 AI가 덮어쓰지 않도록 rule.origin이 비어 있을 때만 채운다.
        val origin = rule.origin ?: ai.originConfidence
            .takeIf { it >= aiConfidenceThreshold }
            ?.let {
                groundedPlace(ai.originName, ai.originAddress, ai.originEvidence)
            }
            ?.takeIf { hasSourcePlaceEvidence(it, sourceText) }
        val explicitRuleTitle = rule.title
            ?.trim()
            ?.takeIf { it.isNotBlank() && !rule.titleDerivedFromTimeOrPlace }
        val aiDestination = ai.destinationConfidence
            .takeIf { it >= aiConfidenceThreshold }
            ?.let {
                groundedPlace(ai.destinationName, ai.destinationAddress, ai.destinationEvidence)
            }
            ?.takeIf { hasSourcePlaceEvidence(it, sourceText) }
            ?.takeUnless { place ->
                rule.destination == null && explicitRuleTitle != null &&
                    (explicitRuleTitle.equals(place.name, ignoreCase = true) || explicitRuleTitle.equals(place.address, ignoreCase = true))
            }
        val destination = when {
            rule.destination == null -> aiDestination
            rule.destination.name.isNullOrBlank() && aiDestination?.name != null &&
                !rule.destination.address.orEmpty().replace(" ", "").contains(aiDestination.name.replace(" ", "")) ->
                rule.destination.copy(name = aiDestination.name)
            shouldReplaceRuleDestination(rule.destination, aiDestination, ai, sourceText) -> aiDestination
            else -> rule.destination
        }
        val summary = ai.summary.takeConfident(ai.summaryConfidence)
        val notes = if (ruleParser.preservesSourceNotes(inputType)) rule.notes else listOfNotNull(
            rule.notes?.takeIf { it.isNotBlank() },
            summary?.let { "일정 내용: $it" },
        ).distinct().joinToString("\n").takeIf { it.isNotBlank() }
        val groundedAiTitle = ai.title.takeConfident(ai.titleConfidence)?.takeIf {
            !ai.titleEvidence.isNullOrBlank() && evidenceService.excerpt(sourceText, ai.titleEvidence).isNotEmpty() &&
                evidenceService.excerpt(ai.titleEvidence, it).isNotEmpty()
        }
        val title = explicitRuleTitle ?: groundedAiTitle ?: buildTitle(destination, time)
        val dateTime = toDateTime(date, time)
        val resolvedEnd = ruleParser.resolveScheduleEnd(
            sourceText = sourceText,
            startTime = dateTime?.toLocalTime(),
            startDateTime = dateTime,
            defaultDurationMinutes = durationMinutes,
        )

        return rule.copy(
            title = title,
            titleDerivedFromTimeOrPlace = title != null && explicitRuleTitle == null && groundedAiTitle == null,
            notes = notes,
            date = date,
            time = time,
            startAt = dateTime?.atZone(seoulZone)?.toInstant()?.toString(),
            endAt = resolvedEnd.endAt
                ?.atZone(seoulZone)
                ?.toInstant()
                ?.toString(),
            hasExplicitEndTime = resolvedEnd.hasExplicitEndTime,
            origin = origin,
            destination = destination,
            warnings = rule.warnings,
        )
    }

    /** AI 신뢰도만으로 장소를 채우지 않는다. 원문에 실제로 언급된 장소 근거가 필요하다. */
    private fun hasSourcePlaceEvidence(place: SchedulePlaceDto, sourceText: String): Boolean {
        val compactSource = sourceText.replace(Regex("""\s+"""), "").lowercase()
        return listOfNotNull(place.name, place.address).any { value ->
            val compactValue = value.replace(Regex("""\s+"""), "").lowercase()
            if (compactValue.isBlank() || compactValue !in compactSource) return@any false
            ruleParser.hasNaturalPlaceEvidence(value) ||
                Regex("""${Regex.escape(compactValue)}(?:에서|으로|로|까지|도착|출발)""").containsMatchIn(compactSource) ||
                Regex("""(?:장소|도착지|출발지|위치|주소)[:：]?${Regex.escape(compactValue)}""").containsMatchIn(compactSource) ||
                Regex("""(?:->|=>|→|➜|➡)${Regex.escape(compactValue)}(?:까지|도착|$)|${Regex.escape(compactValue)}(?:->|=>|→|➜|➡)""").containsMatchIn(compactSource)
        }
    }

    /**
     * 날짜·시간·정정 잔여어가 섞인 규칙 목적지는 완성된 필드처럼 보여도 신뢰할 수 없다.
     * 이런 경우에만 원문에 실제로 존재하고 신뢰도 0.9 이상인 AI 장소로 교체한다. 정상적으로
     * 추출된 역명이나 상호는 기존 규칙 우선 정책을 유지해 모델이 임의로 덮어쓰지 못하게 한다.
     */
    private fun shouldReplaceRuleDestination(
        ruleDestination: SchedulePlaceDto,
        aiDestination: SchedulePlaceDto?,
        ai: ScheduleAiParseResult,
        sourceText: String,
    ): Boolean {
        if (aiDestination == null || ai.destinationConfidence < 0.9) return false
        if (!isSuspiciousRuleDestination(ruleDestination)) return false
        val aiLabel = aiDestination.name ?: aiDestination.address ?: return false
        return aiLabel in sourceText && aiDestination != ruleDestination
    }

    private fun isSuspiciousRuleDestination(destination: SchedulePlaceDto): Boolean {
        val value = listOfNotNull(destination.name, destination.address).joinToString(" ")
        return Regex(
            """(?:오늘|내일|모레|글피|이번\s*주|다음\s*주|[일월화수목금토]요일|\d{1,2}\s*시|아니|말고|(?:^|\s)쯤(?:\s|$))""",
        ).containsMatchIn(value)
    }

    /**
     * 규칙 파서가 읽지 못한 한글 수사 시간을 AI가 채운 경우에도 오전/오후 검토 정책을 적용한다.
     * `20:00` 같은 24시간 표기나 `저녁 여덟시`처럼 시간대가 명시된 표현은 제외하고,
     * `여덟시`, `12시`처럼 1~12시가 단독으로 등장한 경우에만 경고를 추가한다.
     */
    private fun buildAmbiguousAiMeridiemWarning(
        sourceText: String,
        parsedTime: String?,
        existingWarnings: List<String>,
    ): String? {
        if (parsedTime == null || existingWarnings.any { "오전·오후가 없어" in it }) return null
        val koreanHourValues = mapOf(
            "한" to 1,
            "하나" to 1,
            "두" to 2,
            "둘" to 2,
            "세" to 3,
            "셋" to 3,
            "네" to 4,
            "넷" to 4,
            "다섯" to 5,
            "여섯" to 6,
            "일곱" to 7,
            "여덟" to 8,
            "아홉" to 9,
            "열" to 10,
            "열한" to 11,
            "열두" to 12,
        )
        val timeExpression = Regex(
            """(오전|오후|저녁|밤|낮|새벽|아침)?\s*(\d{1,2}|열두|열한|일곱|여덟|다섯|여섯|아홉|하나|둘|셋|넷|한|두|세|네|열)\s*시""",
        )
        val hasAmbiguousHour = timeExpression.findAll(sourceText).any { match ->
            if (match.groupValues[1].isNotBlank()) return@any false
            val token = match.groupValues[2]
            val hour = token.toIntOrNull() ?: koreanHourValues[token]
            hour != null && hour in 1..12
        }
        return if (hasAmbiguousHour) {
            "오전·오후가 없어 AI가 ${parsedTime}로 임시 해석했습니다. 확인이 필요합니다."
        } else {
            null
        }
    }

    private fun String?.takeConfident(confidence: Double): String? =
        this?.trim()?.takeIf { it.isNotBlank() && confidence.isFinite() && confidence >= aiConfidenceThreshold }

    private fun toPlace(name: String?, address: String?): SchedulePlaceDto? {
        val normalizedName = name?.trim()?.takeIf { it.isNotBlank() }
        val normalizedAddress = address?.trim()?.takeIf { it.isNotBlank() }
        if (normalizedName == null && normalizedAddress == null) return null
        return SchedulePlaceDto(name = normalizedName, address = normalizedAddress)
    }

    private fun buildTitle(destination: SchedulePlaceDto?, time: String?): String? =
        listOfNotNull(time, destination?.name ?: destination?.address)
            .joinToString(" ")
            .takeIf { it.isNotBlank() }

    private fun toDateTime(date: String?, time: String?): LocalDateTime? {
        if (date == null || time == null) return null
        return runCatching { LocalDate.parse(date).atTime(LocalTime.parse(time)) }.getOrNull()
    }

    private fun isValidDate(value: String): Boolean =
        runCatching { LocalDate.parse(value) }.isSuccess

    private fun isValidTime(value: String): Boolean =
        runCatching { LocalTime.parse(value) }.isSuccess

    private fun calculateMissingFields(result: ScheduleParseDto): List<String> = buildList {
        if (result.title == null) add("title")
        if (result.date == null) add("date")
        if (result.time == null) add("time")
        if (result.destination == null) add("destination")
        if (result.origin == null) add("origin")
    }

    /**
     * 일정 추론에 필요하지 않은 직접 식별 정보를 외부 AI 요청 전에 마스킹한다.
     */
    private fun maskPersonalInformation(text: String): String =
        text
            .replace(
                Regex("""(?<!\d)01[016789][-\s]?\d{3,4}[-\s]?\d{4}(?!\d)"""),
                "[PHONE]",
            )
            .replace(
                Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}"""),
                "[EMAIL]",
            )

    private companion object {
        const val MAX_RECOGNITION_ALTERNATIVES = 3
        const val DATE_CONFIDENCE_WEIGHT = 0.35
        const val TIME_CONFIDENCE_WEIGHT = 0.35
        const val DESTINATION_CONFIDENCE_WEIGHT = 0.30
        const val UNKNOWN_MEDIA_CONFIDENCE = 0.70
        const val MAX_UNCALIBRATED_AI_CONFIDENCE = 0.89
        const val REVIEW_CONFIDENCE_CEILING = 0.69
        const val MEDIUM_CONFIDENCE_THRESHOLD = 0.70
        const val HIGH_CONFIDENCE_THRESHOLD = 0.90
    }
}
