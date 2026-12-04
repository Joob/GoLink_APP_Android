package co.golink.tester.ui.components.viewer

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import co.golink.tester.ui.common.WindowShield
import co.golink.tester.ui.common.formatBytes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Uma página do visualizador: [key] estável (id), nome já pronto a mostrar, tamanho se conhecido. */
class ViewerPage(val key: Any, val name: String, val size: Long?)

/** Imagem de uma página: a carregar, falhou, ou pronta. */
sealed interface ViewerImage {
    data object Loading : ViewerImage
    data object Failed : ViewerImage
    data class Ready(val bitmap: Bitmap) : ViewerImage
}

/**
 * Visualizador de ecrã inteiro, sempre escuro: barra (fechar, nome, «tamanho · i / N», transferir)
 * e páginas a deslizar (sem swipe com a página atual ampliada). É um Dialog (janela própria):
 * herda o FLAG_SECURE da atividade (SecureFlagPolicy.Inherit) e leva o WindowShield.
 *
 * [onSave]: grava a página dada no aparelho e devolve o aviso a mostrar (null = nenhum);
 * sem ele não há botão. [page]: conteúdo — `active` é a página assente, `onZoomed` avisa
 * que está ampliada (bloqueia o swipe).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaViewerShell(
    pages: List<ViewerPage>,
    start: Int,
    onClose: () -> Unit,
    closeLabel: String,
    saveLabel: String,
    onSave: (suspend (index: Int) -> String?)?,
    onPageShown: (index: Int) -> Unit = {},
    page: @Composable (index: Int, active: Boolean, onZoomed: (Boolean) -> Unit) -> Unit,
) {
    if (pages.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        WindowShield()
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            window.setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT)
            // Tudo preto à volta (incluindo por trás das barras do sistema).
            window.setDimAmount(1f)
        }
        val scope = rememberCoroutineScope()
        val pager = rememberPagerState(initialPage = start.coerceIn(0, pages.lastIndex)) { pages.size }
        var zoomed by remember { mutableStateOf(false) }
        var saving by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        // A lista pode encolher (item editado noutro aparelho) com o visualizador aberto.
        val currentIndex = pager.currentPage.coerceIn(0, pages.lastIndex)
        val current = pages[currentIndex]
        val onPageShownState = rememberUpdatedState(onPageShown)
        LaunchedEffect(message) {
            if (message != null) { delay(2500); message = null }
        }
        LaunchedEffect(pager.settledPage) { onPageShownState.value(pager.settledPage) }

        Column(Modifier.fillMaxSize().background(Color.Black)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, closeLabel, tint = Color.White) }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(current.name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(current.size?.let(::formatBytes), "${pager.currentPage + 1} / ${pages.size}").joinToString(" · "),
                        color = Color.White.copy(alpha = 0.7f), fontSize = 12.5.sp, maxLines = 1,
                    )
                }
                if (onSave != null) {
                    IconButton(
                        enabled = !saving,
                        onClick = {
                            saving = true
                            scope.launch {
                                try {
                                    message = onSave(currentIndex)
                                } finally {
                                    saving = false
                                }
                            }
                        },
                    ) {
                        if (saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                        else Icon(Icons.Outlined.FileDownload, saveLabel, tint = Color.White)
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                HorizontalPager(state = pager, userScrollEnabled = !zoomed, key = { pages.getOrNull(it)?.key ?: it }, modifier = Modifier.fillMaxSize()) { index ->
                    if (index > pages.lastIndex) return@HorizontalPager
                    page(index, pager.settledPage == index) { if (pager.currentPage == index) zoomed = it }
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

/**
 * Página de imagem com pinça (1–8×), pan limitado à imagem e duplo toque (2,5×); sem rotação.
 * [key] repõe o zoom ao mudar de imagem; [onTouch] corre a cada toque (janela própria: os
 * toques não passam pelo ecrã de baixo — auto-lock). [failed]: o que mostrar em [ViewerImage.Failed].
 */
@Composable
fun ZoomableImagePage(
    state: ViewerImage,
    key: Any,
    description: String?,
    active: Boolean,
    onZoomed: (Boolean) -> Unit,
    onTouch: () -> Unit = {},
    failed: @Composable () -> Unit,
) {
    var scale by remember(key) { mutableFloatStateOf(1f) }
    var offset by remember(key) { mutableStateOf(Offset.Zero) }
    val bitmap = (state as? ViewerImage.Ready)?.bitmap
    val bitmapState = rememberUpdatedState(bitmap)
    val onZoomedState = rememberUpdatedState(onZoomed)
    val onTouchState = rememberUpdatedState(onTouch)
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
            .pointerInput(key) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    onTouchState.value()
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
            .pointerInput(key) {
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
                bitmap.asImageBitmap(), description, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            )
            state is ViewerImage.Failed -> failed()
            else -> CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
        }
    }
}

/** Aviso por omissão de uma imagem que não abriu. */
@Composable
fun ViewerImageUnavailable(text: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.BrokenImage, null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(40.dp))
        Text(text, color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
    }
}
