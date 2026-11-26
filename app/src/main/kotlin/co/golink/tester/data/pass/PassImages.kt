package co.golink.tester.data.pass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Job

/**
 * Imagens anexas aos itens do Pass (= services/pass/attachments.js da web). A imagem é
 * preparada no aparelho (as grandes são reduzidas), cifrada com a K_pass e guardada à
 * parte; o item leva só { id, name, mime, size } dentro do payload cifrado.
 * Nada em claro vai para disco: tudo em memória.
 */
object PassImages {
    const val MAX_IMAGES = 10 // = PassAttachment::MAX_PER_ITEM
    /** Máximo em claro: 8 MiB do servidor menos o nonce+MAC (40 bytes) e folga. */
    const val MAX_IMAGE_BYTES = 8 * 1024 * 1024 - 1024
    /** Máximo cifrado que o servidor guarda (teto ao descarregar). */
    const val MAX_SEALED_BYTES = 8L * 1024 * 1024
    val IMAGE_TYPES = listOf("image/jpeg", "image/png", "image/webp", "image/gif")

    /** Até aqui a imagem vai tal e qual (sem perder nitidez em documentos/códigos). */
    private const val KEEP_BELOW = 3 * 1024 * 1024
    private const val MAX_SIDE = 2560
    private const val QUALITY = 85
    const val THUMB_SIDE = 360
    /** Teto do bitmap do visualizador (memória e limite do Canvas). */
    const val VIEW_MAX_SIDE = 3000

    class TooLargeException : Exception("size")
    class BadTypeException : Exception("type")

    /** Imagem nova do formulário: o que fica no payload + os bytes em claro (só em memória). */
    class Prepared(val meta: PassAttachment, val bytes: ByteArray)

    /** O tipo vem do payload do item: só tipos de imagem conhecidos são descodificados/gravados. */
    fun safeMime(mime: String): String? = mime.takeIf { it in IMAGE_TYPES }

    /**
     * Imagem escolhida → entrada nova do formulário. [BadTypeException] se não for imagem
     * legível, [TooLargeException] se nem reduzida cabe.
     */
    fun prepare(context: Context, uri: Uri): Prepared {
        val resolver = context.contentResolver
        var mime = resolver.getType(uri).orEmpty()
        var name = "image"
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    if (!c.isNull(0)) c.getString(0)?.takeIf { it.isNotBlank() }?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        name = name.take(120)

        var bytes: ByteArray? = null
        if (mime in IMAGE_TYPES && size <= KEEP_BELOW) {
            // Tamanho desconhecido (-1): lê até ao teto; se passar, segue para a redução.
            val raw = resolver.openInputStream(uri)?.use { readAtMost(it, KEEP_BELOW) }
            if (raw != null) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw BadTypeException()
                bytes = raw
            }
        }
        if (bytes == null) {
            bytes = downscale(context, uri)
            mime = "image/jpeg"
            name = name.replace(Regex("\\.[^.]+$"), "") + ".jpg"
        }
        if (bytes.size > MAX_IMAGE_BYTES) throw TooLargeException()
        return Prepared(PassAttachment(UUID.randomUUID().toString(), name, mime, bytes.size.toLong()), bytes)
    }

    /** null se o conteúdo passar de [max] bytes. */
    private fun readAtMost(input: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > max) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** ≤2560 px no lado maior, rodada pelo EXIF, JPEG 0,85. */
    private fun downscale(context: Context, uri: Uri): ByteArray {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw BadTypeException()
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }.getOrNull() ?: throw BadTypeException()
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        val bmp = orient(fit(decoded, MAX_SIDE), orientation)
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
            bmp.recycle()
            out.toByteArray()
        }
    }

    /** Bytes decifrados → bitmap para o ecrã, lado maior ≤ [maxSide], rodado pelo EXIF. */
    fun decode(bytes: ByteArray, mime: String, maxSide: Int): Bitmap? {
        if (safeMime(mime) == null) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return orient(fit(bmp, maxSide), orientation)
    }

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
}

/**
 * Imagens decifradas, só em memória e só enquanto o cofre está aberto (o lock esvazia):
 * miniaturas (LRU de 40) e as do visualizador (LRU por bytes). Chave = id do anexo.
 * Os bitmaps despejados não são reciclados: podem ainda estar no ecrã.
 */
class PassImageCache {
    private val thumbs = LruCache<String, Bitmap>(40)
    private val views = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).coerceIn(24L shl 20, 96L shl 20).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(id: String, full: Boolean): Bitmap? = (if (full) views else thumbs).get(id)
    fun put(id: String, full: Boolean, bmp: Bitmap) { (if (full) views else thumbs).put(id, bmp) }
    fun remove(id: String) { thumbs.remove(id); views.remove(id) }
    fun clear() { thumbs.evictAll(); views.evictAll() }
}

/**
 * Imagens enviadas durante uma edição. Se o formulário fechar sem gravar, as que
 * ficaram em [uploaded] são apagadas do servidor (não ficam órfãs).
 */
class PassImageSession {
    val uploaded: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Gravação em curso: a limpeza espera por ela. */
    @Volatile var job: Job? = null
}

/** Falha ao enviar imagens. [saved] = item novo que ficou gravado sem elas. */
class PassImageUploadException(val saved: PassItem?, cause: Throwable) : Exception("image upload", cause)
