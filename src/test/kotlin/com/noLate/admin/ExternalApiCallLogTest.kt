package com.noLate.admin

import com.noLate.global.observability.DepartureProviderBudget
import com.noLate.global.config.externalHttpRequestFactory
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.http.client.MockClientHttpRequest
import org.springframework.mock.http.client.MockClientHttpResponse
import org.springframework.http.HttpStatus
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.time.Clock
import java.util.concurrent.LinkedBlockingQueue

@SpringBootTest(properties = ["NOLATE_ADMIN_MEMBER_IDS=8888", "spring.task.scheduling.enabled=false"])
@AutoConfigureMockMvc
class ExternalApiCallLogTest @Autowired constructor(
    private val jdbc: JdbcTemplate,
    private val manager: PlatformTransactionManager,
    private val store: ExternalApiCallStore,
) {
    private val usage = ApiUsage(jdbc, Clock.systemUTC(), store)

    private fun rows(operation: String) = jdbc.queryForList(
        "select * from external_api_call_log where operation_name = ? order by id", operation,
    )

    @Test
    fun `server sees committed pending row before responding and retry survives caller rollback`() {
        val pending = LinkedBlockingQueue<Map<String, Any?>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/tmap/pois") { exchange ->
            exchange.use {
                pending.add(rows("TMAP_PLACES").lastOrNull().orEmpty())
                Thread.sleep(20)
                exchange.sendResponseHeaders(if (pending.size == 1) 429 else 204, -1)
            }
        }
        server.start()
        val before = rows("TMAP_PLACES").size
        try {
            val client = RestClient.builder().baseUrl("http://127.0.0.1:" + server.address.port)
                .requestFactory(externalHttpRequestFactory())
                .observeCalls(usage, ProviderCall.TMAP_QUICK_SHARE).build()
            fun send() = client.get().uri("/tmap/pois?keyword=secret").header("appKey", "secret")
                .retrieve().toBodilessEntity()
            TransactionTemplate(manager).executeWithoutResult { tx ->
                assertThrows(RestClientResponseException::class.java) { send() }
                assertEquals(204, send().statusCode.value())
                tx.setRollbackOnly()
            }
            val completed = rows("TMAP_PLACES").drop(before)
            assertEquals(2, completed.size)
            assertEquals(listOf(429, 204), completed.map { it["http_status"] })
            assertEquals(listOf(false, true), completed.map { it["success"] })
            assertEquals(listOf("HTTP_ERROR", null), completed.map { it["failure_type"] })
            assertFalse(completed.toString().contains("secret"))
            for (row in completed) {
                val start = pending.remove()
                assertEquals(row["id"], start["id"])
                assertNotNull(start["started_at"])
                for (key in listOf("success", "completed_at", "duration_ms", "http_status")) assertNull(start[key])
                val startedAt = row["started_at"] as java.sql.Timestamp
                val completedAt = row["completed_at"] as java.sql.Timestamp
                assertTrue(completedAt.time - startedAt.time in 0..30_000)
                assertTrue((row["duration_ms"] as Long) >= 20)
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `timeout updates the same attempt and preserves the original exception`() {
        val timeout = SocketTimeoutException("secret")
        val seen = assertThrows(SocketTimeoutException::class.java) {
            usage.outbound(ProviderCall.GROQ).intercept(MockClientHttpRequest(), byteArrayOf()) { _, _ -> throw timeout }
        }
        assertSame(timeout, seen)
        val row = rows("GROQ").last()
        assertEquals(false, row["success"])
        assertNull(row["http_status"])
        assertNotNull(row["completed_at"])
        assertTrue((row["duration_ms"] as Long) >= 0)
        assertEquals("TIMEOUT", row["failure_type"])
        assertFalse(row.toString().contains("secret"))
    }

    @Test
    fun `budget rejection before HTTP is not an attempt`() {
        val before = rows("TMAP_TRANSIT").size
        val request = MockClientHttpRequest()
        fun send() = DepartureProviderBudget.interceptor().intercept(request, byteArrayOf()) { req, body ->
            usage.outbound(ProviderCall.TMAP_TRANSIT).intercept(req, body) { _, _ ->
                MockClientHttpResponse(byteArrayOf(), HttpStatus.OK)
            }
        }
        DepartureProviderBudget.run(null, 1, singleTmapLookup = true) {
            send().close()
            assertThrows(java.io.IOException::class.java) { send() }
        }
        assertEquals(before + 1, rows("TMAP_TRANSIT").size)
    }

    @Test
    fun `SDK calls have no fabricated HTTP status and failures retain their original type`() {
        val before = rows("FCM_PUSH").size
        val failure = IllegalStateException("secret")
        assertEquals("sent", usage.track(ProviderCall.FCM_PUSH) { "sent" })
        val thrown = assertThrows(IllegalStateException::class.java) {
            usage.track(ProviderCall.FCM_PUSH) { throw failure }
        }
        assertSame(failure, thrown)
        val attempts = rows("FCM_PUSH").drop(before)
        assertEquals(listOf(true, false), attempts.map { it["success"] })
        assertTrue(attempts.all { it["http_status"] == null })
        assertFalse(attempts.toString().contains("secret"))
    }

    @Test
    fun `overlapping calls use distinct ids even when they complete in reverse order`() {
        val before = rows("SEOUL_POSITION").size
        usage.track(ProviderCall.SEOUL_POSITION) { first ->
            usage.track(ProviderCall.SEOUL_POSITION) { second -> second.status = 503 }
            first.status = 200
        }
        val attempts = rows("SEOUL_POSITION").drop(before)
        assertEquals(listOf(200, 503), attempts.map { it["http_status"] })
        assertEquals(listOf(true, false), attempts.map { it["success"] })
    }
}
