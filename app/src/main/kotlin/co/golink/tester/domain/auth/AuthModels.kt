package co.golink.tester.domain.auth

import kotlinx.serialization.Serializable

@Serializable
data class LoginRequest(
    val email: String,
    val password: String,
    /** Token do Turnstile: só vai quando o servidor o pediu (422) — ver TurnstileChallenge. */
    val cf_turnstile_token: String? = null,
)

@Serializable
data class RegisterRequest(
    val name: String,
    val email: String,
    val password: String,
    val password_confirmation: String,
    val invitation_token: String? = null,
    val cf_turnstile_token: String? = null,
)

@Serializable
data class CheckAccountRequest(
    val email: String,
    val cf_turnstile_token: String? = null,
)

@Serializable
data class CheckAccountResponse(
    val verified: Boolean? = null,
    val oauth_provider: String? = null,
    val language: String? = null,
    val name: String? = null,
    val avatar: String? = null,
)

@Serializable
data class ForgotPasswordRequest(
    val email: String,
    val cf_turnstile_token: String? = null,
)

@Serializable
data class ResetPasswordRequest(
    val email: String,
    val token: String,
    val password: String,
    val password_confirmation: String,
)

@Serializable
data class InvitationData(
    val email: String? = null,
)

@Serializable
data class ValidateOtpRequest(
    val otp_code: String,
)

@Serializable
data class ApiEnvelope<T>(
    val type: String? = null,
    val message: String? = null,
    val data: T? = null,
)

@Serializable
data class RegisterData(
    /** null em servidores antigos: a app usa a config. */
    val requires_verification: Boolean? = null,
)

@Serializable
data class LoginData(
    val token: String,
)

@Serializable
data class SocialiteUrl(
    val url: String,
    /** "app_code" quando o servidor aceitou o fluxo da app (Custom Tabs + código). */
    val flow: String? = null,
)

@Serializable
data class SocialiteExchangeRequest(
    val code: String,
    val code_verifier: String,
    val state: String,
)

@Serializable
data class PendingTokenResponse(
    val token: String? = null,
    val name: String? = null,
    val avatar: String? = null,
)

@Serializable
data class OtpStatus(
    val attempts_used: Int = 0,
    val is_in_cooldown: Boolean = false,
    val remaining_cooldown: Long = 0,
    val is_otp_valid: Boolean = false,
    val remaining_validity: Long = 0,
    val can_send_otp: Boolean = true,
    val remaining_wait: Long = 0,
)

@Serializable
data class ErrorBody(
    val type: String? = null,
    val message: String? = null,
    val errors: Map<String, List<String>>? = null,
    // Erros do fluxo OTP: mensagem em `otp_code` e, no cooldown (429), os
    // segundos que faltam para poder tentar de novo.
    val otp_code: String? = null,
    val remaining_cooldown: Int? = null,
    // rate_limited no envio do código (429).
    val remaining_wait: Int? = null,
)
