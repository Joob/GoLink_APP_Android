package co.golink.tester.ui.screens.notes

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.golink.tester.data.auth.AuthState
import co.golink.tester.data.auth.SessionManager
import co.golink.tester.data.calendar.CalendarAttachments
import co.golink.tester.data.calendar.CalendarRepository
import co.golink.tester.data.config.BackendUrlHolder
import co.golink.tester.data.encryption.E2EKeyManager
import co.golink.tester.domain.browse.BrowseItem
import co.golink.tester.domain.calendar.CalEvent
import co.golink.tester.domain.calendar.EventAttachment
import co.golink.tester.ui.i18n.I18n
import co.golink.tester.ui.i18n.nt
import co.golink.tester.ui.i18n.tr
import kotlinx.coroutines.sync.withPermit
import co.golink.tester.ui.screens.viewer.FileViewerSession
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Menu da área (secções, cadernos e tags), enviado pela página. */
data class NotesSidebar(
    val section: String = "NotesAll",
    val notebook: String? = null,
    val tag: String? = null,
    val all: Int = 0,
    val pinned: Int = 0,
    val shared: Int = 0,
    val notebooks: List<Notebook> = emptyList(),
    val tags: List<Pair<String, Int>> = emptyList(),
    /** A página tem uma nota aberta (rota com :id). */
    val editing: Boolean = false,
    /** Rota da página quando mandou este estado (distingue eventos atrasados). */
    val route: String? = null,
) {
    data class Notebook(val id: String, val name: String, val color: String, val count: Int)
}

sealed interface NotesEvent {
    data object OpenMenu : NotesEvent
    data class Toast(val message: String) : NotesEvent
    data class OpenFile(val id: String) : NotesEvent
    data class OpenUrl(val url: String) : NotesEvent
    data class OpenEvent(val id: String) : NotesEvent
    /** A página gravou o que tinha pendente (resposta a GoLinkNotes.flushThen). */
    data class Flushed(val token: Int) : NotesEvent
    /** Anexo decifrado (Uri do FileProvider) para abrir noutra app — só a pedido, no visualizador. */
    data class ViewFile(val uri: android.net.Uri, val mime: String) : NotesEvent
}

/**
 * Lado nativo das Notes. A página /notes-embed (a área Notes da web) corre numa
 * WebView sem sessão: os pedidos HTTP (só /api/notes/…) e as chaves privadas
 * ficam aqui; a página recebe apenas a K_note de cada nota, que o Yjs precisa.
 * Protocolo em resources/js/services/notesBridge.js e notes-embed.js (repo web).
 */
