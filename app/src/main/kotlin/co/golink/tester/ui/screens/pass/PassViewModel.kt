package co.golink.tester.ui.screens.pass

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.golink.tester.data.pass.PassAttachment
import co.golink.tester.data.pass.PassBiometricStore
import co.golink.tester.data.pass.PassClipboard
import co.golink.tester.data.pass.PassConflictException
import co.golink.tester.data.pass.PassCrypto
import co.golink.tester.data.pass.PassDraft
import co.golink.tester.data.pass.PassHttpException
import co.golink.tester.data.pass.PassImageSession
import co.golink.tester.data.pass.PassImageUploadException
import co.golink.tester.data.pass.PassImages
import co.golink.tester.data.pass.PassImportException
import co.golink.tester.data.pass.PassImporters
import co.golink.tester.data.pass.PassItem
import co.golink.tester.data.pass.PassLimitException
import co.golink.tester.data.pass.PassPrefs
import co.golink.tester.data.pass.PassRepository
import co.golink.tester.data.pass.PassSettings
import co.golink.tester.data.pass.PassState
import co.golink.tester.ui.i18n.pt
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.crypto.Cipher
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Ficheiro de importação lido: rascunhos prontos, ou export cifrado à espera da password. */
sealed interface PassImportFile {
    data class Ready(val drafts: List<PassDraft>) : PassImportFile
    data class NeedsPassword(val json: JsonObject) : PassImportFile
}

/** 422 de quota do cofre (pelo `code`) → mensagem própria; null se não for. */
fun passQuotaMessage(e: Throwable?): String? = when ((e as? PassHttpException)?.takeIf { it.status == 422 }?.code) {
    "pass_quota" -> pt("quota_full")
    "pass_item_too_large" -> pt("item_too_large")
    else -> null
}

