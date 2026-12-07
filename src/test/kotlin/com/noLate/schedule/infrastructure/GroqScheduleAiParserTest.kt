package com.noLate.schedule.infrastructure

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.schedule.domain.ScheduleRecognitionAlternative
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

/** Groq 어댑터의 429 재시도와 사용자 경고를 실제 HTTP 왕복으로 검증한다. */
class GroqScheduleAiParserTest {
    private val objectMapper = jacksonObjectMapper()
    @Volatile
    private var lastRequestBody: String? = null

    @Test
    fun `retries JSON generation failure with a larger budget while retaining strict schema`() {
        val requests = mutableListOf<com.fasterxml.jackson.databind.JsonNode>()
        withServer { exchange ->
            requests.add(objectMapper.readTree(lastRequestBody))
            if (requests.size == 1) respond(exchange, 400, """{"error":{"code":"json_validate_failed","failed_generation":""}}""")
            else respond(exchange, 200, successfulGroqResponse())
        }.use { server ->
            val parser = GroqScheduleAiParser(objectMapper, true, "test-key", "openai/gpt-oss-20b", server.baseUrl)
            val outcome = parser.parse("금요일 7시 술약속 신촌역", "2026-07-16")
            assertNotNull(outcome.result)
            assertEquals(listOf(4096, 8192), requests.map { it.path("max_completion_tokens").asInt() })
            requests.forEach {
                assertTrue(it.path("response_format").path("json_schema").path("strict").asBoolean())
                assertEquals("low", it.path("reasoning_effort").asText())
                assertEquals(false, it.path("include_reasoning").asBoolean())
            }
        }
    }

    @Test
    fun `does not accept a length-truncated completion and retries once`() {
        val calls = AtomicInteger()
        withServer { exchange ->
            val response = objectMapper.readTree(successfulGroqResponse())
            (response.path("choices").path(0) as com.fasterxml.jackson.databind.node.ObjectNode)
                .put("finish_reason", if (calls.incrementAndGet() == 1) "length" else "stop")
            respond(exchange, 200, objectMapper.writeValueAsString(response))
        }.use { server ->
            val outcome = parserFor(server, 2, 250).parse("금요일 7시 술약속 신촌역", "2026-07-16")
            assertEquals(2, calls.get())
            assertNotNull(outcome.result)
        }
    }

    @Test
    fun `bounded JSON failure falls back and configuration errors are not retried`() {
        for ((code, expectedCalls) in listOf("json_validate_failed" to 2, "invalid_json_schema" to 1)) {
            val calls = AtomicInteger()
            withServer { exchange ->
                calls.incrementAndGet()
                respond(exchange, 400, """{"error":{"code":"$code","failed_generation":"private source"}}""")
            }.use { server ->
                val outcome = parserFor(server, 2, 250).parse("금요일 7시 술약속 신촌역", "2026-07-16")
                assertEquals(expectedCalls, calls.get())
                assertEquals(null, outcome.result)
                assertTrue(outcome.attempted)
            }
        }
    }

    @Test
    fun `retries once after rate limit and returns parsed result`() {
        val calls = AtomicInteger()
        withServer { exchange ->
            if (calls.incrementAndGet() == 1) {
                exchange.responseHeaders.add("Retry-After", "0")
                respond(exchange, 429, """{"error":{"message":"rate limit"}}""")
            } else {
                respond(exchange, 200, successfulGroqResponse())
            }
        }.use { server ->
            val parser = parserFor(server, maxAttempts = 2, maxBackoffMs = 250)

            val outcome = parser.parse("금요일 7시 술약속 신촌역", "2026-07-16")

            assertEquals(2, calls.get())
            assertNotNull(outcome.result)
            assertEquals("신촌역", outcome.result?.destinationName)
            assertEquals("신촌역", outcome.result?.destinationEvidence)
            val schema = objectMapper.readTree(lastRequestBody).path("response_format").path("json_schema")
            assertTrue(schema.path("strict").asBoolean())
            val properties = schema.path("schema").path("properties").fieldNames().asSequence().toSet()
            val required = schema.path("schema").path("required").map { it.asText() }.toSet()
            assertEquals(properties, required)
            assertTrue(required.containsAll(listOf("title", "titleEvidence", "dateEvidence", "timeEvidence", "destinationEvidence")))
            assertEquals(null, outcome.warning)
        }
    }

