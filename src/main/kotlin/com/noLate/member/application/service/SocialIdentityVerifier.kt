package com.noLate.member.application.service

import com.noLate.admin.ApiUsage
import com.noLate.admin.ProviderCall
import com.noLate.admin.observeCalls
import com.fasterxml.jackson.databind.JsonNode
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.jwk.source.RemoteJWKSet
import com.nimbusds.jose.proc.JWSVerificationKeySelector
import com.nimbusds.jose.proc.SecurityContext
import com.nimbusds.jwt.proc.DefaultJWTProcessor
import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.member.domain.member.LoginType
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration
import java.time.Instant

/**
 * SNS SDK가 클라이언트에서 돌려준 프로필 값은 인증 근거로 사용하지 않는다.
 * 공급자가 서명했거나 공급자 API가 직접 확인한 토큰만 받아 서버에서 subject를 도출한다.
 */
@Component
class SocialIdentityVerifier(
    @Value("\${auth.social.apple.audiences:}") appleAudiences: String,
    @Value("\${auth.social.kakao.app-id:}") private val kakaoAppId: String,
    apiUsage: ApiUsage? = null,
) {
    private val allowedAppleAudiences = appleAudiences.split(',')
        .map(String::trim)
        .filter(String::isNotBlank)
        .toSet()

    private val requestFactory = JdkClientHttpRequestFactory(
        HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()
    ).apply { setReadTimeout(READ_TIMEOUT) }

    private val kakaoClient = RestClient.builder()
        .observeCalls(apiUsage, ProviderCall.KAKAO_TOKEN)
        .baseUrl("https://kapi.kakao.com")
        .requestFactory(requestFactory)
        .build()
    private val naverClient = RestClient.builder()
        .observeCalls(apiUsage, ProviderCall.NAVER_PROFILE)
        .baseUrl("https://openapi.naver.com")
        .requestFactory(requestFactory)
        .build()

    private val appleProcessor = DefaultJWTProcessor<SecurityContext>().apply {
        @Suppress("DEPRECATION")
        val jwkSource: JWKSource<SecurityContext> = RemoteJWKSet(URI(APPLE_JWKS_URL).toURL())
        jwsKeySelector = JWSVerificationKeySelector(JWSAlgorithm.RS256, jwkSource)
    }

    fun verify(
        loginType: LoginType,
        providerToken: String?,
        nonce: String? = null,
    ): VerifiedSocialIdentity {
        val token = providerToken?.trim()?.takeIf(String::isNotBlank)
            ?: throw BusinessException(ErrorCode.INVALID_CREDENTIALS, "간편 로그인 정보를 확인하지 못했어요. 다시 시도해 주세요.")

        return try {
            when (loginType) {
                LoginType.KAKAO -> verifyKakao(token)
                LoginType.NAVER -> verifyNaver(token)
                LoginType.APPLE -> verifyApple(token, nonce)
                LoginType.COMMON, LoginType.GOOGLE -> throw BusinessException(
                    ErrorCode.INVALID_INPUT,
                    "선택한 간편 로그인을 사용할 수 없어요.",
                )
            }
        } catch (exception: BusinessException) {
            throw exception
        } catch (_: Exception) {
            // 공급자 오류 세부 정보와 토큰을 응답/로그로 노출하지 않는다.
            throw BusinessException(ErrorCode.INVALID_CREDENTIALS, "간편 로그인을 확인하지 못했어요. 다시 시도해 주세요.")
        }
    }

    private fun verifyKakao(token: String): VerifiedSocialIdentity {
        val tokenInfo = kakaoClient.get()
            .uri("/v1/user/access_token_info")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .retrieve()
            .body(JsonNode::class.java)
            ?: invalidSocialProof()
        val subject = tokenInfo.path("id").asText().takeIf(String::isNotBlank)
            ?: invalidSocialProof()
        val tokenAppId = tokenInfo.path("app_id").asText()
        // 카카오 Native App Key는 앱에 포함되는 공개 식별자라 서버가 숫자 앱 ID를 별도로
        // 보유하지 않아도 토큰 자체는 카카오 API로 검증할 수 있다. 서버 앱 ID를 설정한
        // 환경에서는 추가로 대상 앱까지 일치시켜 허용 범위를 좁힌다.
        if (!isTrustedKakaoApp(tokenAppId, kakaoAppId)) {
            invalidSocialProof()
        }
        if (tokenInfo.path("expires_in").asLong(0) <= 0) invalidSocialProof()

        val user = kakaoClient.get()
            .uri("/v2/user/me")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .retrieve()
            .body(JsonNode::class.java)
            ?: invalidSocialProof()
        if (user.path("id").asText() != subject) invalidSocialProof()
        val account = user.path("kakao_account")
        val profile = account.path("profile")
        return VerifiedSocialIdentity(
            subject = subject,
            email = account.path("email").asText().takeIf(String::isNotBlank),
            name = profile.path("nickname").asText().takeIf(String::isNotBlank),
        )
    }

    private fun verifyNaver(token: String): VerifiedSocialIdentity {
        val root = naverClient.get()
            .uri("/v1/nid/me")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .retrieve()
            .body(JsonNode::class.java)
            ?: invalidSocialProof()
        if (root.path("resultcode").asText() != "00") invalidSocialProof()
        val profile = root.path("response")
        return VerifiedSocialIdentity(
            subject = profile.path("id").asText().takeIf(String::isNotBlank) ?: invalidSocialProof(),
            email = profile.path("email").asText().takeIf(String::isNotBlank),
            name = profile.path("name").asText().takeIf(String::isNotBlank)
                ?: profile.path("nickname").asText().takeIf(String::isNotBlank),
        )
    }

    private fun verifyApple(identityToken: String, nonce: String?): VerifiedSocialIdentity {
        if (allowedAppleAudiences.isEmpty()) {
            throw BusinessException(ErrorCode.INVALID_STATE, "Apple 로그인을 지금 사용할 수 없어요. 잠시 후 다시 시도해 주세요.")
        }
        val claims = appleProcessor.process(identityToken, null)
        if (claims.issuer != APPLE_ISSUER) invalidSocialProof()
        val verifiedAudience = claims.audience.firstOrNull(allowedAppleAudiences::contains)
            ?: invalidSocialProof()
        if (claims.expirationTime?.toInstant()?.isAfter(Instant.now()) != true) invalidSocialProof()
        if (claims.issueTime?.toInstant()?.isAfter(Instant.now().plusSeconds(60)) == true) invalidSocialProof()
        if (!nonce.isNullOrBlank() && claims.getStringClaim("nonce") != nonce) invalidSocialProof()

        return VerifiedSocialIdentity(
            subject = claims.subject?.takeIf(String::isNotBlank) ?: invalidSocialProof(),
            email = claims.getStringClaim("email")?.takeIf(String::isNotBlank),
            name = null,
            audience = verifiedAudience,
        )
    }

    private fun invalidSocialProof(): Nothing =
        throw BusinessException(ErrorCode.INVALID_CREDENTIALS, "간편 로그인 정보를 확인하지 못했어요. 다시 시도해 주세요.")

    private companion object {
        const val APPLE_ISSUER = "https://appleid.apple.com"
        const val APPLE_JWKS_URL = "https://appleid.apple.com/auth/keys"
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(3)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(5)
    }
}

data class VerifiedSocialIdentity(
    val subject: String,
    val email: String?,
    val name: String?,
    /** Apple code exchange must use the exact audience/client-id proved by the signed ID token. */
    val audience: String? = null,
)

internal fun isTrustedKakaoApp(tokenAppId: String, configuredAppId: String): Boolean =
    tokenAppId.isNotBlank() && (configuredAppId.isBlank() || tokenAppId == configuredAppId)
