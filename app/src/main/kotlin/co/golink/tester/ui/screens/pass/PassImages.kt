package co.golink.tester.ui.screens.pass

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import co.golink.tester.data.pass.PassAttachment
import co.golink.tester.data.pass.PassImages
import co.golink.tester.ui.components.viewer.MediaViewerShell
import co.golink.tester.ui.components.viewer.ViewerImage
import co.golink.tester.ui.components.viewer.ViewerImageUnavailable
import co.golink.tester.ui.components.viewer.ViewerPage
import co.golink.tester.ui.components.viewer.ZoomableImagePage
import co.golink.tester.ui.i18n.pt

/** Miniatura a mostrar: já em memória (imagem nova do formulário) ou a decifrar do servidor. */
private sealed interface Thumb {
    data object Loading : Thumb
    data object Failed : Thumb
    data class Ready(val bitmap: Bitmap) : Thumb
}

@Composable
private fun rememberThumb(vm: PassViewModel, itemId: String?, att: PassAttachment, local: Bitmap?): Thumb {
    if (local != null) return Thumb.Ready(local)
    val thumb by produceState<Thumb>(Thumb.Loading, itemId, att.id) {
        value = itemId?.let { vm.image(it, att) }?.let { Thumb.Ready(it) } ?: Thumb.Failed
    }
    return thumb
}

private val TILE = 84.dp
private val TILE_SHAPE = RoundedCornerShape(12.dp)

/**
 * Grelha de miniaturas quadradas (formulário e detalhe). [local] = bitmap de uma imagem
 * ainda por enviar; [onRemove] põe o (x); [onAdd] acrescenta o mosaico «Adicionar imagem».
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PassImageGrid(
    vm: PassViewModel,
    itemId: String?,
    images: List<PassAttachment>,
    modifier: Modifier = Modifier,
    local: (PassAttachment) -> Bitmap? = { null },
    busy: Boolean = false,
    onOpen: ((Int) -> Unit)? = null,
    onRemove: ((Int) -> Unit)? = null,
    onAdd: (() -> Unit)? = null,
) {
    val p = LocalPassPalette.current
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        images.forEachIndexed { i, att ->
            androidx.compose.runtime.key(att.id) {
                Box(Modifier.size(TILE)) {
                    val thumb = rememberThumb(vm, itemId, att, local(att))
                    Box(
                        Modifier.fillMaxSize().clip(TILE_SHAPE).background(p.line)
                            .then(if (onOpen != null && thumb is Thumb.Ready) Modifier.clickable { onOpen(i) } else Modifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (thumb) {
                            is Thumb.Ready -> Image(thumb.bitmap.asImageBitmap(), att.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            Thumb.Loading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = PassBlue)
                            Thumb.Failed -> Icon(Icons.Outlined.BrokenImage, pt("img.unavailable"), tint = p.soft)
                        }
                    }
                    if (onRemove != null) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(4.dp).size(24.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).clickable { onRemove(i) },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Filled.Close, pt("img.remove"), tint = Color.White, modifier = Modifier.size(14.dp)) }
                    }
                }
            }
        }
        // A preparar (reduzir/ler) as imagens escolhidas.
        if (busy) {
            Box(Modifier.size(TILE).clip(TILE_SHAPE).background(p.line), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = PassBlue)
            }
        }
        if (onAdd != null && !busy && images.size < PassImages.MAX_IMAGES) {
            Box(
                Modifier.size(TILE).clip(TILE_SHAPE).background(p.card).border(1.dp, p.line, TILE_SHAPE).clickable(onClick = onAdd),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.AddPhotoAlternate, pt("img.add"), tint = PassBlue, modifier = Modifier.size(26.dp)) }
        }
    }
}

/**
 * Visualizador das imagens de um item: ecrã inteiro, sempre escuro, pinça/duplo toque
 * para ampliar e deslizar entre imagens (o [MediaViewerShell] partilhado com as Notes).
 */
@Composable
fun PassImageViewer(vm: PassViewModel, itemId: String, images: List<PassAttachment>, start: Int, onClose: () -> Unit) {
    val title = pt("img.title")
    MediaViewerShell(
        pages = images.map { ViewerPage(it.id, it.name.ifBlank { title }, it.size) },
        start = start,
        onClose = onClose,
        closeLabel = pt("img.close"),
        saveLabel = pt("img.download"),
        onSave = { index ->
            val att = images.getOrNull(index)
            if (att != null && vm.saveImageToDevice(itemId, att)) pt("img.saved") else pt("img.unavailable")
        },
    ) { page, active, onZoomed ->
        val att = images.getOrNull(page) ?: return@MediaViewerShell
        val metrics = LocalContext.current.resources.displayMetrics
        // Descodifica ao tamanho do ecrã (com margem para zoom), não à resolução original.
        val maxSide = (maxOf(metrics.widthPixels, metrics.heightPixels) * 1.5f).toInt().coerceAtMost(PassImages.VIEW_MAX_SIDE)
        val state by produceState<ViewerImage>(ViewerImage.Loading, att.id) {
            value = vm.image(itemId, att, full = true, maxSide = maxSide)?.let { ViewerImage.Ready(it) } ?: ViewerImage.Failed
        }
        // Janela própria: os toques não passam pelo PassScreen (auto-lock).
        ZoomableImagePage(state, key = att.id, description = att.name, active = active, onZoomed = onZoomed, onTouch = vm::touch) {
            ViewerImageUnavailable(pt("img.unavailable"))
        }
    }
}
