package co.golink.tester.ui.screens.browse

import co.golink.tester.data.encryption.E2EKeyManager
import co.golink.tester.data.encryption.E2EShareService
import co.golink.tester.data.share.ShareRepository
import co.golink.tester.domain.browse.BrowseItem
import co.golink.tester.domain.browse.ShareInfo
import co.golink.tester.network.UserEncryptionApi
import co.golink.tester.ui.i18n.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Fluxo da folha de partilha, comum aos Ficheiros, ao visualizador e aos
 * backups do telemóvel (antes eram três cópias, e só os Ficheiros anexavam a
 * chave E2E ao link). Uma instância por ViewModel: [bind] no init.
 *
 * Erros ficam em [ShareDialogUiState.error] para aparecerem DENTRO da folha —
 * um snackbar no ecrã por trás não se via.
 */
class ShareController @Inject constructor(
    private val shareRepository: ShareRepository,
    private val e2eKeys: E2EKeyManager,
    private val e2eShareService: E2EShareService,
    private val encryptionApi: UserEncryptionApi,
) {
    private val _state = MutableStateFlow<ShareDialogUiState?>(null)
    val state: StateFlow<ShareDialogUiState?> = _state.asStateFlow()

    private lateinit var scope: CoroutineScope
    private var onToast: (String) -> Unit = {}
    private var onChanged: (itemId: String, share: ShareInfo?) -> Unit = { _, _ -> }

    /** [onChanged]: partilha criada/alterada/revogada (null) — para a listagem se atualizar. */
    fun bind(scope: CoroutineScope, onToast: (String) -> Unit, onChanged: (itemId: String, share: ShareInfo?) -> Unit) {
        this.scope = scope
        this.onToast = onToast
        this.onChanged = onChanged
    }

    fun open(item: BrowseItem) {
        _state.value = ShareDialogUiState(item = item, share = item.share)
        scope.launch { attachKeyFragment() }
    }

    fun close() { _state.value = null }

    fun create(
        password: String?,
        permission: String?,
        expirationMinutes: Int?,
        downloadLimit: Int?,
        viewLimit: Int?,
        emails: List<String> = emptyList(),
    ) {
        val current = _state.value ?: return
        _state.value = current.copy(isWorking = true, error = null, notice = null)
        scope.launch {
            // Os emails NÃO vão no pedido de criação: o servidor enviaria o link
            // sem a chave (#k=). Envia-se depois, com o link completo (como na web).
            shareRepository.create(current.item, password, permission, expirationMinutes, downloadLimit, viewLimit, null)
                .onSuccess { info ->
                    _state.update { it?.copy(share = info, isWorking = false) }
                    onToast("Partilha criada".tr())
                    onChanged(current.item.id, info)
                    attachKeyFragment()
                    if (emails.isNotEmpty()) sendEmail(emails)
                }
                .onFailure { t -> fail(t) }
        }
    }

    fun update(password: String?, permission: String?, expirationMinutes: Int?, downloadLimit: Int?, viewLimit: Int?, protected: Boolean) {
        val current = _state.value ?: return
        val token = current.share?.token ?: return
        _state.value = current.copy(isWorking = true, error = null, notice = null)
        scope.launch {
            shareRepository.update(
                token = token,
                protected = protected,
                password = password?.takeIf { it.isNotBlank() },
                permission = permission,
                expirationMinutes = expirationMinutes,
                downloadLimit = downloadLimit,
                viewLimit = viewLimit,
                passwordTipAllowed = current.share?.passwordTipAllowed ?: false,
                passwordTip = current.share?.passwordTip,
            )
                .onSuccess { info ->
                    _state.update { it?.copy(share = info, isWorking = false, savedTick = it.savedTick + 1) }
                    onToast("Partilha actualizada".tr())
                    onChanged(current.item.id, info)
                    // O servidor devolve o link sem #k= (nunca conhece a chave): sem
                    // re-anexar, o link mostrado/copiado depois de guardar não decifrava.
                    // A chave é a MESMA de sempre (cofre do dono) — o link não muda.
                    attachKeyFragment()
                }
                .onFailure { t -> fail(t) }
        }
    }

    fun revoke() {
        val current = _state.value ?: return
        val token = current.share?.token ?: return
        _state.value = current.copy(isWorking = true, error = null, notice = null)
        scope.launch {
            shareRepository.revoke(token)
                .onSuccess {
                    _state.value = null
                    onToast("Partilha revogada".tr())
                    onChanged(current.item.id, null)
                }
                .onFailure { t -> fail(t) }
        }
    }

    fun fetchQrCode() {
        val token = _state.value?.share?.token ?: return
        _state.update { it?.copy(loadingQr = true) }
        scope.launch {
            shareRepository.qrCode(token)
                .onSuccess { svg -> _state.update { it?.copy(qrSvg = svg, loadingQr = false) } }
                .onFailure { _state.update { it?.copy(loadingQr = false) } }
        }
    }

    fun setEmailDialogVisible(visible: Boolean) {
        _state.update { it?.copy(emailDialogVisible = visible) }
    }

    /**
     * O servidor envia o email (como na web) com o link completo. Item que
     * precisa de chave e link ainda sem #k= → recusa: o destinatário receberia
     * um link que não abre.
     */
    fun sendEmail(emails: List<String>) {
        val current = _state.value ?: return
        val share = current.share ?: return
        if (emails.isEmpty()) return
        val link = share.link
        val keyed = link?.contains("#k=") == true
        if (needsShareKey(current.item) && !keyed) {
            _state.update {
                it?.copy(
                    emailDialogVisible = false,
                    notice = null,
                    error = "Desbloqueia a encriptação para enviar este link por email — sem a chave o destinatário não o consegue abrir.".tr(),
                )
            }
            return
        }
        _state.update { it?.copy(sendingEmail = true, emailDialogVisible = false, error = null, notice = null) }
        scope.launch {
            shareRepository.sendByEmail(share.token, emails, link.takeIf { keyed })
                .onSuccess {
                    val msg = if (emails.size == 1) "Email enviado para %s".tr().format(emails.first())
                    else "Email enviado a %d destinatários".tr().format(emails.size)
                    _state.update { it?.copy(sendingEmail = false, notice = msg) }
                    onToast("Email enviado".tr())
                }
                .onFailure { t -> _state.update { it?.copy(sendingEmail = false, error = message(t)) } }
        }
    }

    private fun fail(t: Throwable) {
        _state.update { it?.copy(isWorking = false, error = message(t)) }
    }

    private fun message(t: Throwable): String = when {
        t is java.io.IOException -> "Sem ligação. Verifica a rede e tenta de novo.".tr()
        t.message.orEmpty().startsWith("HTTP 403") -> "Não tens permissão para partilhar este item".tr()
        else -> t.message?.takeIf { it.isNotBlank() } ?: "Não foi possível concluir. Tenta de novo.".tr()
    }

    /**
     * E2E: a chave tem de viajar no fragmento (#k=) do link de partilha —
     * nunca chega ao servidor. Sem isto o destinatário recebia ciphertext que não
     * conseguia abrir (igual ao CopyShareLink da Web). Ficheiro ou pasta: uma
     * chave da partilha que abre as data keys registadas no token.
     */
    private suspend fun attachKeyFragment() {
        val st = _state.value ?: return
        val share = st.share ?: return
        val link = share.link ?: return
        val item = st.item
        if (!needsShareKey(item) || !e2eKeys.isUnlocked || link.contains("#k=")) return
        _state.update { it?.copy(keyPending = true) }
        try {
            runCatching {
                val result = when (item) {
                    is BrowseItem.File -> {
                        val wrapped = encryptionApi.fileKey(item.id).body()?.wrapped_data_key ?: return@runCatching
                        // Regista também o nome cifrado com esta chave: sem isso
                        // o visitante do link vê o placeholder ('•').
                        e2eShareService.buildFileShareFragment(item.id, share.token, wrapped, item.name)
                    }
                    is BrowseItem.Folder -> e2eShareService.buildFolderShareFragment(item.id, share.token)
                }
                // Chave desta partilha irrecuperável e já há links lá fora:
                // cunhar uma nova matava-os — avisa-se em vez disso.
                if (result.keyLost) {
                    _state.update { it?.copy(error = "A chave desta partilha só existe no dispositivo onde criaste o link. Abre a conta lá uma vez para a recuperar — senão, revoga e volta a partilhar (o link antigo deixa de funcionar).".tr()) }
                }
                val fragment = result.fragment ?: return@runCatching
                _state.update { cur ->
                    val s = cur?.share
                    // Só na mesma partilha e uma única vez (guardar duas vezes seguidas).
                    if (s == null || s.token != share.token || s.link == null || s.link.contains("#k=")) cur
                    else cur.copy(share = s.copy(link = s.link + fragment))
                }
            }
        } finally {
            _state.update { it?.copy(keyPending = false) }
        }
    }

    companion object {
        /** Item cuja partilha precisa de chave no link (pasta ou ficheiro cifrado) — como na web. */
        fun needsShareKey(item: BrowseItem): Boolean =
            item is BrowseItem.Folder || (item as? BrowseItem.File)?.encrypted == true
    }
}
