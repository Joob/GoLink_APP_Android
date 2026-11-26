package co.golink.tester.ui.screens.pass

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import co.golink.tester.data.pass.PassAttachment
import co.golink.tester.data.pass.PassImages
import co.golink.tester.ui.common.formatBytes
import co.golink.tester.ui.i18n.pt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
 * para ampliar e deslizar entre imagens. É um Dialog (janela própria): herda o FLAG_SECURE
 * da atividade (SecureFlagPolicy.Inherit) e leva o WindowShield como os outros diálogos.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PassImageViewer(vm: PassViewModel, itemId: String, images: List<PassAttachment>, start: Int, onClose: () -> Unit) {
    if (images.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        co.golink.tester.ui.common.WindowShield()
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            window.setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT)
            // Tudo preto à volta (incluindo por trás das barras do sistema).
            window.setDimAmount(1f)
        }
        val scope = rememberCoroutineScope()
        val pager = rememberPagerState(initialPage = start.coerceIn(0, images.lastIndex)) { images.size }
        var zoomed by remember { mutableStateOf(false) }
        var saving by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        // A lista pode encolher (item editado noutro aparelho) com o visualizador aberto.
        val current = images[pager.currentPage.coerceIn(0, images.lastIndex)]
        LaunchedEffect(message) {
            if (message != null) { delay(2500); message = null }
        }

        Column(Modifier.fillMaxSize().background(Color.Black)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, pt("img.close"), tint = Color.White) }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(current.name.ifBlank { pt("img.title") }, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${formatBytes(current.size)} · ${pager.currentPage + 1} / ${images.size}",
                        color = Color.White.copy(alpha = 0.7f), fontSize = 12.5.sp, maxLines = 1,
                    )
                }
                IconButton(
                    enabled = !saving,
                    onClick = {
                        saving = true
                        scope.launch {
                            val ok = vm.saveImageToDevice(itemId, current)
                            saving = false
                            message = if (ok) pt("img.saved") else pt("img.unavailable")
                        }
                    },
                ) {
                    if (saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                    else Icon(Icons.Outlined.FileDownload, pt("img.download"), tint = Color.White)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                HorizontalPager(state = pager, userScrollEnabled = !zoomed, key = { images.getOrNull(it)?.id ?: it }, modifier = Modifier.fillMaxSize()) { page ->
                    val att = images.getOrNull(page) ?: return@HorizontalPager
                    ZoomablePassImage(vm, itemId, att, active = pager.settledPage == page, onZoomed = { if (pager.currentPage == page) zoomed = it })
                }
                message?.let {
                    Text(
                        it, color = Color.White, fontSize = 14.sp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp).clip(RoundedCornerShape(20.dp))
                            .background(Color(0xE6262B34)).padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

/** Uma página do visualizador (gestos como os do visualizador do Drive, sem rotação). */
@Composable
private fun ZoomablePassImage(vm: PassViewModel, itemId: String, att: PassAttachment, active: Boolean, onZoomed: (Boolean) -> Unit) {
    val metrics = LocalContext.current.resources.displayMetrics
    // Descodifica ao tamanho do ecrã (com margem para zoom), não à resolução original.
    val maxSide = (maxOf(metrics.widthPixels, metrics.heightPixels) * 1.5f).toInt().coerceAtMost(PassImages.VIEW_MAX_SIDE)
    val state by produceState<Thumb>(Thumb.Loading, att.id) {
        value = vm.image(itemId, att, full = true, maxSide = maxSide)?.let { Thumb.Ready(it) } ?: Thumb.Failed
    }
    var scale by remember(att.id) { mutableFloatStateOf(1f) }
    var offset by remember(att.id) { mutableStateOf(Offset.Zero) }
    val bitmap = (state as? Thumb.Ready)?.bitmap
    val bitmapState = rememberUpdatedState(bitmap)
    val onZoomedState = rememberUpdatedState(onZoomed)
    // Tamanho da imagem no ecrã (Fit): é isto que limita o pan, não a caixa.
    fun content(box: Size): Size {
        val b = bitmapState.value ?: return box
        if (b.width <= 0 || b.height <= 0 || box.width <= 0f || box.height <= 0f) return box
        val k = minOf(box.width / b.width, box.height / b.height)
        return Size(b.width * k, b.height * k)
    }
    fun clamp(o: Offset, box: Size, s: Float): Offset {
        val c = content(box)
        val mx = maxOf(0f, (c.width * s - box.width) / 2f)
        val my = maxOf(0f, (c.height * s - box.height) / 2f)
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }
    // Ao sair da página volta a 1× (o pai só bloqueia o swipe com a página atual ampliada).
    LaunchedEffect(active) { if (!active) { scale = 1f; offset = Offset.Zero } }
    LaunchedEffect(scale > 1.01f, active) { if (active) onZoomedState.value(scale > 1.01f) }

    Box(
        Modifier.fillMaxSize().clipToBounds()
            .pointerInput(att.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    // Janela própria: os toques não passam pelo PassScreen (auto-lock).
                    vm.touch()
                    var panning = false
                    var slop = 0f
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        val box = size.toSize()
                        if (pressed >= 2) {
                            panning = true
                            val ns = (scale * event.calculateZoom()).coerceIn(1f, 8f)
                            // Amplia no centróide: o ponto entre os dedos fica parado.
                            val c = event.calculateCentroid(useCurrent = true).takeIf { it.isSpecified } ?: box.center
                            val cc = c - box.center
                            offset = clamp((offset - cc) * (ns / scale) + cc + event.calculatePan(), box, ns)
                            scale = ns
                            // Com 2 dedos consome sempre: a pinça não muda de página.
                            event.changes.forEach { it.consume() }
                        } else if (pressed == 1 && scale > 1.01f) {
                            // A 1× não faz nada: o swipe é do pager.
                            val change = event.changes.first { it.pressed }
                            if (change.isConsumed) continue
                            val delta = change.position - change.previousPosition
                            // Só depois do touch slop (senão um tremor anulava o duplo toque).
                            if (!panning) {
                                slop += delta.getDistance()
                                panning = slop > viewConfiguration.touchSlop
                            }
                            if (panning && delta != Offset.Zero) {
                                offset = clamp(offset + delta, box, scale)
                                change.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (scale <= 1.01f) { scale = 1f; offset = Offset.Zero }
                }
            }
            // Duplo toque: amplia 2,5× no ponto tocado; se já ampliada, volta a 1×.
            .pointerInput(att.id) {
                detectTapGestures(onDoubleTap = { tap ->
                    val box = size.toSize()
                    if (scale > 1.01f) {
                        scale = 1f
                        offset = Offset.Zero
                    } else {
                        offset = clamp((box.center - tap) * 1.5f, box, 2.5f)
                        scale = 2.5f
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        when {
            bitmap != null -> Image(
                bitmap.asImageBitmap(), att.name, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            )
            state is Thumb.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.BrokenImage, null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(40.dp))
                Text(pt("img.unavailable"), color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
            }
            else -> CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
        }
    }
}
