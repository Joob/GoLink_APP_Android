package co.golink.tester.data.auth

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Verificação Turnstile a pedido do servidor. O cabeçalho X-GoLink-Client deixou de bastar para
 * dispensar as apps do captcha (qualquer script o envia): entrar, registo, recuperar password e
 * a verificação de conta podem responder 422 "captcha necessário". Quem faz o pedido
 * (AuthRepository.withCaptcha) pede aqui um token; a UI (TurnstileChallengeHost, na MainActivity)
 * mostra a página /turnstile-embed e entrega-o. Os tokens são de uso único: um por pedido repetido.
 */
@Singleton
class TurnstileChallenge @Inject constructor() {
    private val mutex = Mutex()
    private val _pending = MutableStateFlow<CompletableDeferred<String?>?>(null)

    /** Pedido à espera de token (null = nada para mostrar). Cada pedido é um objeto novo. */
    val pending: StateFlow<CompletableDeferred<String?>?> = _pending.asStateFlow()

    /** Suspende até haver token; null se o utilizador cancelou. Um desafio de cada vez. */
    suspend fun requestToken(): String? = mutex.withLock {
        val request = CompletableDeferred<String?>()
        _pending.value = request
        try {
            request.await()
        } finally {
            // Também quando quem pediu foi cancelado (saiu do ecrã): a janela fecha-se.
            _pending.value = null
        }
    }

    fun deliver(token: String) {
        if (token.isNotBlank()) _pending.value?.complete(token)
    }

    fun cancel() {
        _pending.value?.complete(null)
    }

    companion object {
        /** Campo do corpo JSON onde o token segue no pedido repetido. */
        const val FIELD = "cf_turnstile_token"

        private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

        /**
         * O corpo de um 422 pede captcha? Duas formas: `{"code":"captcha_required"}` (login e
         * user/check) ou erro de validação do Laravel com a chave `cf_turnstile_token` em `errors`
         * (registo, recuperar password, contacto).
         */
        fun isRequired(httpCode: Int, body: String): Boolean {
            if (httpCode != 422 || body.isBlank()) return false
            val root = runCatching { lenient.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return false
            if ((root["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content == "captcha_required") return true
            return (root["errors"] as? JsonObject)?.containsKey(FIELD) == true
        }
    }
}
