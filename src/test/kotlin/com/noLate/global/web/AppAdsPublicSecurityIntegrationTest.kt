package com.noLate.global.web

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.head
import org.springframework.test.web.servlet.post

@SpringBootTest
@AutoConfigureMockMvc
class AppAdsPublicSecurityIntegrationTest {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Test
    fun `crawler can read publisher declaration as plain text without authentication`() {
        mockMvc.get("/app-ads.txt") {
            header("User-Agent", "Google-adstxt")
        }.andExpect {
            status { isOk() }
            content { contentTypeCompatibleWith("text/plain") }
            content { string("google.com, pub-6334753209593250, DIRECT, f08c47fec0942fa0\n") }
        }
        mockMvc.head("/app-ads.txt").andExpect {
            status { isOk() }
            content { contentTypeCompatibleWith("text/plain") }
            content { string("") }
        }
    }

    @Test
    fun `public declaration does not expose writes or adjacent paths`() {
        mockMvc.post("/app-ads.txt").andExpect { status { isUnauthorized() } }
        mockMvc.get("/app-ads.txt/private").andExpect { status { isUnauthorized() } }
        mockMvc.get("/private.txt").andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/subscriptions/me").andExpect { status { isUnauthorized() } }
    }
}
