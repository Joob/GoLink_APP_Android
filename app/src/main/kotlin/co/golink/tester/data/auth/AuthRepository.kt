package co.golink.tester.data.auth

import co.golink.tester.domain.auth.AuthError
import co.golink.tester.domain.auth.CheckAccountRequest
import co.golink.tester.domain.auth.CheckAccountResponse
import co.golink.tester.domain.auth.ForgotPasswordRequest
import co.golink.tester.domain.auth.LoginRequest
import co.golink.tester.domain.auth.OtpStatus
import co.golink.tester.domain.auth.RegisterRequest
import co.golink.tester.domain.auth.ResetPasswordRequest
import co.golink.tester.domain.auth.ValidateOtpRequest
import co.golink.tester.network.AuthApi
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response

@Singleton
class AuthRepository @Inject constructor(
    private val api: AuthApi,
    private val tokenStore: TokenStore,
    private val errorParser: ApiErrorParser,
    private val e2eKeyManager: co.golink.tester.data.encryption.E2EKeyManager,
    private val sessionTerminator: SessionTerminator,
    private val turnstile: TurnstileChallenge,
) {
    /**
     * Email como o servidor o espera: sem espaços nem caracteres invisíveis
     * (zero-width que alguns teclados/autofill inserem) e em minúsculas — o
     * servidor compara sem distinguir maiúsculas. Sem isto, um email com um
     * carácter invisível dava "conta não encontrada" apesar de existir.
     */
    private fun normalizeEmail(email: String): String =
        email.replace(Regex("[\\s\\u200B-\\u200D\\u2060\\uFEFF]"), "").lowercase()

    /**
     * Faz o pedido e, se o servidor responder 422 "captcha necessário" (ver
     * [TurnstileChallenge.isRequired]), mostra a verificação e repete-o uma vez com o token em
     * `cf_turnstile_token`. Sem essa resposta fica tudo como antes (nenhuma UI a mais). O token
     * é de uso único: cada repetição pede um novo. Cancelar → [AuthError.CaptchaCancelled].
     */
    private suspend fun <T> withCaptcha(call: suspend (captcha: String?) -> Response<T>): Response<T> {
        val first = call(null)
        if (first.code() != 422) return first
        // O corpo de erro só se lê uma vez: lido aqui e reposto para o errorParser.
        val type = first.errorBody()?.contentType()
        val raw = runCatching { first.errorBody()?.string() }.getOrNull().orEmpty()
        if (!TurnstileChallenge.isRequired(first.code(), raw)) return Response.error(first.code(), raw.toResponseBody(type))
        val token = turnstile.requestToken() ?: throw AuthError.CaptchaCancelled()
        return call(token)
    }

    suspend fun checkAccount(email: String): Result<CheckAccountResponse> = runCatching {
        val body = CheckAccountRequest(email = normalizeEmail(email))
        val response = withCaptcha { api.checkAccount(body.copy(cf_turnstile_token = it)) }
        if (!response.isSuccessful) throw errorParser.parse(response)
        response.body() ?: throw AuthError.Unknown("Resposta vazia")
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    suspend fun login(email: String, password: String): Result<Unit> = runCatching {
        val body = LoginRequest(email = normalizeEmail(email), password = password)
        val response = withCaptcha { api.login(body.copy(cf_turnstile_token = it)) }
        if (!response.isSuccessful) throw errorParser.parse(response)
        val token = response.body()?.data?.token
            ?: throw AuthError.Unknown("Sem token na resposta")
        tokenStore.setPendingToken(token)
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    suspend fun register(
        name: String,
        email: String,
        password: String,
        passwordConfirmation: String,
        invitationToken: String? = null,
    /** Devolve se é preciso confirmar o email (null = servidor não indica). */
    ): Result<Boolean?> = runCatching {
        val body = RegisterRequest(
            name = name,
            email = normalizeEmail(email),
            password = password,
            password_confirmation = passwordConfirmation,
            invitation_token = invitationToken,
        )
        val response = withCaptcha { api.register(body.copy(cf_turnstile_token = it)) }
        if (!response.isSuccessful) {
            val parsed = errorParser.parse(response)
            if (response.code() == 401) throw AuthError.RegistrationDisabled(parsed.message ?: "Registo desactivado")
            throw parsed
        }
        response.body()?.data?.requires_verification
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    suspend fun recoverPassword(email: String): Result<Unit> = runCatching {
        val body = ForgotPasswordRequest(email = normalizeEmail(email))
        val response = withCaptcha { api.recoverPassword(body.copy(cf_turnstile_token = it)) }
        if (!response.isSuccessful) throw errorParser.parse(response)
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    suspend fun resetPassword(
        email: String,
        token: String,
        password: String,
        passwordConfirmation: String,
    ): Result<Unit> = runCatching {
        val response = api.resetPassword(
            ResetPasswordRequest(
                email = normalizeEmail(email),
                token = token,
                password = password,
                password_confirmation = passwordConfirmation,
            )
        )
        if (!response.isSuccessful) throw errorParser.parse(response)
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    /** Fetches the invited email for a registration invitation token (null if none). */
    suspend fun getInvitation(token: String): Result<String?> = runCatching {
        val response = api.getInvitation(token)
        if (!response.isSuccessful) throw errorParser.parse(response)
        response.body()?.data?.email
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    suspend fun sendOtp(): Result<Unit> = runCatching {
        val response = api.sendOtp()
        if (response.isSuccessful) return@runCatching
        when (response.code()) {
            // valid_otp_exists: já há um código válido no email → seguir com ele.
            409 -> Unit
            // cooldown_active / rate_limited: nenhum código foi enviado.
            429 -> throw errorParser.parseOtpCooldown(response)
            else -> throw errorParser.parse(response)
        }
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    suspend fun otpStatus(): Result<OtpStatus> = runCatching {
        val response = api.otpStatus()
        if (!response.isSuccessful) throw errorParser.parse(response)
        response.body() ?: throw AuthError.Unknown("Resposta vazia")
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    suspend fun validateOtp(code: String): Result<Unit> = runCatching {
        val response = api.validateOtp(ValidateOtpRequest(otp_code = code))
        if (!response.isSuccessful) {
            // 429: 5 tentativas falhadas seguidas → cooldown imposto pelo servidor.
            if (response.code() == 429) throw errorParser.parseOtpCooldown(response)
            if (response.code() == 422) throw AuthError.OtpInvalid()
            throw errorParser.parse(response)
        }
        tokenStore.markOtpValidated()
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    /**
     * URL do fornecedor para o fluxo da app (Custom Tabs). null se o servidor
     * ainda não conhece o fluxo (não devolve flow = "app_code").
     */
    suspend fun socialiteAppRedirectUrl(
        provider: String,
        state: String,
        codeChallenge: String,
        redirectScheme: String,
    ): Result<String?> = runCatching {
        val response = api.socialiteRedirectApp(provider, state, codeChallenge, redirectScheme, client = "android")
        if (!response.isSuccessful) throw errorParser.parse(response)
        val data = response.body()?.data ?: throw AuthError.Unknown("URL OAuth ausente")
        data.url.takeIf { data.flow == "app_code" }
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    /** Troca o código de uso único (com o code_verifier PKCE) pelo token otp-pending. */
    suspend fun socialiteExchange(code: String, codeVerifier: String, state: String): Result<Unit> = runCatching {
        val response = api.socialiteExchange(
            co.golink.tester.domain.auth.SocialiteExchangeRequest(code = code, code_verifier = codeVerifier, state = state),
        )
        if (!response.isSuccessful) throw errorParser.parse(response)
        val token = response.body()?.token?.takeIf { it.isNotBlank() }
            ?: throw AuthError.Unknown("Sem token na resposta")
        tokenStore.setPendingToken(token)
    }.recoverCatching { throw errorParser.fromThrowable(it) }

    suspend fun logout(): Result<Unit> = runCatching {
        // Melhor esforço com limite: sem rede, sair não pode ficar preso ao timeout do OkHttp.
        val token = tokenStore.token
        val revoked = runCatching {
            kotlinx.coroutines.withTimeoutOrNull(LOGOUT_TIMEOUT_MS) { api.logout() }
        }.getOrNull()?.let { it.isSuccessful || it.code() == 401 } == true
        // Sem resposta: o token continuava válido no servidor até 30 dias.
        if (!revoked && token != null) sessionTerminator.revokeLater(token)
        e2eKeyManager.lock() // limpar a chave privada E2E da memória
        tokenStore.clear() // → SessionTerminator: resto da limpeza
    }

    private companion object {
        const val LOGOUT_TIMEOUT_MS = 3_000L
    }
}
