package com.noLate.global.observability

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.mock.http.client.MockClientHttpRequest
import org.springframework.mock.http.client.MockClientHttpResponse
import java.io.IOException

class DepartureProviderBudgetTest {
    @Test
    fun `a failed HTTP attempt counts and a third request cannot reach either transport`() {
        val attempts = mutableListOf<DepartureProviderBudget.Provider>()
        fun send(provider: DepartureProviderBudget.Provider, fail: Boolean = false) {
            DepartureProviderBudget.interceptor(provider).intercept(MockClientHttpRequest(), byteArrayOf()) { _, _ ->
                attempts += provider
                if (fail) throw IOException("upstream unavailable")
                MockClientHttpResponse(byteArrayOf(), HttpStatus.OK)
            }.close()
        }
        DepartureProviderBudget.run(1, 2) {
            for (provider in DepartureProviderBudget.Provider.entries) {
                assertThrows(IOException::class.java) { send(provider, fail = true) }
                send(provider)
                assertThrows(IOException::class.java) { send(provider) }
            }
        }
        for (provider in DepartureProviderBudget.Provider.entries) {
            assertEquals(2, attempts.count { it == provider })
            send(provider)
        }
    }
}