    @Test
    fun `returns rate limit specific warning when retries are exhausted`() {
        withServer { exchange ->
            respond(exchange, 429, """{"error":{"message":"rate limit"}}""")
        }.use { server ->
            val parser = parserFor(server, maxAttempts = 1, maxBackoffMs = 250)

            val outcome = parser.parse("금요일 7시 술약속 신촌역", "2026-07-16")

            assertTrue(outcome.attempted)
            assertEquals(null, outcome.result)
            assertTrue(outcome.warning.orEmpty().contains("AI 요청이 잠시 몰려"))
        }
    }

    @Test
    fun `transcript correction returns only a supplied candidate index`() {
        withServer { exchange ->
            respond(exchange, 200, successfulTranscriptCorrectionResponse())
        }.use { server ->
            val parser = parserFor(server, maxAttempts = 1, maxBackoffMs = 250)
            val candidates = listOf(
                ScheduleRecognitionAlternative("내일 강남형 회의", 0.62),
                ScheduleRecognitionAlternative("내일 강남역 회의", 0.91),
            )

            val outcome = parser.correctTranscript(candidates, "2026-07-29")

            assertTrue(outcome.attempted)
            assertEquals(1, outcome.result?.selectedIndex)
            assertEquals(0.94, outcome.result?.confidence)
            val request = objectMapper.readTree(lastRequestBody)
            val schemaProperties = request
                .path("response_format")
                .path("json_schema")
                .path("schema")
                .path("properties")
            assertEquals(setOf("selectedIndex", "confidence"), schemaProperties.fieldNames().asSequence().toSet())
            assertTrue(lastRequestBody.orEmpty().contains("내일 강남형 회의"))
            assertTrue(lastRequestBody.orEmpty().contains("Never rewrite, merge, complete, or infer"))
        }
    }

    @Test
    fun `does not call Groq when transcript correction has only one candidate`() {
        val calls = AtomicInteger()
        withServer { exchange ->
            calls.incrementAndGet()
            respond(exchange, 200, successfulTranscriptCorrectionResponse())
        }.use { server ->
            val parser = parserFor(server, maxAttempts = 1, maxBackoffMs = 250)

            val outcome = parser.correctTranscript(
                listOf(ScheduleRecognitionAlternative("내일 강남역 회의", 0.91)),
                "2026-07-29",
            )

            assertEquals(0, calls.get())
            assertTrue(!outcome.attempted)
            assertEquals(null, outcome.result)
        }
    }

    private fun parserFor(
        server: TestHttpServer,
        maxAttempts: Int,
        maxBackoffMs: Long,
    ): GroqScheduleAiParser = GroqScheduleAiParser(
        objectMapper = objectMapper,
        enabled = true,
        apiKey = "test-key",
        model = "test-model",
        baseUrl = server.baseUrl,
        maxAttempts = maxAttempts,
        maxBackoffMs = maxBackoffMs,
    )

    private fun successfulGroqResponse(): String {
        val scheduleResult = objectMapper.writeValueAsString(
            mapOf(
                "date" to "2026-07-17",
                "dateConfidence" to 0.99,
                "time" to "19:00",
                "timeConfidence" to 0.99,
                "originName" to null,
                "originAddress" to null,
                "originConfidence" to 0.0,
                "destinationName" to "신촌역",
                "destinationAddress" to null,
                "destinationConfidence" to 0.99,
                "summary" to "술약속",
                "summaryConfidence" to 0.95,
                "title" to "술약속",
                "titleConfidence" to 0.95,
                "titleEvidence" to "술약속",
                "dateEvidence" to "금요일",
                "timeEvidence" to "7시",
                "originEvidence" to null,
                "destinationEvidence" to "신촌역",
            ),
        )
        return objectMapper.writeValueAsString(
            mapOf(
                "choices" to listOf(
                    mapOf("message" to mapOf("content" to scheduleResult)),
                ),
            ),
        )
    }

    private fun successfulTranscriptCorrectionResponse(): String {
        val correctionResult = objectMapper.writeValueAsString(
            mapOf(
                "selectedIndex" to 1,
                "confidence" to 0.94,
            ),
        )
        return objectMapper.writeValueAsString(
            mapOf(
                "choices" to listOf(
                    mapOf("message" to mapOf("content" to correctionResult)),
                ),
            ),
        )
    }

    private fun withServer(handler: (HttpExchange) -> Unit): TestHttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/chat/completions") { exchange ->
            lastRequestBody = exchange.requestBody.use {
                String(it.readAllBytes(), StandardCharsets.UTF_8)
            }
            handler(exchange)
        }
        server.start()
        return TestHttpServer(server)
    }

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private class TestHttpServer(
        private val server: HttpServer,
    ) : AutoCloseable {
        val baseUrl: String = "http://127.0.0.1:${server.address.port}"

        override fun close() {
            server.stop(0)
        }
    }
}
