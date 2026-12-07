package com.noLate.global.observability

import org.slf4j.LoggerFactory
import org.springframework.http.client.ClientHttpRequestInterceptor
import java.io.IOException

/** The pre-departure worker uses synchronous RestClient calls on its processing thread. */
object DepartureProviderBudget {
    private class Budget(val limit: Int, var attempts: Int = 0)
    private val requests = ThreadLocal<Budget>()
    private val log = LoggerFactory.getLogger(DepartureProviderBudget::class.java)

    fun interceptor() = ClientHttpRequestInterceptor { request, body, execution ->
        requests.get()?.let { budget ->
            if (budget.attempts >= budget.limit) throw IOException("Departure check request limit reached for TMAP")
            budget.attempts++
        }
        execution.execute(request, body)
    }

    fun <T> run(scheduleId: Long?, memberId: Long, phase: String = "recheck", singleTmapLookup: Boolean = false, check: () -> T): T {
        val budget = Budget(if (singleTmapLookup) 1 else 2)
        requests.set(budget)
        try {
            return check()
        } finally {
            requests.remove()
            log.info("Departure check HTTP requests scheduleId={} memberId={} phase={} tmap={}",
                scheduleId, memberId, phase, budget.attempts)
        }
    }
}