@HiltViewModel
class PassViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repo: PassRepository,
    private val clipboard: PassClipboard,
    val prefs: PassPrefs,
    val bio: PassBiometricStore,
    private val lockManager: co.golink.tester.data.settings.AppLockManager,
    session: co.golink.tester.data.auth.SessionManager,
) : ViewModel() {
    val state: StateFlow<PassState> = repo.state

    /** O que a conta tem para o step-up: password (não social) e/ou passkeys. */
    data class StepUpAccount(val socialite: Boolean = false, val hasPasskeys: Boolean = false)

    val stepUpAccount: StateFlow<StepUpAccount> = session.state
        .map { state ->
            val user = (state as? co.golink.tester.data.auth.AuthState.Authenticated)?.user
            StepUpAccount(socialite = user?.socialiteAccount == true, hasPasskeys = user?.hasPasskeys == true)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, StepUpAccount())

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _bioEnabled = MutableStateFlow(bio.enabled)
    val bioEnabled: StateFlow<Boolean> = _bioEnabled.asStateFlow()
    private val _blockScreens = MutableStateFlow(prefs.blockScreens)
    val blockScreens: StateFlow<Boolean> = _blockScreens.asStateFlow()

    /** Passwords geradas nesta sessão (só em memória). */
    val recentGenerated = MutableStateFlow<List<String>>(emptyList())

    fun toast(text: String) { _toast.value = text }
    fun consumeToast() { _toast.value = null }

    fun load() = viewModelScope.launch { repo.load() }
    fun retry() = viewModelScope.launch { repo.load(force = true) }
    suspend fun sync() = repo.sync()
    fun touch() = repo.touch()
    fun checkIdle() = repo.checkIdle()
    fun lock() = repo.lock()
    fun hasKey() = repo.hasKey

    /** Câmara / seletor de imagens: voltar deles não pede o PIN da app. */
    fun expectExternal() = lockManager.expectExternalReturn()

    private fun fail(e: Throwable) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        toast(if (e is PassConflictException) pt("conflict") else passQuotaMessage(e) ?: pt("error"))
    }

    private fun run(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() } catch (e: Exception) { fail(e) }
    }

    // ---- Desbloquear ---------------------------------------------------------

    suspend fun unlockWithSecret(secret: String): Boolean = runCatching { repo.unlockWithSecret(secret) }.getOrDefault(false)

    /** Depois do BiometricPrompt: abre a K e o cofre. */
    fun unlockWithBiometric(cipher: Cipher, onFail: () -> Unit) = viewModelScope.launch {
        val key = bio.open(cipher)
        val ok = key != null && runCatching { repo.unlockWithKey(key) }.getOrDefault(false)
        if (!ok) {
            // A K guardada já não abre o cofre (cofre recriado): desliga e pede a passphrase.
            if (key != null) { bio.clear(); _bioEnabled.value = false }
            onFail()
        }
    }

    fun enableBiometric(cipher: Cipher) {
        val key = repo.currentKey() ?: return
        runCatching { bio.store(cipher, key) }.onSuccess { _bioEnabled.value = true }.onFailure { toast(pt("error")) }
        key.fill(0)
    }

    fun disableBiometric() { bio.clear(); _bioEnabled.value = false }

    fun setBlockScreens(on: Boolean) { prefs.blockScreens = on; _blockScreens.value = on }

    // Reprompt (Ask again for passwords)
    fun needsReprompt(): Boolean = state.value.settings.reprompt && !repo.repromptValid()
    fun markReprompted() = repo.markReprompted()
    suspend fun verifySecret(secret: String): Boolean = runCatching { repo.verifySecret(secret) }.getOrDefault(false)

    // ---- Clipboard -----------------------------------------------------------

    fun copy(label: String, value: String, sensitive: Boolean = true) {
        // Sempre com prazo: «Nunca» já não existe (0 guardado = opção mais longa).
        val clear = state.value.settings.clipboardClearSeconds
        if (!clipboard.copy(label, value, sensitive, clear)) { toast(pt("copy_failed")); return }
        toast(if (sensitive) pt("copied_clear", "what" to label, "s" to clear) else pt("copied", "what" to label))
    }

    // ---- Itens ---------------------------------------------------------------

    suspend fun save(id: String?, payload: JsonObject, baseRevision: Int?): PassItem? = try {
        _busy.value = true
        repo.save(id, payload, baseRevision).also { toast(pt("saved")) }
    } catch (e: Exception) {
        fail(e); null
    } finally {
        _busy.value = false
    }

    /**
     * Gravar com imagens. Corre no viewModelScope: se o formulário fechar a meio, a gravação
     * acaba na mesma (e a limpeza das imagens enviadas espera por ela). Falha no envio de um
     * item novo devolve o item gravado sem imagens (como a web).
     */
    suspend fun saveWithImages(
        id: String?,
        payload: JsonObject,
        baseRevision: Int?,
        images: List<PassAttachment>,
        pending: Map<String, ByteArray>,
        removed: List<String>,
        session: PassImageSession,
    ): PassItem? {
        val job = viewModelScope.async {
            _busy.value = true
            try {
                repo.saveWithImages(id, payload, baseRevision, images, pending, removed, session).also { toast(pt("saved")) }
            } catch (e: PassImageUploadException) {
                toast(imageErrorMessage(e.cause))
                e.saved
            } catch (e: Exception) {
                fail(e); null
            } finally {
                _busy.value = false
            }
        }
        session.job = job
        return job.await()
    }

    private fun imageErrorMessage(e: Throwable?): String {
        val http = e as? PassHttpException
        return when {
            http?.status == 507 -> pt("img.storage_full")
            http?.code == "pass_image_limit" -> pt("img.limit", "n" to PassImages.MAX_IMAGES)
            http?.code == "pass_image_too_large" -> pt("img.too_large")
            else -> pt("img.upload_failed")
        }
    }

    fun endImageSession(itemId: String, session: PassImageSession) = repo.endImageSession(itemId, session)

    /** Imagem escolhida → pronta a anexar (lança as exceções do [PassImages.prepare]). */
    suspend fun prepareImage(uri: Uri): PassImages.Prepared = withContext(Dispatchers.IO) { PassImages.prepare(context, uri) }

    suspend fun image(itemId: String, att: PassAttachment, full: Boolean = false, maxSide: Int = PassImages.THUMB_SIDE): Bitmap? =
        repo.image(itemId, att, full, maxSide)

    /**
     * «Transferir» do visualizador: a imagem decifrada vai para Imagens/GoLink pelo MediaStore.
     * Só a pedido do utilizador; é a única altura em que uma imagem do Pass sai em claro.
     */
    suspend fun saveImageToDevice(itemId: String, att: PassAttachment): Boolean {
        val mime = PassImages.safeMime(att.mime) ?: return false
        val bytes = try {
            repo.attachmentBytes(itemId, att)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return false
        }
        return try {
            withContext(Dispatchers.IO) { writeToPictures(att.name, mime, bytes) }
        } finally {
            bytes.fill(0)
        }
    }

    private fun writeToPictures(rawName: String, mime: String, bytes: ByteArray): Boolean {
        val ext = when (mime) { "image/png" -> "png"; "image/webp" -> "webp"; "image/gif" -> "gif"; else -> "jpg" }
        val base = rawName.substringAfterLast('/').substringAfterLast('\\').replace(Regex("\\.[^.]*$"), "").replace(Regex("[\\x00-\\x1f:*?\"<>|]"), "_").trim().ifEmpty { "image" }.take(80)
        val resolver = context.contentResolver
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$base.$ext")
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            if (modern) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/GoLink")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val collection = if (modern) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        // Android 9 e anteriores: sem a permissão de armazenamento o insert falha (fica o erro).
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("stream")
            if (modern) resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            true
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            false
        }
    }

    fun toggleFavourite(id: String) = run { repo.toggleFavourite(id) }
    fun markFixed(id: String, kind: String) = run { repo.markFixed(id, kind) }
    fun restore(id: String) = run { repo.restore(id); toast(pt("restored")) }

    /**
     * Lixo / apagar de vez / esvaziar com step-up (password ou passkey). 422 em
     * `password`/`passkey_token` → [onStepUpError] (o diálogo fica aberto); o resto
     * fecha-o ([onFinished] false) e vai para o toast.
     */
    fun deleteWithStepUp(
        op: PassDeleteOp,
        id: String?,
        password: String?,
        passkeyToken: String?,
        onStepUpError: (String) -> Unit,
        onFinished: (Boolean) -> Unit,
    ) = viewModelScope.launch {
        val auth = buildJsonObject {
            if (!passkeyToken.isNullOrBlank()) put("passkey_token", passkeyToken)
            else if (!password.isNullOrEmpty()) put("password", password)
        }
        try {
            when (op) {
                PassDeleteOp.TRASH -> repo.trash(id ?: return@launch, auth)
                PassDeleteOp.DELETE -> repo.deleteForever(id ?: return@launch, auth)
                PassDeleteOp.EMPTY -> repo.emptyTrash(auth)
            }
            onFinished(true)
            if (op == PassDeleteOp.TRASH) toast(pt("moved_to_trash"))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val errors = (e as? PassHttpException)?.takeIf { it.status == 422 }?.body?.get("errors") as? JsonObject
            when {
                errors?.containsKey("passkey_token") == true -> onStepUpError(pt("err_step_up_expired"))
                errors?.containsKey("password") == true -> onStepUpError(pt("err_step_up_password"))
                else -> { onFinished(false); fail(e) }
            }
        }
    }
    fun recheckHealth(fresh: Boolean = false) = run { repo.runHealth(fresh) }

    suspend fun addFolder(name: String) = try { repo.addFolder(name) } catch (e: Exception) { fail(e); null }
    fun renameFolder(id: String, name: String) = run { repo.renameFolder(id, name) }
    fun deleteFolder(id: String) = run { repo.deleteFolder(id) }
    fun saveSettings(s: PassSettings) = run { repo.saveSettings(s) }

    // ---- Importar / exportar -------------------------------------------------

    /** Lê o ficheiro escolhido; null + toast se não der. */
    suspend fun readImport(uri: Uri, source: String): PassImportFile? = withContext(Dispatchers.IO) {
        try {
            val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
            if (size > 20L * 1024 * 1024) { toast(pt("import_too_big")); return@withContext null }
            val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return@withContext null
            val trimmed = text.trim()
            val result = if (trimmed.startsWith("{")) {
                val json = Json.parseToJsonElement(trimmed) as JsonObject
                if ((json["format"] as? JsonPrimitive)?.contentOrNull == "golink-pass") return@withContext PassImportFile.NeedsPassword(json)
                PassImportFile.Ready(PassImporters.importBitwardenJson(json))
            } else {
                PassImportFile.Ready(PassImporters.importCsv(text, source))
            }
            if (result is PassImportFile.Ready && result.drafts.isEmpty()) { toast(pt("import_empty")); null } else result
        } catch (e: PassImporters.EncryptedBitwarden) {
            toast(pt("import_bw_encrypted")); null
        } catch (e: Exception) {
            toast(pt("import_failed")); null
        }
    }

    suspend fun decryptImport(json: JsonObject, password: String): List<PassDraft>? = withContext(Dispatchers.Default) {
        runCatching { PassCrypto.decryptExport(json, password) }.getOrNull()
    }

    suspend fun import(drafts: List<PassDraft>): Boolean {
        _busy.value = true
        return try {
            val n = repo.import(drafts)
            toast(pt("imported", "n" to n)); true
        } catch (e: PassLimitException) {
            toast(if (e.imported > 0) pt("import_partial", "done" to e.imported, "left" to drafts.size - e.imported) else pt("import_limit")); false
        } catch (e: PassImportException) {
            toast(passQuotaMessage(e.cause) ?: pt("import_partial", "done" to e.imported, "left" to drafts.size - e.imported)); false
        } catch (e: Exception) {
            fail(e); false
        } finally {
            _busy.value = false
        }
    }

    /**
     * Password do export à espera do seletor SAF. Fica no ViewModel (sobrevive à rotação/tema),
     * nunca em disco nem no SavedState; se o processo morrer, o export aborta.
     */
    private var pendingExportPassword: String? = null

    fun prepareExport(password: String) { pendingExportPassword = password }

    /** Export cifrado para o ficheiro escolhido (SAF CreateDocument). uri null = cancelado. */
    fun exportEncrypted(uri: Uri?) = viewModelScope.launch {
        val password = pendingExportPassword
        pendingExportPassword = null
        if (uri == null) return@launch
        if (password == null || password.length < 8) {
            // Nunca exportar com password vazia/curta (ex.: processo recriado no seletor): apagar o ficheiro vazio.
            withContext(Dispatchers.IO) { runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) } }
            toast(pt("error"))
            return@launch
        }
        _busy.value = true
        try {
            val text = withContext(Dispatchers.Default) { PassCrypto.encryptExport(repo.portable(), password) }
            withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } }
            toast(pt("saved"))
        } catch (e: Exception) {
            fail(e)
        } finally {
            _busy.value = false
        }
    }

    fun addGenerated(pw: String) {
        recentGenerated.value = (listOf(pw) + recentGenerated.value.filter { it != pw }).take(5)
    }
}