@HiltViewModel
class NotesViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val backendUrlHolder: BackendUrlHolder,
    @Named("authed") private val httpClient: OkHttpClient,
    private val keys: E2EKeyManager,
    private val sessionManager: SessionManager,
    private val userRepository: co.golink.tester.data.user.UserRepository,
    private val attachments: CalendarAttachments,
    private val calendar: CalendarRepository,
    private val viewerSession: FileViewerSession,
    private val browse: co.golink.tester.data.browse.BrowseRepository,
    private val json: Json,
    private val noteAttachments: co.golink.tester.data.notes.NoteAttachments,
    private val lockManager: co.golink.tester.data.settings.AppLockManager,
    private val downloader: co.golink.tester.data.download.FileDownloader,
) : ViewModel() {

    /** Rota inicial dentro das Notes (ex.: "all/<id>", "checklists"). */
    val initialPath: String = savedState.get<String>("path").orEmpty()

    /**
     * Onde a página está agora: a WebView é destruída ao abrir o viewer ou o
     * Calendário e, ao voltar, reabre aqui (na nota que estava aberta).
     */
    @Volatile
    private var currentPath: String? = null

    val notesUrl: String get() = backendUrlHolder.current.trimEnd('/') + "/notes-embed"

    private val _sidebar = MutableStateFlow(NotesSidebar())
    val sidebar: StateFlow<NotesSidebar> = _sidebar.asStateFlow()

    private val _events = MutableSharedFlow<NotesEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<NotesEvent> = _events.asSharedFlow()

    /** Seletor do Drive aberto pela página (resposta: os ficheiros escolhidos). */
    private val _drivePick = MutableStateFlow<DrivePick?>(null)
    val drivePick: StateFlow<DrivePick?> = _drivePick.asStateFlow()

    class DrivePick(val exclude: Set<String>, val result: CompletableDeferred<List<BrowseItem.File>>)

    /** Respostas à espera de take(): (instante, json). */
    private val results = ConcurrentHashMap<Int, Pair<Long, String>>()

    /** Últimas mensagens da consola da página (diagnóstico do ecrã em branco). */
    val consoleLog = java.util.concurrent.ConcurrentLinkedDeque<String>()

    fun logConsole(line: String) {
        consoleLog.addLast(line.take(400))
        while (consoleLog.size > 25) consoleLog.pollFirst()
    }

    /** A página já tem algo à vista (notas carregadas, ou o seu erro): a app tira o indicador. */
    private val _pageReady = MutableStateFlow(false)
    val pageReady: StateFlow<Boolean> = _pageReady.asStateFlow()

    /** Nova carga da página (inicial, Tentar de novo): volta a mostrar o indicador. */
    fun onPageLoading() {
        _pageReady.value = false
    }

    /** wrapped_key de notas vistas nas respostas de /api/notes/… (as únicas que open_sealed abre). */
    private val noteKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** name_encrypted vistos em /api/notes/… (os únicos que open_name abre: nomes de cadernos). */
    private val noteNames: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun rememberWrappedKeys(path: String, body: String) {
        // Respostas com conteúdo (relay, versões) não trazem chaves.
        if ("/collab" in path || path.endsWith("/content") || "/versions/" in path) return
        if (body.contains("\"name_encrypted\"")) {
            NAME_ENCRYPTED.findAll(body).forEach { noteNames += it.groupValues[1].replace("\\/", "/") }
        }
        if (!body.contains("\"wrapped_key\"")) return
        // Varrimento sem parse (listas grandes); base64 não tem aspas nem escapes.
        WRAPPED_KEY.findAll(body).forEach { noteKeys += it.groupValues[1].replace("\\/", "/") }
    }

    private class BridgeError(val status: Int, override val message: String? = null) : RuntimeException(message)

    fun infoJson(dark: Boolean): String {
        // Mesmo critério do ecrã (userRepository.me): sessão restaurada sem rede ainda não está Authenticated.
        val user = (sessionManager.state.value as? AuthState.Authenticated)?.user ?: userRepository.me.value
        val publicKey = keys.ownPublicKeyB64()
        if (user == null || publicKey == null) {
            android.util.Log.w("NotesWebView", "info() null: user=${user != null} publicKey=${publicKey != null}")
            return "null"
        }
        return buildJsonObject {
            put("locale", I18n.lang)
            put("dark", dark)
            put("public_key", publicKey)
            put("route", currentPath ?: initialPath)
            put("user", buildJsonObject {
                put("id", user.id)
                put("name", user.name)
                put("email", user.email)
                put("avatar", user.avatar)
            })
        }.toString()
    }

    fun take(id: Int): String = results.remove(id)?.second ?: """{"ok":false,"status":500}"""

    fun toast(message: String) {
        if (message.isNotBlank()) _events.tryEmit(NotesEvent.Toast(message))
    }

    fun request(id: Int, method: String, args: String, onDone: (Int) -> Unit) {
        sweepResults()
        viewModelScope.launch {
            val json = try {
                val a = withContext(Dispatchers.Default) {
                    runCatching { Json.parseToJsonElement(args).jsonObject }.getOrElse { JsonObject(emptyMap()) }
                }
                val data = handle(method, a)
                withContext(Dispatchers.Default) {
                    buildJsonObject {
                        put("ok", true)
                        put("data", data)
                    }.toString()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Saiu das Notes: a WebView já não existe, não há a quem responder.
                throw e
            } catch (e: BridgeError) {
                errorJson(e.status, e.message)
            } catch (e: java.io.IOException) {
                errorJson(0, "network")
            } catch (e: Exception) {
                errorJson(500, e.message)
            } catch (e: OutOfMemoryError) {
                errorJson(413, "too_large")
            }
            results[id] = System.currentTimeMillis() to json
            onDone(id)
        }
    }

    // Ids únicos por carregamento (notesBridge.js): o que a página não levar
    // (resposta da página anterior a um reload) sai daqui ao fim de 60 s.
    private fun sweepResults() {
        if (results.size < 32) return
        val limit = System.currentTimeMillis() - 60_000
        results.entries.removeIf { it.value.first < limit }
    }

    private fun errorJson(status: Int, message: String?) = buildJsonObject {
        put("ok", false)
        put("status", status)
        put("message", message ?: "error")
    }.toString()

    private suspend fun handle(method: String, args: JsonObject): JsonElement = when (method) {
        "http" -> http(args.string("method"), args.string("url"), args["body"]?.jsonPrimitive?.contentOrNull)
        "open_sealed" -> {
            if (!keys.isUnlocked) throw BridgeError(403, "e2e_locked")
            // Só chaves de notas que a API das Notes entregou (nunca a de um ficheiro do Drive).
            if (args.string("sealed") !in noteKeys) throw BridgeError(403, "unknown_key")
            val key = withContext(Dispatchers.Default) { keys.openFileDataKey(args.string("sealed")) }
            JsonPrimitive(Base64.getEncoder().encodeToString(key))
        }
        "open_sealed_many" -> {
            if (!keys.isUnlocked) throw BridgeError(403, "e2e_locked")
            val list = (args["sealed"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty().distinct()
            withContext(Dispatchers.Default) {
                buildJsonObject {
                    list.forEach { sealed ->
                        val key = if (sealed in noteKeys) runCatching { keys.openFileDataKey(sealed) }.getOrNull() else null
                        put(sealed, key?.let { JsonPrimitive(Base64.getEncoder().encodeToString(it)) } ?: JsonNull)
                    }
                }
            }
        }
        "ready" -> {
            _pageReady.value = true
            JsonNull
        }
        "open_name" -> if (args.string("sealed") !in noteNames) throw BridgeError(403, "unknown_name") else JsonPrimitive(withContext(Dispatchers.Default) { keys.openNameOrNull(args.string("sealed")) } ?: throw BridgeError(422, "unreadable"))
        "seal_name" -> JsonPrimitive(withContext(Dispatchers.Default) { keys.sealName(args.string("name")) } ?: throw BridgeError(403, "e2e_locked"))
        "drive_pick" -> drivePick(args)
        "file_links" -> fileLinks(args)
        "file_open" -> {
            fileOpen(args)
            JsonNull
        }
        "att_upload" -> attUpload(args)
        "att_image" -> attImage(args)
        "att_open" -> attOpen(args)
        "event_list" -> eventList(args)
        "event_get" -> eventGet(args.string("id"))
        "event_open" -> {
            _events.tryEmit(NotesEvent.OpenEvent(args.string("id")))
            JsonNull
        }
        "sidebar" -> {
            _sidebar.value = parseSidebar(args)
            args["route"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { currentPath = it }
            JsonNull
        }
        "flushed" -> {
            _events.tryEmit(NotesEvent.Flushed(args["token"]?.jsonPrimitive?.intOrNull ?: -1))
            JsonNull
        }
        "menu" -> {
            _events.tryEmit(NotesEvent.OpenMenu)
            JsonNull
        }
        else -> throw BridgeError(404, "unknown_method")
    }

    // ---- HTTP --------------------------------------------------------------

    /** Só a API das Notes; o token fica na app. Devolve o estado e o corpo tal como vieram. */
    private suspend fun http(method: String, url: String, body: String?): JsonElement = withContext(Dispatchers.IO) {
        // Valida o URL já normalizado pelo OkHttp (%2e%2e vira ".." e resolve-se):
        // só a API das Notes deste servidor.
        val backend = backendUrlHolder.current.trimEnd('/').toHttpUrlOrNull() ?: throw BridgeError(500, "backend")
        val target = (backend.toString().trimEnd('/') + url.substringBefore('#')).toHttpUrlOrNull() ?: throw BridgeError(400, "bad_url")
        val segments = target.pathSegments
        if (target.host != backend.host || target.port != backend.port || target.scheme != backend.scheme ||
            !target.encodedPath.startsWith("/api/notes/") ||
            // Barras codificadas (%2F/%5C) contam como separadores noutros servidores/proxies.
            target.encodedPath.contains("%2f", ignoreCase = true) || target.encodedPath.contains("%5c", ignoreCase = true) ||
            segments.dropLast(1).any { it.isEmpty() || it == "." || it == ".." } || segments.last() == ".."
        ) throw BridgeError(403, "forbidden_path")
        val verb = method.uppercase()
        if (verb !in setOf("GET", "POST", "PUT", "PATCH", "DELETE")) throw BridgeError(405, "method")
        val requestBody = when {
            verb == "GET" -> null
            body != null -> body.toRequestBody("application/json".toMediaTypeOrNull())
            verb == "DELETE" -> null
            else -> ByteArray(0).toRequestBody(null)
        }
        // O token e os cabeçalhos da app vêm do AuthInterceptor do cliente "authed".
        val request = Request.Builder().url(target).method(verb, requestBody).build()
        httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (response.isSuccessful) rememberWrappedKeys(target.encodedPath, text)
            buildJsonObject {
                put("status", response.code)
                put("body", text)
            }
        }
    }

    // ---- Drive -------------------------------------------------------------

    private suspend fun drivePick(args: JsonObject): JsonElement {
        val exclude = args["exclude"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet().orEmpty()
        val pick = DrivePick(exclude, CompletableDeferred())
        // Um seletor de cada vez: o pedido anterior fica respondido (sem ficheiros).
        _drivePick.value?.result?.complete(emptyList())
        _drivePick.value = pick
        val files = try {
            pick.result.await()
        } finally {
            if (_drivePick.value === pick) _drivePick.value = null
        }
        attachments.remember(files)
        return buildJsonArray {
            files.forEach { f ->
                add(buildJsonObject {
                    put("file_id", f.id)
                    put("name", f.name)
                    put("mime", f.mimetype.orEmpty())
                    put("size", f.filesize.orEmpty())
                    put("parent_id", f.parentId)
                })
            }
        }
    }

    fun completeDrivePick(files: List<BrowseItem.File>) {
        _drivePick.value?.result?.complete(files)
        _drivePick.value = null
    }

    suspend fun listDriveFolder(id: String?) = attachments.listFolder(id)

    private fun JsonObject.attachment() = EventAttachment(
        file_id = string("file_id"),
        name = this["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        mime = this["mime"]?.jsonPrimitive?.contentOrNull,
        parent_id = this["parent_id"]?.jsonPrimitive?.contentOrNull,
    )

    /** Links "só ver" para os outros membros; os revogados (alguém saiu) refazem-se. */
    private suspend fun fileLinks(args: JsonObject): JsonElement {
        val items = args["files"]?.jsonArray?.map { it.jsonObject }.orEmpty()
        val list = items.map { o ->
            val a = o.attachment()
            if (o["revoked"]?.jsonPrimitive?.booleanOrNull == true) {
                attachments.findFile(a)?.let { attachments.remember(listOf(it.copy(share = null))) }
            }
            a
        }
        val (linked, tokens) = attachments.ensureLinks(list)
        return buildJsonArray {
            linked.filter { !it.share_url.isNullOrBlank() }.forEach { a ->
                add(buildJsonObject {
                    put("file_id", a.file_id)
                    put("share_url", a.share_url)
                    put("share_token", tokens[a.file_id])
                })
            }
        }
    }

    /** Abre no viewer (só para ver, como os anexos do Calendário); sem acesso usa o link. */
    private suspend fun fileOpen(args: JsonObject) {
        val a = args.attachment()
        // A página já tem o item (GET /api/notes/{id}/files), também para ficheiros
        // de outros membros, cuja pasta não conseguimos listar.
        val file = (attachments.known(a.file_id) ?: fromPageItem(args, a.file_id) ?: attachments.findFile(a))
            ?.let { f -> if (a.name.isNotBlank()) f.copy(name = a.name) else f }
        val me = (sessionManager.state.value as? AuthState.Authenticated)?.user?.id
        val shareUrl = args["share_url"]?.jsonPrimitive?.contentOrNull?.takeIf { isOwnShareUrl(it) }
        when {
            file != null -> {
                viewerSession.files = listOf(file)
                viewerSession.startId = file.id
                viewerSession.fromTrash = false
                viewerSession.contextLabel = null
                viewerSession.readOnlyIds = setOf(file.id)
                viewerSession.notOwnedIds = if (file.ownerId != null && file.ownerId != me) setOf(file.id) else emptySet()
                _events.tryEmit(NotesEvent.OpenFile(file.id))
            }
            shareUrl != null -> _events.tryEmit(NotesEvent.OpenUrl(shareUrl))
            else -> _events.tryEmit(NotesEvent.Toast(nt("no_access")))
        }
    }

    private suspend fun fromPageItem(args: JsonObject, fileId: String): BrowseItem.File? {
        val item = args["item"] as? JsonObject ?: return null
        return runCatching {
            val body = json.decodeFromJsonElement(
                co.golink.tester.domain.browse.BrowseListResponse.serializer(),
                buildJsonObject { put("data", JsonArray(listOf(item))) },
            )
            browse.decodeItems(body).filterIsInstance<BrowseItem.File>().firstOrNull { it.id == fileId }
        }.getOrNull()?.also { attachments.remember(listOf(it)) }
    }

    /** O link vem do documento partilhado: só /share/ deste servidor. */
    private fun isOwnShareUrl(url: String): Boolean {
        val u = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return false
        val backend = android.net.Uri.parse(backendUrlHolder.current)
        return u.scheme == "https" && u.host == backend.host && u.path.orEmpty().startsWith("/share/")
    }

    // ---- anexos da nota (ficheiros do aparelho) ----------------------------

    /** Escolha pedida pela página: a folha (Ficheiros / Fotografias / Câmara) e o seletor do sistema. */
    class AttPick(val id: Long, val remaining: Int, val result: CompletableDeferred<AttPicked>)

    /** [temporary]: captura da câmara na cache, apagada depois de enviada. */
    class AttPicked(val uris: List<android.net.Uri>, val temporary: Boolean = false)

    data class AttProgress(val current: Int, val total: Int)

    private val _attPick = MutableStateFlow<AttPick?>(null)
    val attPick: StateFlow<AttPick?> = _attPick.asStateFlow()

    /** Envio em curso (indicador «A enviar…» por cima do editor). */
    private val _attProgress = MutableStateFlow<AttProgress?>(null)
    val attProgress: StateFlow<AttProgress?> = _attProgress.asStateFlow()

    private val attUploadLock = kotlinx.coroutines.sync.Mutex()
    @Volatile private var attCall: okhttp3.Call? = null
    @Volatile private var attCancelled = false

    /** Várias imagens pedidas de uma vez ao abrir a nota: poucas em simultâneo (rede e memória). */
    private val attImageSlots = kotlinx.coroutines.sync.Semaphore(2)

    /** data URLs já prontos (em claro, só em memória): chave nota/anexo/lado. */
    private val attImageCache = object : android.util.LruCache<String, String>(ATT_IMAGE_CACHE_CHARS) {
        override fun sizeOf(key: String, value: String): Int = value.length
    }

    init {
        // Restos de uma abertura anterior (app morta com o ficheiro em claro na cache).
        viewModelScope.launch(Dispatchers.IO) { noteAttachments.clearOpened() }
        // E2E ou app bloqueados: o visualizador fecha (K_note a zeros, ficheiros em claro apagados).
        viewModelScope.launch { keys.unlocked.collect { if (!it) closeAttView() } }
        viewModelScope.launch { lockManager.locked.collect { if (it) closeAttView() } }
    }

    /** Antes de abrir o seletor, a câmara ou outra app: voltar não pede o PIN da app. */
    fun expectExternal() = lockManager.expectExternalReturn()

    fun newAttCameraUri(): android.net.Uri = noteAttachments.newCameraUri()

    fun discardAttCamera(uri: android.net.Uri) = noteAttachments.deleteCameraFile(uri)

    fun completeAttPick(uris: List<android.net.Uri>, temporary: Boolean = false) {
        val pick = _attPick.value
        _attPick.value = null
        if (pick == null || !pick.result.complete(AttPicked(uris, temporary))) {
            // Já ninguém espera (ecrã recriado, pedido substituído): a captura não fica na cache.
            if (temporary) uris.forEach(noteAttachments::deleteCameraFile)
        }
    }

    fun cancelAttUpload() {
        attCancelled = true
        attCall?.cancel()
    }

    private fun JsonObject.attId(key: String): String =
        string(key).takeIf { ATT_ID.matches(it) } ?: throw BridgeError(400, "bad_$key")

    /** K_note que a página manda em base64 (32 bytes). */
    private fun JsonObject.noteKey(): ByteArray {
        val key = runCatching { Base64.getDecoder().decode(string("key")) }.getOrNull()
        if (key == null || key.size != 32) {
            key?.fill(0)
            throw BridgeError(400, "bad_key")
        }
        return key
    }

    private sealed interface AttResult {
        class Uploaded(val json: JsonObject) : AttResult
        /** Este ficheiro ficou de fora; os outros seguem. */
        data object Skipped : AttResult
        /** Não vale a pena tentar os restantes (limite, espaço, rede, cancelado). */
        data object Stop : AttResult
    }

    private suspend fun attUpload(args: JsonObject): JsonElement {
        if (!keys.isUnlocked) throw BridgeError(403, "e2e_locked")
        val noteId = args.attId("note_id")
        val max = co.golink.tester.data.notes.NoteAttachments.MAX_PER_NOTE
        val remaining = (args["remaining"]?.jsonPrimitive?.intOrNull ?: max).coerceAtMost(max)
        if (remaining <= 0) {
            toast("Esta nota já tem o máximo de %d anexos.".tr().format(max))
            return JsonArray(emptyList())
        }
        val key = args.noteKey()
        try {
            val pick = AttPick(System.nanoTime(), remaining, CompletableDeferred())
            // Uma escolha de cada vez: o pedido anterior fica respondido (sem ficheiros).
            _attPick.value?.result?.complete(AttPicked(emptyList()))
            _attPick.value = pick
            val picked = try {
                pick.result.await()
            } finally {
                if (_attPick.value === pick) _attPick.value = null
            }
            var uris = picked.uris
            try {
                if (uris.size > remaining) {
                    toast("Só cabem mais %d anexos nesta nota; os restantes ficaram de fora.".tr().format(remaining))
                    uris = uris.take(remaining)
                }
                if (uris.isEmpty()) return JsonArray(emptyList())
                val done = ArrayList<JsonObject>()
                attUploadLock.lock()
                try {
                    attCancelled = false
                    for ((i, uri) in uris.withIndex()) {
                        if (attCancelled) break
                        _attProgress.value = AttProgress(i + 1, uris.size)
                        when (val r = withContext(Dispatchers.IO) { attUploadOne(noteId, key, uri) }) {
                            is AttResult.Uploaded -> done += r.json
                            AttResult.Skipped -> Unit
                            AttResult.Stop -> break
                        }
                    }
                } finally {
                    attCall = null
                    _attProgress.value = null
                    attUploadLock.unlock()
                }
                return JsonArray(done)
            } finally {
                if (picked.temporary) picked.uris.forEach(noteAttachments::deleteCameraFile)
            }
        } finally {
            key.fill(0)
        }
    }

    /** Lê, cifra com a K_note e envia um ficheiro tal como está (sem recomprimir). Falhas: aviso nativo. */
    private fun attUploadOne(noteId: String, key: ByteArray, uri: android.net.Uri): AttResult {
        var name = "file"
        val tooBig = { toast("«%s» é demasiado grande (máximo 25 MB).".tr().format(name)) }
        val failed = { toast("Não foi possível enviar «%s».".tr().format(name)) }
        try {
            val info = noteAttachments.describe(uri)
            name = info.name
            if (info.size > co.golink.tester.data.notes.NoteAttachments.MAX_BYTES) {
                tooBig()
                return AttResult.Skipped
            }
            // Tamanho desconhecido ou errado: a leitura pára no teto.
            var plain: ByteArray? = noteAttachments.read(uri)
            if (plain == null) {
                tooBig()
                return AttResult.Skipped
            }
            val size = plain.size
            val dims = if (info.mime.startsWith("image/")) noteAttachments.imageSize(plain) else null
            val id = java.util.UUID.randomUUID().toString().lowercase()
            val sealed = noteAttachments.seal(plain, key)
            plain = null // o envio só precisa do cifrado
            if (attCancelled) return AttResult.Stop
            noteAttachments.put(noteId, id, sealed) { attCall = it }
            return AttResult.Uploaded(buildJsonObject {
                put("id", id)
                put("name", info.name)
                put("mime", info.mime)
                put("size", size)
                put("w", dims?.first)
                put("h", dims?.second)
            })
        } catch (e: co.golink.tester.data.notes.NotesHttpException) {
            val code = runCatching { e.body?.get("code")?.jsonPrimitive?.contentOrNull }.getOrNull()
            return when {
                e.status == 413 -> { tooBig(); AttResult.Skipped }
                e.status == 422 && code == "attachments_limit" -> {
                    toast("Esta nota já tem o máximo de %d anexos.".tr().format(co.golink.tester.data.notes.NoteAttachments.MAX_PER_NOTE))
                    AttResult.Stop
                }
                e.status == 507 -> { toast("O dono da nota não tem espaço disponível.".tr()); AttResult.Stop }
                e.status == 403 -> { toast("Não tens permissão para anexar ficheiros a esta nota.".tr()); AttResult.Stop }
                e.status == 401 || e.status == 404 -> { failed(); AttResult.Stop }
                else -> { failed(); AttResult.Skipped }
            }
        } catch (e: java.io.FileNotFoundException) {
            failed()
            return AttResult.Skipped
        } catch (e: java.io.IOException) {
            // Cancelado pelo utilizador (Call.cancel) ou sem rede: os restantes também não iam.
            if (!attCancelled) toast("Sem ligação ao servidor. Tenta novamente.".tr())
            return AttResult.Stop
        } catch (e: Exception) {
            failed()
            return AttResult.Skipped
        } catch (e: OutOfMemoryError) {
            tooBig()
            return AttResult.Skipped
        }
    }

    /** GET + decifrar; erros HTTP seguem para a página com o estado do servidor. */
    private fun attFetch(noteId: String, id: String, key: ByteArray): ByteArray {
        val raw = try {
            noteAttachments.get(noteId, id)
        } catch (e: co.golink.tester.data.notes.NotesHttpException) {
            throw BridgeError(e.status, e.message)
        }
        return runCatching { noteAttachments.open(raw, key) }.getOrElse { throw BridgeError(422, "unreadable") }
    }

    private suspend fun attImage(args: JsonObject): JsonElement {
        if (!keys.isUnlocked) {
            attImageCache.evictAll()
            throw BridgeError(403, "e2e_locked")
        }
        val noteId = args.attId("note_id")
        val id = args.attId("id")
        val maxSide = (args["max_side"]?.jsonPrimitive?.intOrNull ?: 1600).coerceIn(64, 4096)
        val cacheKey = "$noteId/$id/$maxSide"
        val key = args.noteKey()
        val url = try {
            attImageCache.get(cacheKey) ?: attImageSlots.withPermit {
                attImageCache.get(cacheKey) ?: withContext(Dispatchers.IO) {
                    noteAttachments.dataUrl(attFetch(noteId, id, key), maxSide) ?: throw BridgeError(415, "not_image")
                }.also { attImageCache.put(cacheKey, it) }
            }
        } finally {
            key.fill(0)
        }
        return buildJsonObject { put("data_url", url) }
    }

    // ---- visualizador de anexos --------------------------------------------

    /** Um anexo da nota no visualizador. Nome já limpo; [mime] tal como veio (validado por quem o usa). */
    class AttItem(val id: String, val name: String, val mime: String?, val size: Long, val kind: co.golink.tester.data.notes.NoteAttachments.Kind)

    /**
     * Visualizador aberto: os anexos da nota (ordem do documento) e a K_note, que só existe
     * aqui enquanto ele estiver aberto — [close] põe-na a zeros.
     */
    class AttView internal constructor(val noteId: String, val items: List<AttItem>, val start: Int, private val key: ByteArray) {
        @Volatile var closed = false
            private set

        /** Cópia da chave para uma operação (quem a pede põe-na a zeros no fim). */
        internal fun keyCopy(): ByteArray = synchronized(this) {
            check(!closed) { "closed" }
            key.copyOf()
        }

        internal fun close() = synchronized(this) {
            closed = true
            key.fill(0)
        }
    }

    /** O que uma página do visualizador mostra depois de decifrada. */
    sealed interface AttContent {
        class Image(val bitmap: android.graphics.Bitmap) : AttContent
        /** PDF decifrado, em memória até a página sair ([attViewRelease]). */
        class Pdf(val bytes: ByteArray) : AttContent
        class Text(val text: String, val truncated: Boolean) : AttContent
        /** Vídeo/áudio em claro em cache/notes-att, apagado quando a página sai. */
        class Media(val file: java.io.File, val video: Boolean) : AttContent
        /** Sem leitor na app (ou o conteúdo não é o que o nome diz): cartão Guardar / Abrir noutra app. */
        data object Card : AttContent
        data object Failed : AttContent
    }

    private val _attView = MutableStateFlow<AttView?>(null)
    val attView: StateFlow<AttView?> = _attView.asStateFlow()

    /** Um anexo de cada vez a descarregar/decifrar (cada um pesa até 3× o ficheiro na memória). */
    private val attViewSlots = kotlinx.coroutines.sync.Semaphore(1)

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

    /** Nome, mime e tamanho vêm do documento partilhado: o id tem de ser um UUID, o resto é limpo. */
    private fun attItem(id: String?, name: String?, mime: String?, size: Long?): AttItem? {
        if (id == null || !ATT_UUID.matches(id)) return null
        val safe = noteAttachments.safeName(name.orEmpty())
        val type = mime?.take(120)
        return AttItem(id, safe, type, (size ?: 0L).coerceIn(0L, Int.MAX_VALUE.toLong()), noteAttachments.kindOf(safe, type))
    }

    /**
     * Abre o visualizador da app em todos os anexos da nota, no que foi tocado. Nada é
     * descarregado aqui: cada página decifra o seu quando aparece.
     */
    private fun attOpen(args: JsonObject): JsonElement {
        if (!keys.isUnlocked) throw BridgeError(403, "e2e_locked")
        val noteId = args.attId("note_id")
        val tapped = attItem(args.string("id"), args.text("name"), args.text("mime"), null) ?: throw BridgeError(400, "bad_id")
        val listed = (args["items"] as? JsonArray).orEmpty().asSequence()
            .mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                attItem(o.text("id"), o.text("name"), o.text("mime"), (o["size"] as? JsonPrimitive)?.longOrNull)
            }
            .distinctBy { it.id.lowercase() }
            .take(co.golink.tester.data.notes.NoteAttachments.MAX_PER_NOTE)
            .toList()
        // A posição é a do id tocado (o `index` da página é só uma dica); página antiga
        // sem `items`, ou lista sem ele: só esse anexo.
        val at = listed.indexOfFirst { it.id.equals(tapped.id, ignoreCase = true) }
        val view = AttView(noteId, if (at >= 0) listed else listOf(tapped), at.coerceAtLeast(0), args.noteKey())
        _attView.value?.close()
        _attView.value = view
        return JsonObject(emptyMap())
    }

    fun closeAttView() {
        val view = _attView.value ?: return
        _attView.value = null
        view.close()
        viewModelScope.launch(Dispatchers.IO) { noteAttachments.clearOpened() }
    }

    /** GET + decifrar com a K_note do visualizador. Lança se fechado, bloqueado, sem rede ou ilegível. */
    private suspend fun attViewBytes(view: AttView, item: AttItem): ByteArray {
        if (!keys.isUnlocked) {
            closeAttView()
            throw BridgeError(403, "e2e_locked")
        }
        return attViewSlots.withPermit {
            withContext(Dispatchers.IO) {
                val key = view.keyCopy()
                try {
                    attFetch(view.noteId, item.id, key)
                } finally {
                    key.fill(0)
                }
            }
        }
    }

    /** Conteúdo de uma página. [maxSide]: lado maior do bitmap de uma imagem. Nunca lança (exceto cancelamento). */
    suspend fun attViewLoad(view: AttView, item: AttItem, maxSide: Int): AttContent {
        val kind = item.kind
        if (kind == co.golink.tester.data.notes.NoteAttachments.Kind.Other) return AttContent.Card
        return try {
            val plain = attViewBytes(view, item)
            withContext<AttContent>(Dispatchers.IO) {
                var keep = false
                try {
                    when (kind) {
                        co.golink.tester.data.notes.NoteAttachments.Kind.Image ->
                            noteAttachments.bitmap(plain, maxSide)?.let { AttContent.Image(it) } ?: AttContent.Card
                        co.golink.tester.data.notes.NoteAttachments.Kind.Pdf ->
                            if (looksLikePdf(plain)) AttContent.Pdf(plain).also { keep = true } else AttContent.Card
                        co.golink.tester.data.notes.NoteAttachments.Kind.Text -> attText(plain) ?: AttContent.Card
                        else -> {
                            val file = noteAttachments.writePlain(plain, item.name)
                            // Fechado entretanto: o clearOpened já passou, este ficheiro não pode ficar.
                            if (view.closed) {
                                noteAttachments.discard(file)
                                AttContent.Failed
                            } else AttContent.Media(file, video = kind == co.golink.tester.data.notes.NoteAttachments.Kind.Video)
                        }
                    }
                } finally {
                    if (!keep) plain.fill(0)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AttContent.Failed
        } catch (e: OutOfMemoryError) {
            // Não cabe na memória para mostrar: fica o cartão (Guardar / Abrir noutra app).
            AttContent.Card
        }
    }

    private fun looksLikePdf(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
        return head.contains("%PDF-")
    }

    /** Texto UTF-8 (até [ATT_TEXT_MAX_BYTES]); null se tiver ar de binário. */
    private fun attText(bytes: ByteArray): AttContent.Text? {
        val n = minOf(bytes.size, ATT_TEXT_MAX_BYTES)
        for (i in 0 until minOf(n, 8192)) if (bytes[i] == 0.toByte()) return null
        val bom = n >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        val from = if (bom) 3 else 0
        return AttContent.Text(String(bytes, from, n - from, Charsets.UTF_8), truncated = bytes.size > n)
    }

    /** A página saiu do ecrã: o que ela tinha em claro deixa de existir. */
    fun attViewRelease(content: AttContent) {
        when (content) {
            is AttContent.Pdf -> content.bytes.fill(0)
            is AttContent.Media -> viewModelScope.launch(Dispatchers.IO) { noteAttachments.discard(content.file) }
            else -> Unit
        }
    }

    /** «Transferir»/«Guardar»: o anexo decifrado vai para Transferências. Só a pedido do utilizador. */
    suspend fun attViewSave(view: AttView, item: AttItem): Boolean = try {
        val plain = attViewBytes(view, item)
        try {
            downloader.saveBytesToDownloads(item.name, noteAttachments.safeMime(item.name, item.mime), plain)
            true
        } finally {
            plain.fill(0)
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    } catch (e: OutOfMemoryError) {
        false
    }

    /**
     * «Abrir noutra app»: decifra para a cache privada e entrega o ficheiro a outra aplicação
     * (ACTION_VIEW). Só a pedido do utilizador; o ficheiro é apagado ao fechar o visualizador.
     */
    suspend fun attViewOpenExternal(view: AttView, item: AttItem): Boolean = try {
        val plain = attViewBytes(view, item)
        val file = withContext(Dispatchers.IO) {
            try {
                noteAttachments.writePlain(plain, item.name)
            } finally {
                plain.fill(0)
            }
        }
        if (view.closed) {
            withContext(Dispatchers.IO) { noteAttachments.discard(file) }
            false
        } else {
            val mime = noteAttachments.safeMime(item.name, item.mime).takeIf { it != "application/octet-stream" } ?: "*/*"
            _events.tryEmit(NotesEvent.ViewFile(noteAttachments.shareUri(file), mime))
            true
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    } catch (e: OutOfMemoryError) {
        false
    }

    // ---- Calendário --------------------------------------------------------

    private suspend fun ensureCalendars() {
        if (calendar.calendars.value.isEmpty()) calendar.loadCalendars()
    }

    private fun CalEvent.toJson() = buildJsonObject {
        put("id", id)
        put("title", data.title)
        put("location", data.location)
        put("start", start.toString())
        put("end", end.toString())
        put("all_day", allDay)
        put("locked", locked)
    }

    private suspend fun eventList(args: JsonObject): JsonElement {
        ensureCalendars()
        val from = Instant.parse(args.string("from"))
        val to = Instant.parse(args.string("to"))
        val list = calendar.fetchEvents(from, to).getOrElse { throw BridgeError(502, it.message) }
        return JsonArray(list.filter { !it.locked }.map { it.toJson() })
    }

    private suspend fun eventGet(id: String): JsonElement {
        ensureCalendars()
        return calendar.fetchEvent(id).getOrNull()?.takeIf { !it.locked }?.toJson() ?: JsonNull
    }

    // ---- menu --------------------------------------------------------------

    private fun parseSidebar(o: JsonObject): NotesSidebar {
        fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
        fun JsonObject.i(k: String) = this[k]?.jsonPrimitive?.intOrNull ?: 0
        val counts = o["counts"] as? JsonObject ?: JsonObject(emptyMap())
        return NotesSidebar(
            section = o.s("section") ?: "NotesAll",
            notebook = o.s("notebook"),
            tag = o.s("tag"),
            all = counts.i("all"),
            pinned = counts.i("pinned"),
            shared = counts.i("shared"),
            notebooks = (o["notebooks"] as? JsonArray).orEmpty().mapNotNull { e ->
                val nb = e as? JsonObject ?: return@mapNotNull null
                NotesSidebar.Notebook(nb.s("id") ?: return@mapNotNull null, nb.s("name").orEmpty(), nb.s("color") ?: "blue", nb.i("count"))
            },
            tags = (o["tags"] as? JsonArray).orEmpty().mapNotNull { e ->
                val t = e as? JsonObject ?: return@mapNotNull null
                (t.s("name") ?: return@mapNotNull null) to t.i("count")
            },
            editing = o["editing"]?.jsonPrimitive?.booleanOrNull == true,
            route = o.s("route"),
        )
    }

    private fun JsonObject.string(key: String): String = this[key]?.jsonPrimitive?.contentOrNull ?: throw BridgeError(400, "missing_$key")

    override fun onCleared() {
        _drivePick.value?.result?.complete(emptyList())
        _attPick.value?.result?.complete(AttPicked(emptyList()))
        cancelAttUpload()
        attImageCache.evictAll()
        _attView.value?.close()
        _attView.value = null
        // Fora do viewModelScope (já cancelado): apaga os anexos abertos em claro.
        kotlin.concurrent.thread(isDaemon = true, name = "notes-att-clean") { noteAttachments.clearOpened() }
        super.onCleared()
    }
}

/** Ids de notas e anexos (UUID): um só segmento de caminho, sem nada a codificar. */
private val ATT_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
/** Ids dos anexos abertos no visualizador (vêm do documento partilhado). */
private val ATT_UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private const val ATT_TEXT_MAX_BYTES = 1024 * 1024
private const val ATT_IMAGE_CACHE_CHARS = 24 * 1024 * 1024

private val WRAPPED_KEY = Regex("\"wrapped_key\"\\s*:\\s*\"([^\"]+)\"")
private val NAME_ENCRYPTED = Regex("\"name_encrypted\"\\s*:\\s*\"([^\"]+)\"")
