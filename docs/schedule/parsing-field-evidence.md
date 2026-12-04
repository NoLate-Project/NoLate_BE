# Schedule parsing field evidence (v2)

The parser returns independently classified title, date, time and destination fields. The additive `fieldEvidence` response does not change the schedule creation payload or persist source excerpts. Shared/pasted notes retain the original text.

## Field contract

Each field has `status`, `source`, `evidence` (exact excerpts from the effective input) and bounded `reasonCodes`.

| Status | Meaning | Save policy |
| --- | --- | --- |
| CONFIRMED | A supported value was extracted without a known ambiguity | No field-specific confirmation |
| ABSENT | No mention was found | Date/time require entry; destination is optional |
| NEEDS_REVIEW | An expression was present but ambiguous, invalid, corrected or unsupported | Confirm/edit that field |

Sources are RULE, AI, DERIVED and NONE. Generated/composed titles are marked DERIVED when no exact title excerpt exists. Temporal evidence retains the original source line so correction and range context are not lost. The effective input is the selected original STT candidate, if candidate selection was used. Evidence is returned to the authenticated caller, not added to telemetry or provider error logs.

Reason codes currently include NOT_MENTIONED, MISSING_REQUIRED, UNRESOLVED_VALUE, AMBIGUOUS_OR_INFERRED, SELF_CORRECTION, NO_SOURCE_EVIDENCE, AI_EXTRACTED, UNRESOLVED_PLACE and GENERATED_TITLE. Clients should tolerate additional codes.

## Extraction and validation

1. Preserve the source; normalize a separate interpretation. Apply the same typed date/time corrections to every input channel.
2. Resolve `아니/아니고/아니라/말고` between values of the same kind. Preserve omitted month/year, week scope and AM/PM from the canceled value. Explicit replacements take precedence. Complete date+clock clauses can replace complete date+clock clauses; unrelated activity/place text is retained. Unsupported or conflicting expressions require review.
3. Parse and validate the primary text before any model call, including STT candidate selection. Missing information, deterministic self-corrections, inferred AM/PM and complete-but-conflicting candidates require user confirmation rather than an automatic AI call. Build a field-specific fallback plan only for unresolved written values, a suspicious location or an unparsed activity. An omitted required date/time alone never triggers AI. Candidate selection first evaluates alternatives with rules; a complete high-confidence primary transcript needs no model selection.
4. AI receives masked context and returns a strict schema with separate activity title and evidence for each field. Results outside the field-specific fallback plan are discarded before merging. Context is still sent as a whole for interpretation; this is not a partial-text-only request. Newly supplied date/time values require an exact source quote whose deterministic interpretation matches the candidate. AI cannot override deterministic dates/times, including corrected values. Quoted but unrelated text is insufficient evidence.
5. Validate name and address separately. An accepted written name never legitimizes an invented address. AI place roles require source/place/locative evidence. Place extraction runs before any existing coordinate enrichment; this patch adds no map search or preferred-place inference.
6. Convert the validated local date/time to UTC once using Asia/Seoul. Explicit end times remain independent from default duration.
7. Both rule-only and AI-assisted results use one field-evidence/review policy. A missing optional destination is removed from missingFields and excluded from the confidence denominator. Confidence telemetry is versioned `quick-schedule-v2` so scores are not compared across formulas.

The app consumes structured states before legacy warning text and falls back to the existing warning behavior for older API versions. A date-only correction does not create a time warning. An unresolved mentioned place still requires a decision; the user may explicitly clear it and save without a place or departure alarm.

## Evaluation and limits

- `src/test/resources/schedule/parse-field-corpus.json` contains hand-authored expected results covering optional/explicit/vague places, missing required fields, date/time/whole-clause corrections, abbreviated numeric dates, scope inheritance, conflicts and invalid corrections. The corpus is deterministic and separate from production feedback.
- `ScheduleParseFieldEvidenceTest` checks values, field states, source excerpts, UTC consistency, original notes, unavailable AI and deliberately ungrounded high-confidence AI responses, plus a valid AI title/place contribution.
- The existing reliability gate retains its 90% Wilson-lower-bound requirements; it now evaluates 66 fixtures, including missing optional places and corrections, and explicitly checks invented-place and invented-clock counts. Counts describe this fixture set, not production accuracy.
- Frontend tests exercise legacy responses, structured absent/ambiguous fields, confirmation scope and actual QuickScheduleModal save payloads.
- Live microphone/STT quality and provider-generated semantic accuracy remain separate device/provider checks. Tests use transcript strings, AI doubles and a local HTTP Groq stub. No production event is created.


## Rule-first routing validation (2026-12-05)

`ScheduleRuleFirstParserTest` verifies 13 rule-only inputs with zero extraction and transcript-selection calls: explicit/no place, missing date/time, deterministic corrections, ranges, inferred AM/PM, unresolved complete conflicts and vague places. Four additional tests verify grounded AI fallback, independent missing-clock/place handling, skipping unnecessary voice-candidate AI and input validation before any AI request. Existing regression cases now distinguish a user review requirement from a model request.

The related isolated backend run passes 157 unit/dynamic tests plus 4 reliability/telemetry tests (161 total). The same 66-case reliability gate passes; absent fields stay absent. No live provider or microphone input was exercised. Frontend implementation is unchanged in this routing revision.
