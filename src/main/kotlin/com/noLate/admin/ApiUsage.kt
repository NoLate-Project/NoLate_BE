package com.noLate.admin

import jakarta.annotation.PreDestroy
import jakarta.persistence.*
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.HandlerMapping
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

internal val SEOUL = ZoneId.of("Asia/Seoul")

@Entity
@Table(name = "admin_api_daily", uniqueConstraints = [
    UniqueConstraint(name = "uk_admin_api_day", columnNames = ["usage_day", "operation_name"])
])
class DailyUsage(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false) var usageDay: LocalDate,
    @Column(nullable = false, length = 240) var operationName: String,
    @Column(nullable = false) var calls: Long,
    @Column(nullable = false) var failures: Long,
)

internal class ProviderResponse {
    // Some JDK clients deliver the status on a different thread before consuming the body.
    @Volatile var status: Int? = null
}

internal fun <T> ApiUsage?.track(operation: ProviderCall, send: (ProviderResponse) -> T): T =
    if (this == null) send(ProviderResponse()) else measure(operation, send)

@Component
class ApiUsage(
    private val jdbc: JdbcTemplate,
    private val clock: Clock,
    private val calls: ExternalApiCallStore,
) {
    private data class Key(val day: LocalDate, val operation: String)
    private class Counts(var calls: Long = 0, var failures: Long = 0)
    private val pending = mutableMapOf<Key, Counts>()
    private val log = LoggerFactory.getLogger(javaClass)

    // Only mapped route templates and fixed provider names enter the accumulator.
    fun record(operation: String, failed: Boolean) {
        val key = Key(LocalDate.now(clock.withZone(SEOUL)), operation)
        synchronized(pending) {
            val counts = pending.getOrPut(key) { Counts() }
            counts.calls++
            if (failed) counts.failures++
        }
    }

    fun outbound(provider: ProviderCall) = ClientHttpRequestInterceptor { request, body, execution ->
        measure(provider.operationFor(request.uri.rawPath.orEmpty())) { response ->
            execution.execute(request, body).also { response.status = it.statusCode.value() }
        }
    }

    internal fun <T> measure(operation: ProviderCall, send: (ProviderResponse) -> T): T {
        val id = writeLog(operation, "start") { calls.start(operation) }
        val response = ProviderResponse()
        var failure: String? = null
        val start = System.nanoTime()
        try {
            return send(response)
        } catch (e: Throwable) {
            val cause = if (e is java.util.concurrent.ExecutionException) e.cause ?: e else e
            failure = when (cause) {
                is java.net.SocketTimeoutException, is java.net.http.HttpTimeoutException,
                is java.util.concurrent.TimeoutException -> "TIMEOUT"
                is InterruptedException, is java.util.concurrent.CancellationException -> "INTERRUPTED"
                is java.io.IOException -> "IO_ERROR"
                else -> "EXCEPTION"
            }
            throw e
        } finally {
            val elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            val status = response.status
            val result = if (status != null && status !in 200..299) "HTTP_ERROR" else failure
            record(operation.name, result != null)
            if (id != null) writeLog(operation, "finish") { calls.finish(id, status, elapsed, result) }
        }
    }

    // A logging outage must not replace an upstream exception or repeat a paid request.
    private fun <T> writeLog(operation: ProviderCall, phase: String, write: () -> T): T? =
        try {
            write()
        } catch (e: Exception) {
            log.warn("External API log {} failed for {} ({})", phase, operation, e.javaClass.simpleName)
            null
        }

    // Batch daily totals separately from the per-request log. Atomic increments also work with multiple app instances.
    @Scheduled(fixedDelay = 15000)
    @PreDestroy
    @Synchronized
    fun flush() {
        val batch = synchronized(pending) { pending.toMap().also { pending.clear() } }
        for ((key, counts) in batch) {
            try {
                jdbc.update(
                    """INSERT INTO admin_api_daily (usage_day, operation_name, calls, failures)
                       VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE calls = calls + ?, failures = failures + ?""",
                    key.day, key.operation, counts.calls, counts.failures, counts.calls, counts.failures,
                )
            } catch (e: Exception) {
                synchronized(pending) {
                    val retry = pending.getOrPut(key) { Counts() }
                    retry.calls += counts.calls
                    retry.failures += counts.failures
                }
                log.warn("API usage write deferred ({})", e.javaClass.simpleName)
            }
        }
    }
}

@Component
class ApiUsageWebConfig(private val usage: ApiUsage) : WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(object : HandlerInterceptor {
            override fun afterCompletion(
                request: HttpServletRequest, response: HttpServletResponse, handler: Any, ex: Exception?,
            ) {
                if (handler !is HandlerMethod || request.method == "OPTIONS") return
                val path = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) as? String ?: return
                if (!path.startsWith("/api/") || path.startsWith("/api/admin/")) return
                usage.record("${request.method} $path", ex != null || response.status >= 400)
            }
        })
    }
}
