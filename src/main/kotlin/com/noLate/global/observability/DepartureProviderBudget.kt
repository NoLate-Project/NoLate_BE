package com.noLate.global.observability

import org.slf4j.LoggerFactory
import org.springframework.http.client.ClientHttpRequestInterceptor
import java.io.IOException

/** The pre-departure worker uses synchronous RestClient calls on its processing thread. */
object DepartureProviderBudget {
    enum class Provider { ODSAY, TMAP }
    private val requests = ThreadLocal<MutableMap<Provider, Int>>()
    private val log = LoggerFactory.getLogger(DepartureProviderBudget::class.java)

    fun interceptor(provider: Provider) = ClientHttpRequestInterceptor { request, body, execution ->
        requests.get()?.let { counts ->
            val used = counts.getOrDefault(provider, 0)
            if (used >= 2) throw IOException("Departure check request limit reached for $provider")
            counts[provider] = used + 1
        }
        execution.execute(request, body)
    }

    fun <T> run(scheduleId: Long?, memberId: Long, phase: String = "recheck", check: () -> T): T {
        val counts = mutableMapOf<Provider, Int>()
        requests.set(counts)
        try {
            return check()
        } finally {
            requests.remove()
            log.info("Departure check HTTP requests scheduleId={} memberId={} phase={} odsay={} tmap={}",
                scheduleId, memberId, phase, counts.getOrDefault(Provider.ODSAY, 0), counts.getOrDefault(Provider.TMAP, 0))
        }
    }
}
