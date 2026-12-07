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
    fun `a failed alarm only TMAP attempt also consumes the entire stage`() {
        var attempts = 0
        DepartureProviderBudget.run(1, 2, singleTmapLookup = true) {
            repeat(2) {
                assertThrows(IOException::class.java) {
                    DepartureProviderBudget.interceptor()
                        .intercept(MockClientHttpRequest(), byteArrayOf()) { _, _ ->
                            attempts++
                            throw IOException("upstream unavailable")
                        }
                }
            }
        }
        assertEquals(1, attempts)
    }

    @Test
    fun `legacy request budget counts failures and is cleared when the job ends`() {
        var attempts = 0
        fun send(fail: Boolean = false) {
            DepartureProviderBudget.interceptor().intercept(MockClientHttpRequest(), byteArrayOf()) { _, _ ->
                attempts++
                if (fail) throw IOException("upstream unavailable")
                MockClientHttpResponse(byteArrayOf(), HttpStatus.OK)
            }.close()
        }
        DepartureProviderBudget.run(1, 2) {
            assertThrows(IOException::class.java) { send(fail = true) }
            send()
            assertThrows(IOException::class.java) { send() }
        }
        assertEquals(2, attempts)
        send()
        assertEquals(3, attempts)
    }
}
