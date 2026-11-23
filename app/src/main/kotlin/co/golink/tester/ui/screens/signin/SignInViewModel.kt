package co.golink.tester.ui.screens.signin

import co.golink.tester.ui.i18n.tr
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.golink.tester.data.auth.AuthRepository
import co.golink.tester.data.config.ConfigRepository
import co.golink.tester.domain.auth.AuthError
import co.golink.tester.domain.config.SocialLogins
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SignInUiState(
    val email: String = "",
    val password: String = "",
    val showPassword: Boolean = false,
    val isLoading: Boolean = false,
    val error: String? = null,
    val emailError: String? = null,
    val passwordError: String? = null,
    val socialLogins: SocialLogins = SocialLogins(),
    val registrationAllowed: Boolean = true,
    val loginSucceeded: Boolean = false,
    val passkeyLoading: Boolean = false,
)

@HiltViewModel
class SignInViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val configRepository: ConfigRepository,
    private val passkeyRepository: co.golink.tester.data.auth.PasskeyRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(SignInUiState())
    val state: StateFlow<SignInUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            configRepository.load().onSuccess { cfg ->
                _state.update {
                    it.copy(
                        socialLogins = cfg.social_logins ?: SocialLogins(),
                        registrationAllowed = cfg.registration?.isAllowed ?: true,
                    )
                }
            }
        }
    }

    fun onEmail(value: String) = _state.update { it.copy(email = value.trim(), emailError = null, error = null) }
    fun onPassword(value: String) = _state.update { it.copy(password = value, passwordError = null, error = null) }
    fun togglePasswordVisibility() = _state.update { it.copy(showPassword = !it.showPassword) }

    fun login() {
        val s = _state.value
        if (s.email.isBlank()) {
            _state.update { it.copy(emailError = "Email obrigatório".tr()) }; return
        }
        if (s.password.isBlank()) {
            _state.update { it.copy(passwordError = "Password obrigatória".tr()) }; return
        }
        _state.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            authRepository.login(s.email, s.password)
                .onSuccess {
                    _state.update { it.copy(isLoading = false, loginSucceeded = true) }
                }
                .onFailure { t ->
                    // Verificação (Turnstile) fechada pelo utilizador: volta ao formulário sem erro.
                    _state.update { it.copy(isLoading = false, error = if (t is AuthError.CaptchaCancelled) null else readableError(t)) }
                }
        }
    }

    /** Entrar com passkey: sem email nem OTP — o gate segue logo para a Home. */
    fun passkeyLogin(activity: android.content.Context) {
        if (_state.value.passkeyLoading || _state.value.isLoading) return
        _state.update { it.copy(passkeyLoading = true, error = null) }
        viewModelScope.launch {
            passkeyRepository.signIn(activity)
                .onSuccess { _state.update { it.copy(passkeyLoading = false, loginSucceeded = true) } }
                .onFailure { t ->
                    _state.update {
                        it.copy(
                            passkeyLoading = false,
                            error = if (t is co.golink.tester.data.auth.PasskeyError.Cancelled) null else passkeyError(t),
                        )
                    }
                }
        }
    }

    private fun passkeyError(t: Throwable): String = when (t) {
        is co.golink.tester.data.auth.PasskeyError.NoPasskey -> "Não há passkeys para esta app neste aparelho".tr()
        is co.golink.tester.data.auth.PasskeyError.UnknownOnServer -> t.message.orEmpty().tr()
        is co.golink.tester.data.auth.PasskeyError -> "Passkey indisponível neste aparelho".tr()
        is AuthError.InvalidCredentials -> "A passkey não foi aceite. Tenta de novo ou usa a password.".tr()
        else -> readableError(t)
    }

    private fun readableError(t: Throwable): String = when (t) {
        is AuthError.InvalidCredentials -> "Email ou password incorrectos".tr()
        is AuthError.AccountNotFound -> "Conta não encontrada".tr()
        is AuthError.Validation -> co.golink.tester.ui.i18n.ServerMessages.localize(t.fields.values.firstOrNull()?.firstOrNull() ?: t.message) ?: "Dados inválidos".tr()
        is AuthError.Network -> "Falha de rede".tr()
        is AuthError -> co.golink.tester.ui.i18n.ServerMessages.localize(t.message) ?: "Erro".tr()
        else -> co.golink.tester.ui.i18n.ServerMessages.localize(t.message) ?: "Erro inesperado".tr()
    }
}
