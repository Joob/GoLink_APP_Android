package co.golink.tester.network.interceptors

import co.golink.tester.data.encryption.E2ESetupSignal
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Interceptor
import okhttp3.Response

/**
 * E2E obrigatório: uma conta sem chaves recebe 409 `e2e_setup_required` em
 * quase toda a API. Avisa o gate para pedir a configuração (pelo `type`: o 409
 * também serve conflitos de versão e "já configurado").
 */
@Singleton
class E2ESetupInterceptor @Inject constructor(
    private val signal: E2ESetupSignal,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (response.code == 409 && isSetupRequired(runCatching { response.peekBody(PEEK_LIMIT).string() }.getOrDefault(""))) {
            signal.raise()
        }
        return response
    }

    internal companion object {
        fun isSetupRequired(body: String): Boolean = body.contains(TYPE)

        private const val PEEK_LIMIT = 4L * 1024L
        private const val TYPE = "e2e_setup_required"
    }
}
