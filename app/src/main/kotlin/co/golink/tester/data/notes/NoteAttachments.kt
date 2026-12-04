package co.golink.tester.data.notes

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import co.golink.tester.data.config.BackendUrlHolder
import co.golink.tester.data.encryption.Envelope
import com.goterl.lazysodium.interfaces.SecretBox
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink

/**
 * Anexos das notas (ficheiros do aparelho enviados para dentro de uma nota; não são
 * ficheiros do Drive). Guardado no servidor: nonce24 ‖ secretbox(bytes, K_note) — o mesmo
 * formato em binário cru dos anexos do Pass. A K_note vem sempre da página (ponte).
 * Contrato: att_upload / att_image / att_open em notesBridge.js (repo web).
 */
@Singleton
class NoteAttachments @Inject constructor(
    @ApplicationContext private val context: Context,
    private val backend: BackendUrlHolder,
    @Named("authed") private val http: OkHttpClient,
) {
    class Picked(val name: String, val mime: String, /** -1 = desconhecido. */ val size: Long)

    private val binaryType = "application/octet-stream".toMediaType()

    // ---- ficheiro escolhido ------------------------------------------------

    fun describe(uri: Uri): Picked {
        val resolver = context.contentResolver
        var name = ""
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    if (!c.isNull(0)) name = c.getString(0).orEmpty()
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        name = safeName(name.ifBlank { uri.lastPathSegment.orEmpty().substringAfterLast('/') })
        val mime = runCatching { resolver.getType(uri) }.getOrNull()?.takeIf { MIME.matches(it) }
            ?: mimeFromName(name)
            ?: "application/octet-stream"
        return Picked(name, mime.lowercase(), size)
    }

    /** Bytes tal como estão no aparelho; null se passar de [MAX_BYTES]. */
    fun read(uri: Uri): ByteArray? {
        val input = context.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString())
        return input.use {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_BYTES) return@use null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    /** Largura × altura como a imagem se vê (rodada pelo EXIF); null se não for imagem legível. */
    fun imageSize(bytes: ByteArray): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return when (orientationOf(bytes)) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE -> bounds.outHeight to bounds.outWidth
            else -> bounds.outWidth to bounds.outHeight
        }
    }

    /** Captura da câmara para anexar (cache/camera, a pasta que o FileProvider já expõe). */
    fun newCameraUri(): Uri {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(dir, "IMG_$stamp.jpg"))
    }

    fun deleteCameraFile(uri: Uri) {
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: return
        runCatching { File(File(context.cacheDir, "camera"), name).delete() }
    }

    // ---- cifra -------------------------------------------------------------

    fun seal(plain: ByteArray, key: ByteArray): Envelope.Wrapped = Envelope.wrapSecretKey(plain, key)

    fun open(raw: ByteArray, key: ByteArray): ByteArray {
        val n = SecretBox.NONCEBYTES
        require(raw.size >= n + SecretBox.MACBYTES) { "anexo curto" }
        return Envelope.unwrapSecretKey(raw.copyOfRange(n, raw.size), raw.copyOfRange(0, n), key)
    }

    // ---- servidor ----------------------------------------------------------

    private fun url(noteId: String, attId: String): HttpUrl =
        (backend.current.trimEnd('/') + "/api/notes/notes").toHttpUrl().newBuilder()
            .addPathSegment(noteId).addPathSegment("attachments").addPathSegment(attId).build()

    /** PUT do anexo cifrado (nonce ‖ ciphertext, sem os juntar em memória). [onCall]: para cancelar. */
    fun put(noteId: String, attId: String, sealed: Envelope.Wrapped, onCall: (Call) -> Unit) {
        val body = object : RequestBody() {
            override fun contentType(): MediaType = binaryType
            override fun contentLength(): Long = sealed.nonce.size.toLong() + sealed.ciphertext.size
            override fun writeTo(sink: BufferedSink) {
                sink.write(sealed.nonce)
                sink.write(sealed.ciphertext)
            }
        }
        val call = http.newCall(Request.Builder().url(url(noteId, attId)).put(body).header("Accept", "application/json").build())
        onCall(call)
        call.execute().use { response ->
            if (!response.isSuccessful) {
                val obj = runCatching { Json.parseToJsonElement(response.body?.string().orEmpty()) as? JsonObject }.getOrNull()
                throw NotesHttpException(response.code, runCatching { obj?.get("message")?.jsonPrimitive?.contentOrNull }.getOrNull(), obj)
            }
        }
    }

    /** Anexo cifrado tal como está no servidor (teto: o máximo que o servidor aceita). */
    fun get(noteId: String, attId: String): ByteArray {
        val request = Request.Builder().url(url(noteId, attId)).get().header("Accept", "application/octet-stream, application/json").build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw NotesHttpException(response.code, "http_${response.code}")
            val body = response.body ?: throw NotesHttpException(response.code, "empty")
            if (body.contentLength() > MAX_SEALED_BYTES) throw NotesHttpException(413, "too_large")
            val source = body.source()
            if (source.request(MAX_SEALED_BYTES + 1)) throw NotesHttpException(413, "too_large")
            source.readByteArray()
        }
    }

    // ---- imagem para a página ----------------------------------------------

    /** Imagem decifrada → data URL com o lado maior ≤ [maxSide] (PNG se tiver transparência). null: não é imagem. */
    fun dataUrl(bytes: ByteArray, maxSide: Int): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val decoded = decodeSampled(bytes, bounds, maxSide) ?: return null
        val alpha = decoded.hasAlpha() && bounds.outMimeType != "image/jpeg"
        val bmp = orient(fit(decoded, maxSide), orientationOf(bytes))
        val out = ByteArrayOutputStream()
        if (alpha) bmp.compress(Bitmap.CompressFormat.PNG, 100, out) else bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        bmp.recycle()
        return "data:image/" + (if (alpha) "png" else "jpeg") + ";base64," + Base64.getEncoder().encodeToString(out.toByteArray())
    }

    /** Imagem decifrada → Bitmap direito (EXIF) com o lado maior ≤ [maxSide], para o visualizador. null: não é imagem. */
    fun bitmap(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val decoded = decodeSampled(bytes, bounds, maxSide) ?: return null
        return orient(fit(decoded, maxSide), orientationOf(bytes))
    }

    private fun decodeSampled(bytes: ByteArray, bounds: BitmapFactory.Options, maxSide: Int): Bitmap? {
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun orientationOf(bytes: ByteArray): Int = runCatching {
        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun fit(bmp: Bitmap, maxSide: Int): Bitmap {
        val longest = max(bmp.width, bmp.height)
        if (longest <= maxSide) return bmp
        val k = maxSide.toFloat() / longest
        val out = Bitmap.createScaledBitmap(bmp, (bmp.width * k).roundToInt().coerceAtLeast(1), (bmp.height * k).roundToInt().coerceAtLeast(1), true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    private fun orient(bmp: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return bmp
        }
        val out = runCatching { Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true) }.getOrDefault(bmp)
        if (out !== bmp) bmp.recycle()
        return out
    }

    // ---- ficheiros em claro (visualizador / abrir noutra app) ---------------

    private val openDir: File get() = File(context.cacheDir, OPEN_DIR)

    /** Apaga todos os ficheiros em claro (ao fechar o visualizador, ao sair das Notes, no arranque). */
    fun clearOpened() {
        runCatching { openDir.deleteRecursively() }
    }

    /** Ficheiro em claro na cache privada (pasta própria): para o leitor de vídeo/áudio ou para outra app. */
    fun writePlain(plain: ByteArray, name: String): File {
        val dir = File(openDir, UUID.randomUUID().toString()).apply { mkdirs() }
        val file = File(dir, safeName(name))
        try {
            file.writeBytes(plain)
        } catch (t: Throwable) {
            runCatching { dir.deleteRecursively() }
            throw t
        }
        return file
    }

    /** Apaga um ficheiro de [writePlain] (e a pasta dele). */
    fun discard(file: File) {
        val dir = file.parentFile ?: return
        if (dir.parentFile == openDir) runCatching { dir.deleteRecursively() }
    }

    /** Uri do FileProvider de um ficheiro de [writePlain], para o entregar a outra app. */
    fun shareUri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    // ---- tipo (nome e mime vêm do documento partilhado: não são de confiança) --

    enum class Kind { Image, Pdf, Text, Video, Audio, Other }

    /**
     * Tipo a usar fora da app (MediaStore, Intent): manda a extensão do nome — é o que a pessoa
     * vê —; o mime do documento só conta quando o nome não diz nada.
     */
    fun safeMime(name: String, mime: String?): String =
        mimeFromName(name)
            ?: mime?.lowercase()?.takeIf { MIME.matches(it) }
            ?: "application/octet-stream"

    /** Como mostrar o anexo dentro da app. Só escolhe o leitor: o conteúdo é validado ao abrir. */
    fun kindOf(name: String, mime: String?): Kind {
        val type = safeMime(name, mime)
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            type == "image/svg+xml" || ext == "svg" || ext == "svgz" -> Kind.Other
            type.startsWith("image/") -> Kind.Image
            type == "application/pdf" -> Kind.Pdf
            type.startsWith("video/") -> Kind.Video
            type.startsWith("audio/") -> Kind.Audio
            type == "text/plain" || type == "text/markdown" || type == "text/csv" || type == "application/json" || ext in TEXT_EXTS -> Kind.Text
            else -> Kind.Other
        }
    }

    private fun mimeFromName(name: String): String? =
        name.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() && it.length <= 10 }
            ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }?.lowercase()

    /** Nome sem separadores de caminho nem carateres de controlo (vem do documento partilhado). */
    fun safeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f\\u007f]"), "_").trim().trimStart('.').take(120).ifBlank { "file" }

    companion object {
        /** Máximo em claro por ficheiro (25 MiB) e por nota. */
        const val MAX_BYTES = 26_214_400
        const val MAX_PER_NOTE = 20
        /** Teto ao descarregar: o máximo cifrado e folga. */
        private const val MAX_SEALED_BYTES = MAX_BYTES + 1024L
        private const val JPEG_QUALITY = 85
        private const val OPEN_DIR = "notes-att"
        private val TEXT_EXTS = setOf("txt", "md", "markdown", "log", "csv", "json")
        private val MIME = Regex("^[A-Za-z0-9][A-Za-z0-9.+_-]*/[A-Za-z0-9][A-Za-z0-9.+_-]*$")
    }
}
