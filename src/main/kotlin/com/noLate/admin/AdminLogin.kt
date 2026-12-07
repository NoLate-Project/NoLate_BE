package com.noLate.admin

import com.noLate.global.common.ApiResponse
import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.member.application.useCase.MemberUseCase
import com.noLate.member.domain.member.LoginType
import com.noLate.member.domain.member.MemberDto
import com.noLate.member.infrastructure.MemberRepository
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

class AdminCredentials(val username: String, val password: String)
class AdminSession(val accessToken: String, val refreshToken: String)

@RestController
class AdminLogin(
    private val members: MemberRepository,
    private val access: AdminAccess,
    private val memberUseCase: MemberUseCase,
) {
    // Resolve the alias server-side. Never accept a member ID from the login form.
    @PostMapping("/api/admin/login")
    @Transactional
    fun login(@RequestBody request: AdminCredentials): ApiResponse<AdminSession> {
        val username = request.username.trim()
        if (username.length !in 1..254 || request.password.isBlank()) invalid()
        val target = when {
            username == "admin" -> access.aliasMemberId?.let(members::findByIdAndDeletedFalse)
            '@' in username -> members.findByEmailAndLoginTypeAndDeletedFalse(username.lowercase(), LoginType.COMMON)
            else -> null
        } ?: invalid()
        val id = target.id ?: invalid()
        if (!access.isAdmin(id) || target.loginType != LoginType.COMMON) invalid()
        val session = try {
            memberUseCase.login(MemberDto(email = target.email, password = request.password))
        } catch (error: BusinessException) {
            if (error.errorCode == ErrorCode.INVALID_CREDENTIALS || error.errorCode == ErrorCode.MEMBER_NOT_FOUND) invalid()
            throw error
        }
        if (session.id != id) invalid()
        return ApiResponse.success(AdminSession(requireNotNull(session.accessToken), requireNotNull(session.refreshToken)))
    }

    private fun invalid(): Nothing =
        throw BusinessException(ErrorCode.INVALID_CREDENTIALS, "아이디 또는 비밀번호를 확인해 주세요.")
}
