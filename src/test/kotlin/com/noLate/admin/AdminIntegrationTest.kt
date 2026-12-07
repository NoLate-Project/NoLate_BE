package com.noLate.admin

import com.fasterxml.jackson.databind.ObjectMapper
import com.noLate.global.error.BusinessException
import com.noLate.global.security.MemberPrincipal
import com.noLate.member.domain.member.Member
import com.noLate.member.infrastructure.MemberRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@SpringBootTest(properties = ["NOLATE_ADMIN_MEMBER_IDS=8888", "spring.task.scheduling.enabled=false"])
@AutoConfigureMockMvc
@Transactional
class AdminIntegrationTest @Autowired constructor(
    val encoder: PasswordEncoder,
    val mvc: MockMvc, val members: MemberRepository, val inquiries: InquiryRepository,
    val mapper: ObjectMapper, val jdbc: JdbcTemplate, val usage: ApiUsage, val store: ExternalApiCallStore,
) {
    private fun account(id: Long) = user(MemberPrincipal(id, "member@example.test", "회원"))
    private fun member() = members.saveAndFlush(Member(name = "회원", password = "Example1!", email = "user@example.test")).id!!

    private fun seedOperator() {
        jdbc.update(
            """insert into member (id, name, email, password, deleted, login_type, subscription_plan,
               curation_completed, session_generation) values (8888, 'operator', 'operator@example.test',
               ?, false, 'COMMON', 'FREE', true, 0)""", encoder.encode("TestOnly9!"),
        )
    }

    private fun login(username: String, password: String) = mvc.post("/api/admin/login") {
        contentType = MediaType.APPLICATION_JSON
        content = mapper.writeValueAsString(mapOf("username" to username, "password" to password))
    }

    @Test
    fun `admin alias requires an unambiguous allowed account`() {
        assertNull(AdminAccess("").aliasMemberId)
        assertEquals(17L, AdminAccess("17").aliasMemberId)
        assertNull(AdminAccess("18,17").aliasMemberId)
        assertEquals(17L, AdminAccess("18,17", "17").aliasMemberId)
        assertNull(AdminAccess("17", "19").aliasMemberId)
        assertNull(AdminAccess("17", "bad").aliasMemberId)
    }

    @Test
    fun `admin alias authenticates with the operator password and returns only session tokens`() {
        seedOperator()
        val response = login("admin", "TestOnly9!").andExpect {
            status { isOk() }
            jsonPath("$.data.email") { doesNotExist() }
            jsonPath("$.data.password") { doesNotExist() }
            jsonPath("$.data.refreshToken") { isNotEmpty() }
        }.andReturn()
        val token = mapper.readTree(response.response.contentAsByteArray)["data"]["accessToken"].asText()
        mvc.get("/api/admin/overview") { header("Authorization", "Bearer $token") }
            .andExpect { status { isOk() } }
    }

    @Test
    fun `wrong alias password does not open a session`() {
        seedOperator()
        login("admin", "wrong").andExpect { status { isUnauthorized() } }
        assertEquals(0L, members.findByIdAndDeletedFalse(8888)?.sessionGeneration)
    }

    @Test
    fun `non operators cannot sign in to admin or change their app session through the form`() {
        val member = members.saveAndFlush(Member(name = "일반", email = "user@example.test", password = encoder.encode("TestOnly9!")))
        login("user@example.test", "TestOnly9!").andExpect { status { isUnauthorized() } }
        assertEquals(0L, member.sessionGeneration)
        mvc.get("/api/admin/login").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `only explicitly listed operators may see data or answer`() {
        assertThrows(BusinessException::class.java) { AdminAccess("").requireAdmin(1) }
        for (path in listOf("/admin", "/admin/")) {
            mvc.get(path).andExpect { status { isOk() }; forwardedUrl("/admin/index.html") }
        }
        for (path in listOf("/admin/index.html", "/admin/admin.css", "/admin/admin.js", "/admin/mark.png")) {
            mvc.get(path).andExpect { status { isOk() } }
        }
        for (path in listOf("/api/admin/overview", "/api/admin/inquiries", "/admin/private")) {
            mvc.get(path).andExpect { status { isUnauthorized() } }
        }
        mvc.post("/admin/").andExpect { status { isUnauthorized() } }
        mvc.get("/api/inquiries").andExpect { status { isUnauthorized() } }
        for (path in listOf("/api/admin/overview", "/api/admin/inquiries")) {
            mvc.get(path) { with(account(17)) }.andExpect { status { isForbidden() } }
        }
        mvc.post("/api/admin/inquiries/1/answer") {
            with(account(17)); contentType = MediaType.APPLICATION_JSON; content = """{"body":"답변"}"""
        }.andExpect { status { isForbidden() } }
        mvc.get("/api/admin/overview?days=2") { with(account(8888)) }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `inquiries are private and cannot be answered twice`() {
        val owner = member()
        fun submit(body: String) = mvc.post("/api/inquiries") {
            with(account(owner)); contentType = MediaType.APPLICATION_JSON; content = mapper.writeValueAsString(InquiryText(body))
        }
        submit("   ").andExpect { status { isBadRequest() } }
        submit("a".repeat(2001)).andExpect { status { isBadRequest() } }
        val result = submit("  알림 설정이 궁금해요  ").andExpect { status { isOk() } }.andReturn()
        val id = mapper.readTree(result.response.contentAsByteArray)["data"]["id"].asLong()
        mvc.get("/api/inquiries") { with(account(24)) }.andExpect { jsonPath("$.data.length()") { value(0) } }
        mvc.get("/api/admin/inquiries") { with(account(8888)) }.andExpect {
            jsonPath("$.data.items[0].body") { value("알림 설정이 궁금해요") }
        }
        fun answer() = mvc.post("/api/admin/inquiries/$id/answer") {
            with(account(8888)); contentType = MediaType.APPLICATION_JSON; content = """{"body":"프로필에서 확인해 주세요."}"""
        }
        answer().andExpect { status { isOk() } }
        answer().andExpect { status { isConflict() } }
        mvc.get("/api/inquiries") { with(account(owner)) }.andExpect {
            jsonPath("$.data[0].answer") { value("프로필에서 확인해 주세요.") }
            jsonPath("$.data[0].answeredBy") { doesNotExist() }
        }
        mvc.get("/api/admin/inquiries") { with(account(8888)) }.andExpect { jsonPath("$.data.items.length()") { value(0) } }
        repeat(4) { submit("문의 $it").andExpect { status { isOk() } } }
        submit("초과").andExpect { status { isTooManyRequests() } }
        mvc.get("/api/admin/inquiries?preview=true") { with(account(8888)) }.andExpect {
            jsonPath("$.data.items.length()") { value(3) }
            jsonPath("$.data.hasMore") { value(true) }
        }
        inquiries.deleteByMemberId(owner)
        assertEquals(0, inquiries.count())
    }

    @Test
    fun `overview excludes deleted accounts and aggregates mapped calls without query strings`() {
        member()
        members.saveAndFlush(Member(name = "탈퇴", email = "retired@example.test", password = "Example1!").apply { deleted = true })
        usage.flush()
        jdbc.update("delete from admin_api_daily")
        mvc.get("/api/inquiries?private=secret") { with(account(21)) }.andExpect { status { isOk() } }
        usage.flush()
        usage.record("GET /api/inquiries", true)
        usage.flush()
        mvc.get("/api/admin/overview?days=1") { with(account(8888)) }.andExpect {
            status { isOk() }
            jsonPath("$.data.accounts[0].total") { value(1) }
            jsonPath("$.data.accounts[0].joined") { value(1) }
            jsonPath("$.data.usage[0].operation") { value("GET /api/inquiries") }
            jsonPath("$.data.usage[0].calls") { value(2) }
            jsonPath("$.data.usage[0].failures") { value(1) }
        }
    }

    @Test
    fun `dashboard resolves mapped routes and separates external calls without saving sensitive URLs`() {
        usage.flush()
        jdbc.update("delete from admin_api_daily")
        usage.record("GET /api/schedules", false)
        usage.record("TMAP_CAR", false)
        for ((path, method) in listOf(
            "/tmap/routes" to "POST", "/tmap/routes/prediction" to "POST",
            "/tmap/routes/pedestrian" to "POST", "/tmap/pois" to "GET",
        )) {
            val request = org.springframework.mock.http.client.MockClientHttpRequest(
                org.springframework.http.HttpMethod.valueOf(method), java.net.URI("https://example.test$path?private=secret"),
            )
            usage.outbound(ProviderCall.TMAP_QUICK_SHARE).intercept(request, byteArrayOf()) { _, _ ->
                org.springframework.mock.http.client.MockClientHttpResponse(byteArrayOf(), org.springframework.http.HttpStatus.OK)
            }
        }
        usage.flush()
        val response = mvc.get("/api/admin/overview") { with(account(8888)) }.andExpect { status { isOk() } }.andReturn()
        val data = mapper.readTree(response.response.contentAsByteArray)["data"]
        val descriptions = data["operations"]
        assertEquals(6, descriptions.size())
        assertEquals("전체 일정 목록 조회", descriptions["GET /api/schedules"]["label"].asText())
        assertFalse(descriptions["GET /api/schedules"]["external"].asBoolean())
        assertTrue(descriptions["TMAP_CAR"]["endpoint"].isNull)
        assertEquals("GET /tmap/pois", descriptions["TMAP_PLACES"]["endpoint"].asText())
        assertEquals("POST /tmap/routes/pedestrian", descriptions["TMAP_WALK"]["endpoint"].asText())
        assertEquals("POST /tmap/routes/prediction", descriptions["TMAP_PREDICTION"]["endpoint"].asText())
        assertEquals("POST /tmap/routes", descriptions["TMAP_ROUTES"]["endpoint"].asText())
        assertTrue(descriptions["TMAP_ROUTES"]["external"].asBoolean())
        assertFalse(data.toString().contains("secret"))
    }

    @Test
    fun `provider call stays uncounted until a network failure then uses Seoul date`() {
        val counter = ApiUsage(jdbc, Clock.fixed(Instant.parse("2026-01-01T15:00:00Z"), ZoneOffset.UTC), store)
        assertThrows(java.io.IOException::class.java) {
            counter.outbound(ProviderCall.GROQ).intercept(org.springframework.mock.http.client.MockClientHttpRequest(), byteArrayOf()) { _, _ ->
                counter.flush()
                assertEquals(0L, jdbc.queryForObject(
                    "select count(*) from admin_api_daily where usage_day = '2026-01-02' and operation_name = 'GROQ'", Long::class.java,
                ))
                throw java.io.IOException()
            }
        }
        counter.flush()
        assertEquals(1L, jdbc.queryForObject(
            "select failures from admin_api_daily where usage_day = '2026-01-02' and operation_name = 'GROQ'", Long::class.java,
        ))
    }
}
