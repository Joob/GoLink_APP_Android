package co.golink.tester.ui.screens.register

import co.golink.tester.ui.i18n.tr
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.golink.tester.data.auth.AuthRepository
import co.golink.tester.data.config.ConfigRepository
import co.golink.tester.domain.auth.AuthError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RegisterUiState(
    val name: String = "",
    val email: String = "",
    val password: String = "",
    val passwordConfirmation: String = "",
    val invitationToken: String = "",
    val emailLocked: Boolean = false,
    val invitationLoading: Boolean = false,
    /** Falha ao carregar o convite (não é limpo ao escrever, ao contrário de `error`). */
    val invitationError: String? = null,
    /** Convite inexistente/usado/expirado (404): o registo fica bloqueado. */
    val invitationInvalid: Boolean = false,
    val isLoading: Boolean = false,
    val error: String? = null,
    val fieldErrors: Map<String, String> = emptyMap(),
    val requiresVerification: Boolean = false,
    val success: Boolean = false,
)

@HiltViewModel
class RegisterViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val configRepository: ConfigRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(RegisterUiState())
    val state: StateFlow<RegisterUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            configRepository.load().onSuccess { cfg ->
                _state.update {
                    it.copy(requiresVerification = cfg.registration?.requiresVerification ?: false)
                }
            }
        }
    }

    private var invitationInitialized = false

    /** Registo aberto por link de convite: o campo do código fica escondido. */
    private var invitedFlow = false

    /** Nova tentativa após falha de rede (um convite inválido não se repete). */
    fun retryInvitation() {
        val s = _state.value
        if (s.invitationInvalid || s.invitationLoading || s.invitationToken.isBlank()) return
        invitationInitialized = false
        _state.update { it.copy(invitationError = null) }
        initInvitation(s.invitationToken)
    }

    /** Loads the invited email for a registration invitation token and locks the field. */
    fun initInvitation(token: String) {
        if (invitationInitialized || token.isBlank()) return
        invitationInitialized = true
        invitedFlow = true
        _state.update { it.copy(invitationToken = token, invitationLoading = true) }
        viewModelScope.launch {
            authRepository.getInvitation(token)
                .onSuccess { email ->
                    _state.update {
                        it.copy(
                            invitationLoading = false,
                            email = email ?: it.email,
                            emailLocked = !email.isNullOrBlank(),
                        )
                    }
                }
                .onFailure { t ->
                    val invalid = t is AuthError.AccountNotFound
                    _state.update {
                        it.copy(
                            invitationLoading = false,
                            invitationInvalid = invalid,
                            invitationError = if (invalid) {
                                "Este convite é inválido, já foi usado ou expirou.".tr()
                            } else {
                                "Não foi possível carregar o convite. Verifica a ligação e tenta de novo.".tr()
                            },
                        )
                    }
                }
        }
    }

    fun onName(v: String) = _state.update { it.copy(name = v, fieldErrors = it.fieldErrors - "name", error = null) }
    fun onEmail(v: String) = _state.update { it.copy(email = v.trim(), fieldErrors = it.fieldErrors - "email", error = null) }
    fun onPassword(v: String) = _state.update { it.copy(password = v, fieldErrors = it.fieldErrors - "password", error = null) }
    fun onPasswordConfirmation(v: String) = _state.update { it.copy(passwordConfirmation = v, fieldErrors = it.fieldErrors - "password_confirmation", error = null) }
    fun onInvitationToken(v: String) = _state.update { it.copy(invitationToken = v) }

    fun submit() {
        val s = _state.value
        if (s.invitationInvalid) return
        val errors = mutableMapOf<String, String>()
        if (s.name.isBlank()) errors["name"] = "Nome obrigatório".tr()
        if (s.email.isBlank()) errors["email"] = "Email obrigatório".tr()
        if (s.password.length < 8) errors["password"] = "Mínimo 8 caracteres".tr()
        if (s.password != s.passwordConfirmation) errors["password_confirmation"] = "Não coincide".tr()
        if (errors.isNotEmpty()) {
            _state.update { it.copy(fieldErrors = errors) }
            return
        }
        _state.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            authRepository.register(
                name = s.name.trim(),
                email = s.email.trim(),
                password = s.password,
                passwordConfirmation = s.passwordConfirmation,
                invitationToken = s.invitationToken.takeIf { it.isNotBlank() },
            )
                .onSuccess { requires ->
                    _state.update {
                        it.copy(isLoading = false, success = true, requiresVerification = requires ?: it.requiresVerification)
                    }
                }
                .onFailure { t ->
                    when (t) {
                        is AuthError.Validation -> _state.update {
                            // Erros em chaves sem campo visível (token do convite, turnstile…) vão para `error`.
                            val visible = buildSet {
                                addAll(listOf("name", "email", "password", "password_confirmation"))
                                if (!invitedFlow) add("invitation_token")
                            }
                            val hidden = t.fields.filterKeys { k -> k !in visible }
                            it.copy(
                                isLoading = false,
                                fieldErrors = t.fields.mapValues { (_, msgs) -> co.golink.tester.ui.i18n.ServerMessages.localize(msgs.firstOrNull()).orEmpty() },
                                error = when {
                                    hidden.isNotEmpty() -> co.golink.tester.ui.i18n.ServerMessages.localize(hidden.values.first().firstOrNull())
                                        ?: co.golink.tester.ui.i18n.ServerMessages.localize(t.message)
                                    t.fields.isEmpty() -> co.golink.tester.ui.i18n.ServerMessages.localize(t.message)
                                    else -> null
                                },
                            )
                        }
                        is AuthError.RegistrationDisabled -> _state.update {
                            it.copy(isLoading = false, error = co.golink.tester.ui.i18n.ServerMessages.localize(t.message))
                        }
                        // Verificação (Turnstile) fechada pelo utilizador: volta ao formulário sem erro.
                        is AuthError.CaptchaCancelled -> _state.update { it.copy(isLoading = false) }
                        else -> _state.update { it.copy(isLoading = false, error = co.golink.tester.ui.i18n.ServerMessages.localize(t.message)) }
                    }
                }
        }
    }
}
