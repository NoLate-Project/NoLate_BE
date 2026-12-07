# Reservation form / live Groq verification — 2026-12-07

## Observed failure and change

The original request returned HTTP 400 `json_validate_failed`, with an empty failed-generation field. The provider did not expose the exact internal cause or token usage for that failure. The old GPT-OSS request allowed 1,400 completion tokens without an explicit reasoning-effort setting.

The updated adapter retains strict JSON Schema, gives extraction 4,096 output tokens, and requests low reasoning effort with reasoning omitted from the returned response for supported GPT-OSS models. A `json_validate_failed` or `finish_reason=length` response gets a bounded retry with a larger budget (up to 8,192). Ordinary schema/configuration errors are not retried. HTTP 429 handling remains bounded. Provider error bodies are no longer logged because failed_generation may contain source text.

Reference: [Groq structured outputs](https://console.groq.com/docs/structured-outputs), [GPT-OSS reasoning options](https://console.groq.com/docs/reasoning).

## Rule-first reservation support

- Match honorific field keys such as 신부님 성함 / 신랑님 성함, without changing values.
- Read a standalone colon-value on the next line after a matching key. Empty optional fields never consume the next question or section heading. Parenthesized examples are not treated as actual bookings.
- Collect both actual 촬영종류 values and format a clear bride/groom + snap/DVD title. Existing single-service reservation behavior is retained.
- Read 예식장 및 홀 and related explicit venue labels separately from 행사지역.
- If a partial rule result contains only the region, allow a source-grounded AI venue name to complete it while retaining the confirmed region/date/time/title. If AI fails, that missing name remains in review.
- Field keys such as 행사지역 are excluded from place-token detection; ending in 역 does not make a key a station name. A genuinely region-only event does not request an AI venue lookup.

## Verification scope

The related tests ran in the existing isolated backend worktree, with only the changed parsing sources/tests copied from the shared workspace. Unrelated departure/alarm/subscription changes were excluded.

- 165 unit/dynamic tests and 4 reliability/telemetry tests passed (169 total).
- The existing 66-case reliability corpus retained its gate and had zero invented places or clocks.
- One real Groq external test passed with the supplied original form, using the configured GPT-OSS model and credentials loaded into the test process environment. Telephone and email masking is asserted before the provider call. No production schedule or notification is created.
- The real-provider test first confirms the complete rule result. It then deliberately removes the venue name from that rule result to exercise the real AI fallback/merge boundary with the same original source, representing an older/incomplete rule result. It asserts actual provider date, time and venue, and the final canonical title/date/time/venue/UTC instant/original notes. The normal complete rule-first path does not force an AI call.
- Expected result: `<신부>·<신랑> 본식스냅·DVD 촬영`, 2026-12-12, 12:30 Asia/Seoul, 한국기독교연합회관웨딩홀; UTC start 2026-12-12T03:30:00Z; original notes retained; no explicit end time.
- Repository fixtures use synthetic participant/contact details. The private original input and API key are not committed.

## Reproduction

Unit tests do not need a provider key:

```sh
JAVA_HOME=/Users/mac/.sdkman/candidates/java/21.0.2-open ./gradlew test --tests '*ScheduleReservationFormTest' --tests '*GroqScheduleAiParserTest' --tests '*ScheduleRuleFirstParserTest' --tests '*ScheduleLocationClassificationTest' --tests '*ScheduleTextParserServiceTest' --tests '*ScheduleHybridParserServiceTest' --tests '*ScheduleParseFieldEvidenceTest' quickScheduleReliabilityTest
```

For a live run, provide GROQ_API_KEY in the environment, optionally GROQ_MODEL/GROQ_BASE_URL, then:

```sh
./gradlew groqIntegrationTest --tests '*GroqReservationIntegrationTest'
```

Without a private SCHEDULE_RESERVATION_FIXTURE JSON path, the live test uses the anonymized repository fixture. The private JSON shape is the same as `src/test/resources/schedule/maeve-reservation.json`.

This is a backend parsing/provider verification. No Figma artifact, frontend component, simulator screen or production deployment was changed or verified.
