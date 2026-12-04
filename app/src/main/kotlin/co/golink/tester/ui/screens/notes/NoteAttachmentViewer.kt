package co.golink.tester.ui.screens.notes

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import co.golink.tester.data.notes.NoteAttachments
import co.golink.tester.ui.common.formatBytes
import co.golink.tester.ui.components.FileTypeIcon
import co.golink.tester.ui.components.viewer.MediaViewerShell
import co.golink.tester.ui.components.viewer.ViewerImage
import co.golink.tester.ui.components.viewer.ViewerPage
import co.golink.tester.ui.components.viewer.ZoomableImagePage
import co.golink.tester.ui.i18n.tr
import co.golink.tester.ui.screens.viewer.AudioViewer
import co.golink.tester.ui.screens.viewer.PdfViewer
import co.golink.tester.ui.screens.viewer.PlayableMedia
import co.golink.tester.ui.screens.viewer.TextReader
import co.golink.tester.ui.screens.viewer.VideoViewer
import kotlinx.coroutines.launch

/**
 * Visualizador dos anexos de uma nota, dentro da app (o mesmo ecrã escuro das imagens do
 * Pass): desliza por todos os anexos da nota. Imagens, PDF, texto, vídeo e áudio abrem aqui;
 * o resto fica num cartão com «Guardar» e «Abrir noutra app» — a única altura em que o
 * ficheiro decifrado sai da app, e só a pedido.
 */
@Composable
fun NoteAttachmentViewer(vm: NotesViewModel, view: NotesViewModel.AttView, onClose: () -> Unit) {
    val saved = "Guardado em Transferências".tr()
    val saveFailed = "Não foi possível guardar o ficheiro.".tr()
    MediaViewerShell(
        pages = remember(view) { view.items.map { ViewerPage(it.id, it.name, it.size.takeIf { s -> s > 0 }) } },
        start = view.start,
        onClose = onClose,
        closeLabel = "Fechar".tr(),
        saveLabel = "Transferir".tr(),
        onSave = { index -> view.items.getOrNull(index)?.let { if (vm.attViewSave(view, it)) saved else saveFailed } },
    ) { index, active, onZoomed ->
        val item = view.items.getOrNull(index) ?: return@MediaViewerShell
        AttPage(vm, view, item, active, onZoomed)
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun AttPage(vm: NotesViewModel, view: NotesViewModel.AttView, item: NotesViewModel.AttItem, active: Boolean, onZoomed: (Boolean) -> Unit) {
    val metrics = LocalContext.current.resources.displayMetrics
    // Descodifica ao tamanho do ecrã (com margem para zoom), não à resolução original.
    val maxSide = (maxOf(metrics.widthPixels, metrics.heightPixels) * 1.5f).toInt().coerceIn(512, IMAGE_MAX_SIDE)
    var attempt by remember(item.id) { mutableIntStateOf(0) }
    var content by remember(item.id) { mutableStateOf<NotesViewModel.AttContent?>(null) }
    // Imagens (e o cartão, que não descarrega nada) preparam-se já na página vizinha; PDF,
    // texto, vídeo e áudio só quando a página fica à vista. Depois de começar não se interrompe.
    val eager = item.kind == NoteAttachments.Kind.Image || item.kind == NoteAttachments.Kind.Other
    var started by remember(item.id) { mutableStateOf(eager) }
    LaunchedEffect(active) { if (active) started = true }
    LaunchedEffect(item.id, attempt, started) {
        if (!started) return@LaunchedEffect
        content = null
        content = vm.attViewLoad(view, item, maxSide)
    }
    // Ao sair da página: o que estava em claro (bytes do PDF, ficheiro de vídeo/áudio) deixa de existir.
    val holder = remember(item.id) { arrayOfNulls<NotesViewModel.AttContent>(1) }
    holder[0] = content
    DisposableEffect(item.id) {
        onDispose { holder[0]?.let(vm::attViewRelease) }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (val c = content) {
            null -> CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
            is NotesViewModel.AttContent.Image ->
                ZoomableImagePage(remember(c) { ViewerImage.Ready(c.bitmap) }, key = item.id, description = item.name, active = active, onZoomed = onZoomed) {}
            is NotesViewModel.AttContent.Pdf -> {
                var zoom by remember(item.id) { mutableFloatStateOf(1f) }
                LaunchedEffect(active) { if (!active) zoom = 1f }
                PdfViewer(
                    url = "",
                    token = null,
                    fileKey = item.id,
                    zoom = zoom,
                    rotation = 0f,
                    active = active,
                    onZoomChange = { zoom = it },
                    onZoomedChange = onZoomed,
                    localSource = { out -> out.write(c.bytes) },
                )
            }
            is NotesViewModel.AttContent.Text -> TextReader(
                name = item.name,
                content = c.text,
                loading = false,
                error = null,
                encrypted = true,
                editing = false,
                draft = "",
                onDraftChange = {},
                truncated = c.truncated,
            )
            is NotesViewModel.AttContent.Media -> {
                val media = remember(c) {
                    PlayableMedia(android.net.Uri.fromFile(c.file).toString(), androidx.media3.datasource.FileDataSource.Factory())
                }
                if (c.video) VideoViewer(media = media, fileKey = item.id, isActive = active)
                else AudioViewer(name = item.name, media = media, fileKey = item.id, isActive = active)
            }
            NotesViewModel.AttContent.Card -> AttCard(vm, view, item)
            NotesViewModel.AttContent.Failed -> Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.ErrorOutline, null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(40.dp))
                Text(
                    "Não foi possível abrir este anexo.".tr(), color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp, bottom = 14.dp),
                )
                OutlinedButton(
                    onClick = { attempt++ },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                ) { Text("Tentar de novo".tr()) }
            }
        }
    }
}

