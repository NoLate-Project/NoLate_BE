package com.noLate.admin

import com.noLate.global.common.ApiResponse
import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.global.security.MemberPrincipal
import io.swagger.v3.oas.annotations.Operation
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.stereotype.Component
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseBody
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@Component
class AdminAccess(
    @Value("\${NOLATE_ADMIN_MEMBER_IDS:}") ids: String,
    @Value("\${NOLATE_ADMIN_LOGIN_MEMBER_ID:}") aliasId: String = "",
) {
    private val allowed = ids.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map {
        it.toLongOrNull()?.takeIf { id -> id > 0 } ?: error("NOLATE_ADMIN_MEMBER_IDS requires positive IDs")
    }.toSet()

    // With more than one operator, require an explicit choice instead of relying on list order.
    val aliasMemberId = if (aliasId.isBlank()) allowed.singleOrNull()
        else aliasId.trim().toLongOrNull()?.takeIf { it in allowed }

    fun isAdmin(id: Long) = id in allowed

    fun requireAdmin(id: Long) {
        if (!isAdmin(id)) throw BusinessException(ErrorCode.FORBIDDEN)
    }
}

data class UsageRow(val day: LocalDate, val operation: String, val calls: Long, val failures: Long)
data class ApiDescription(val label: String?, val endpoint: String?, val external: Boolean)

@Component
class ApiCatalog(
    @Qualifier("requestMappingHandlerMapping") private val mappings: ObjectProvider<RequestMappingHandlerMapping>,
) {
    // Resolve after MVC initialization. Only descriptions of observed routes leave the server.
    private val labels by lazy {
        buildMap {
            for ((route, handler) in mappings.getObject().handlerMethods) {
                val summary = handler.getMethodAnnotation(Operation::class.java)?.summary?.takeIf { it.isNotBlank() }
                    ?: continue
                for (method in route.methodsCondition.methods) {
                    for (path in route.patternValues) put("$method $path", summary)
                }
            }
            put("GET /api/inquiries", "내 문의 조회")
            put("POST /api/inquiries", "문의 접수")
            put("GET /api/sharing-moderation/reports", "공유 신고 목록 조회")
            put("PATCH /api/sharing-moderation/reports/{reportId}", "공유 신고 처리")
        }
    }

    fun describe(operation: String): ApiDescription {
        val provider = ProviderCall.entries.find { it.name == operation }
        return if (provider != null) ApiDescription(provider.label, provider.endpoint, true)
        else ApiDescription(labels[operation], operation, false)
    }
}

data class AccountGroup(val type: String, val total: Long, val joined: Long)
data class Overview(
    val asOf: Instant, val from: LocalDate, val through: LocalDate,
    val accounts: List<AccountGroup>, val usage: List<UsageRow>,
    val operations: Map<String, ApiDescription>,
    val openInquiries: Long, val openReports: Long, val schedules: Long,
)

@Service
class AdminDashboard(
    private val access: AdminAccess,
    private val jdbc: JdbcTemplate,
    private val inquiries: InquiryRepository,
    private val clock: Clock,
    private val catalog: ApiCatalog,
) {
    @Transactional(readOnly = true)
    fun overview(id: Long, days: Int): Overview {
        access.requireAdmin(id)
        if (days !in setOf(1, 7, 30)) throw BusinessException(ErrorCode.INVALID_INPUT)
        val now = clock.instant()
        val today = now.atZone(SEOUL).toLocalDate()
        val from = today.minusDays(days - 1L)
        // Member auditing stores LocalDateTime on the application host.
        val cutoff = from.atStartOfDay(SEOUL).withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
        val accounts = jdbc.query(
            """SELECT login_type, COUNT(*), SUM(CASE WHEN created_at >= ? THEN 1 ELSE 0 END)
               FROM member WHERE deleted = false GROUP BY login_type ORDER BY COUNT(*) DESC""",
            { rs, _ -> AccountGroup(rs.getString(1), rs.getLong(2), rs.getLong(3)) }, cutoff,
        )
        val usage = jdbc.query(
            """SELECT usage_day, operation_name, calls, failures FROM admin_api_daily
               WHERE usage_day BETWEEN ? AND ? ORDER BY usage_day, operation_name""",
            { rs, _ -> UsageRow(rs.getDate(1).toLocalDate(), rs.getString(2), rs.getLong(3), rs.getLong(4)) }, from, today,
        )
        return Overview(
            now, from, today, accounts, usage, usage.map { it.operation }.distinct().associateWith(catalog::describe),
            inquiries.countByAnsweredAtIsNull(),
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM sharing_reports WHERE deleted = false AND status IN ('SUBMITTED','REVIEWING')",
                Long::class.java,
            )!!,
            jdbc.queryForObject("SELECT COUNT(*) FROM schedules WHERE deleted = false", Long::class.java)!!,
        )
    }
}

@Controller
class AdminController(private val dashboard: AdminDashboard) {
    @GetMapping("/admin", "/admin/")
    fun page() = "forward:/admin/index.html"

    @ResponseBody
    @GetMapping("/api/admin/overview")
    fun overview(@AuthenticationPrincipal principal: MemberPrincipal?, @RequestParam(defaultValue = "7") days: Int) =
        ApiResponse.success(dashboard.overview(principal.requireId(), days))
}
