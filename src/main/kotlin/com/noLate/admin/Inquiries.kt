package com.noLate.admin

import com.noLate.global.common.ApiResponse
import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.global.security.MemberPrincipal
import com.noLate.member.infrastructure.MemberRepository
import jakarta.persistence.*
import org.springframework.data.domain.PageRequest
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.time.Instant

@Entity
@Table(name = "support_inquiries", indexes = [
    Index(name = "idx_inquiry_member", columnList = "member_id, id"),
    Index(name = "idx_inquiry_queue", columnList = "answered_at, id"),
])
class Inquiry(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false) var memberId: Long,
    @Column(nullable = false, length = 2000) var body: String,
    @Column(nullable = false) var submittedAt: Instant,
    @Column(length = 2000) var answer: String? = null,
    var answeredBy: Long? = null,
    var answeredAt: Instant? = null,
) {
    fun view() = InquiryView(requireNotNull(id), body, submittedAt, answer, answeredAt)
}

data class InquiryView(
    val id: Long, val body: String, val submittedAt: Instant, val answer: String?, val answeredAt: Instant?,
)
data class InquiryText(val body: String) {
    fun validated(): String = body.trim().takeIf { it.isNotEmpty() && body.length <= 2000 }
        ?: throw BusinessException(ErrorCode.INVALID_INPUT, "내용을 1~2,000자로 입력해 주세요.")
}

interface InquiryRepository : JpaRepository<Inquiry, Long> {
    fun countByAnsweredAtIsNull(): Long
    fun countByMemberIdAndSubmittedAtAfter(memberId: Long, after: Instant): Long
    fun findTop20ByMemberIdOrderByIdDesc(memberId: Long): List<Inquiry>

    @Query("select i from Inquiry i where (:openOnly = false or i.answeredAt is null) and i.id < :before order by i.id desc")
    fun queue(openOnly: Boolean, before: Long, pageable: org.springframework.data.domain.Pageable): List<Inquiry>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inquiry i where i.id = :id")
    fun lockInquiry(id: Long): Inquiry?

    @Modifying
    @Query("delete from Inquiry i where i.memberId = :memberId")
    fun deleteByMemberId(memberId: Long)
}

@Service
class InquiryService(
    private val inquiries: InquiryRepository,
    private val members: MemberRepository,
    private val clock: Clock,
    private val access: AdminAccess,
) {
    @Transactional
    fun submit(memberId: Long, request: InquiryText): InquiryView {
        val body = request.validated()
        if (members.findByIdForUpdate(memberId)?.deleted != false) throw BusinessException(ErrorCode.UNAUTHORIZED)
        val now = clock.instant()
        if (inquiries.countByMemberIdAndSubmittedAtAfter(memberId, now.minusSeconds(3600)) >= 5) {
            throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "한 시간에 5건까지 문의할 수 있어요. 잠시 후 다시 시도해 주세요.")
        }
        return inquiries.save(Inquiry(memberId = memberId, body = body, submittedAt = now)).view()
    }

    fun mine(memberId: Long) = inquiries.findTop20ByMemberIdOrderByIdDesc(memberId).map { it.view() }

    fun queue(adminId: Long, openOnly: Boolean, before: Long?, preview: Boolean): InquiryPage {
        access.requireAdmin(adminId)
        val limit = if (preview) 3 else 20
        val rows = inquiries.queue(openOnly, before ?: Long.MAX_VALUE, PageRequest.of(0, limit + 1))
        return InquiryPage(rows.take(limit).map {
            if (preview) it.view().copy(body = it.body.take(100), answer = null) else it.view()
        }, rows.size > limit)
    }

    @Transactional
    fun answer(adminId: Long, id: Long, request: InquiryText): InquiryView {
        access.requireAdmin(adminId)
        val inquiry = inquiries.lockInquiry(id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "문의를 찾을 수 없습니다.")
        if (inquiry.answeredAt != null) throw BusinessException(ErrorCode.INVALID_STATE, "이미 답변한 문의입니다. 새로고침해 주세요.")
        inquiry.answer = request.validated()
        inquiry.answeredBy = adminId
        inquiry.answeredAt = clock.instant()
        return inquiry.view()
    }
}

internal fun MemberPrincipal?.requireId() = this?.id ?: throw BusinessException(ErrorCode.UNAUTHORIZED)

@RestController
class InquiryController(private val service: InquiryService) {
    @GetMapping("/api/inquiries")
    fun mine(@AuthenticationPrincipal principal: MemberPrincipal?) =
        ApiResponse.success(service.mine(principal.requireId()))

    @PostMapping("/api/inquiries")
    fun submit(@AuthenticationPrincipal principal: MemberPrincipal?, @RequestBody text: InquiryText) =
        ApiResponse.success(service.submit(principal.requireId(), text))

    @GetMapping("/api/admin/inquiries")
    fun queue(
        @AuthenticationPrincipal principal: MemberPrincipal?,
        @RequestParam(defaultValue = "true") openOnly: Boolean,
        @RequestParam(required = false) before: Long?,
        @RequestParam(defaultValue = "false") preview: Boolean,
    ) = ApiResponse.success(service.queue(principal.requireId(), openOnly, before, preview))

    @PostMapping("/api/admin/inquiries/{id}/answer")
    fun answer(
        @AuthenticationPrincipal principal: MemberPrincipal?, @PathVariable id: Long, @RequestBody text: InquiryText,
    ) = ApiResponse.success(service.answer(principal.requireId(), id, text))
}

data class InquiryPage(val items: List<InquiryView>, val hasMore: Boolean)