/** Anexo sem leitor na app: ícone do tipo, nome, tamanho, «Guardar» e «Abrir noutra app». */
@Composable
private fun AttCard(vm: NotesViewModel, view: NotesViewModel.AttView, item: NotesViewModel.AttItem) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Uma ação de cada vez: "save" | "open".
    var busy by remember(item.id) { mutableStateOf<String?>(null) }
    val saved = "Guardado em Transferências".tr()
    val saveFailed = "Não foi possível guardar o ficheiro.".tr()
    val openFailed = "Não foi possível abrir este anexo.".tr()
    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
        Column(
            Modifier.widthIn(max = 360.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CARD).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // O ícone segue a extensão do nome (o mime do documento não é de confiança).
            FileTypeIcon(item.name, null, Modifier.width(56.dp))
            Text(
                item.name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 16.dp),
            )
            if (item.size > 0) {
                Text(formatBytes(item.size), color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Text(
                "Sem pré-visualização na app para este tipo de ficheiro.".tr(), color = Color.White.copy(alpha = 0.6f), fontSize = 12.5.sp,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp),
            )
            Spacer(Modifier.height(20.dp))
            Button(
                enabled = busy == null,
                onClick = {
                    busy = "save"
                    scope.launch {
                        try {
                            toast(if (vm.attViewSave(view, item)) saved else saveFailed)
                        } finally {
                            busy = null
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White, contentColor = Color.Black,
                    disabledContainerColor = Color.White.copy(alpha = 0.35f), disabledContentColor = Color.Black,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy == "save") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.Black)
                else Text("Guardar".tr(), fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                enabled = busy == null,
                onClick = {
                    busy = "open"
                    scope.launch {
                        try {
                            if (!vm.attViewOpenExternal(view, item)) toast(openFailed)
                        } finally {
                            busy = null
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy == "open") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                else Text("Abrir noutra app".tr(), fontWeight = FontWeight.SemiBold)
            }
            Text(
                "Ao abrir noutra app, o ficheiro decifrado é entregue a essa aplicação.".tr(), color = Color.White.copy(alpha = 0.5f),
                fontSize = 11.5.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp),
            )
        }
        }
    }
}

private val CARD = Color(0xFF1B1F27)
private const val IMAGE_MAX_SIDE = 4096
