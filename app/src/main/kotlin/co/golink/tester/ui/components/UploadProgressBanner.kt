package co.golink.tester.ui.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.golink.tester.data.upload.UploadManager
import co.golink.tester.data.upload.UploadTask
import co.golink.tester.ui.i18n.tr
import co.golink.tester.ui.i18n.trPlural
import co.golink.tester.ui.theme.Warning
import kotlin.math.roundToLong

/** Contas da fila (iguais às da web): o que conta para chegar a 100% são concluídos + em envio + em fila. */
internal class UploadStats(tasks: List<UploadTask>) {
    val uploading = tasks.filter { it.state == UploadTask.State.Uploading }
    val queued = tasks.filter { it.state == UploadTask.State.Queued }
    val failed = tasks.filter { it.state == UploadTask.State.Failed }
    val stalled = tasks.filter { it.state == UploadTask.State.Stalled }
    val problems = tasks.filter { it.state == UploadTask.State.Failed || it.state == UploadTask.State.Stalled }
    val conflicts = tasks.filter { it.state == UploadTask.State.Conflict }
    val done = tasks.filter { it.state == UploadTask.State.Completed }
    val active = uploading.size + queued.size
    val totalBytes = done.sumOf { it.sizeBytes } + uploading.sumOf { it.sizeBytes } + queued.sumOf { it.sizeBytes }
    val uploadedBytes = done.sumOf { it.sizeBytes } +
        (uploading + queued).sumOf { (it.progress.toDouble() * it.sizeBytes).roundToLong() }
    val progress = if (totalBytes > 0) (uploadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    val percent = (progress * 100).toInt().coerceIn(0, 100)
    val encrypting = uploading.any { it.encrypted }
}

/** Velocidade (bytes/s): média de uma janela de 8 s, uma amostra por segundo; repõe-se ao parar/pausar. */
@Composable
private fun rememberUploadSpeed(uploadedBytes: Long, running: Boolean): Long {
    val latest = rememberUpdatedState(uploadedBytes)
    var speed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(running) {
        speed = 0L
        if (!running) return@LaunchedEffect
        val samples = ArrayDeque<Pair<Long, Long>>()
        while (true) {
            val now = android.os.SystemClock.elapsedRealtime()
            val bytes = latest.value
            // Os bytes recuaram (cancelado, repetido, concluídos dispensados): recomeça a janela.
            if (samples.isNotEmpty() && bytes < samples.last().second) samples.clear()
            samples.addLast(now to bytes)
            while (samples.size > 9) samples.removeFirst()
            val first = samples.first()
            val dt = now - first.first
            speed = if (dt >= 2000) (bytes - first.second) * 1000 / dt else 0L
            kotlinx.coroutines.delay(1000)
        }
    }
    return speed
}

private fun etaSeconds(stats: UploadStats, speed: Long): Long? =
    if (speed > 0 && stats.totalBytes > stats.uploadedBytes) (stats.totalBytes - stats.uploadedBytes) / speed else null

private fun etaLabel(seconds: Long): String = when {
    seconds < 60 -> "falta menos de 1 min".tr()
    seconds < 3600 -> "faltam cerca de %d min".tr().format(((seconds + 30) / 60).coerceAtLeast(1))
    else -> "faltam cerca de %d h %d min".tr().format(seconds / 3600, (seconds % 3600) / 60)
}

internal fun uploadBytesLabel(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024) return "%.1f MB".format(mb)
    val gb = mb / 1024.0
    return "%.2f GB".format(gb)
}

private fun headTitle(stats: UploadStats, paused: Boolean): String = when {
    stats.active > 0 && paused -> "Uploads em pausa".tr()
    stats.active > 0 -> "A carregar %d de %d".tr().format(
        (stats.done.size + 1).coerceAtMost(stats.done.size + stats.active), stats.done.size + stats.active,
    )
    stats.conflicts.isNotEmpty() -> "A aguardar a tua decisão (%d)".tr().format(stats.conflicts.size)
    stats.failed.isNotEmpty() -> trPlural("%d ficheiro falhou", "%d ficheiros falharam", stats.failed.size)
    stats.stalled.isNotEmpty() -> "%d parado(s)".tr().format(stats.stalled.size)
    stats.done.isNotEmpty() -> trPlural("%d ficheiro carregado", "%d ficheiros carregados", stats.done.size)
    else -> "Carregamento".tr()
}

private fun headSubtitle(stats: UploadStats, eta: Long?, withBytes: Boolean): String = when {
    stats.active > 0 -> {
        val bytes = "%s de %s".tr().format(uploadBytesLabel(stats.uploadedBytes), uploadBytesLabel(stats.totalBytes))
        val lead = if (withBytes) bytes else "${stats.percent}%"
        when {
            eta != null -> "$lead · ${etaLabel(eta)}"
            withBytes -> lead
            else -> "$lead · $bytes"
        }
    }
    stats.conflicts.isNotEmpty() -> "Alguns ficheiros já existem no destino".tr()
    stats.problems.isNotEmpty() -> "%d de %d concluídos".tr().format(stats.done.size, stats.done.size + stats.problems.size)
    stats.done.isNotEmpty() -> "${uploadBytesLabel(stats.totalBytes)} · ${"concluído".tr()}"
    else -> ""
}

/**
 * Uploads do explorador: pílula no fundo do ecrã + folha inferior com as
 * secções (falhas, conflitos, a enviar agora, a seguir, concluídos), como o
 * painel da web.
 */
@Composable
fun UploadProgressBanner(
    tasks: List<UploadTask>,
    onDismiss: () -> Unit,
    paused: Boolean = false,
    sheetOpen: Boolean = false,
    onSheetOpenChange: (Boolean) -> Unit = {},
    onPause: () -> Unit = {},
    onResume: () -> Unit = {},
    onCancelRemaining: () -> Unit = {},
    onSkipGroup: (String) -> Unit = {},
    onCancelTask: (String) -> Unit = {},
    onRetryTask: (String) -> Unit = {},
    onRetryFailed: () -> Unit = {},
    onRetryStalled: () -> Unit = {},
    onOverwrite: (String) -> Unit = {},
    onSkip: (String) -> Unit = {},
    onKeepBoth: (String) -> Unit = {},
    // "Aplicar a todos": a decisão vale para os conflitos listados e os que surgirem neste envio.
    onResolveAll: (UploadManager.ConflictAction) -> Unit = {},
    onViewFiles: () -> Unit = {},
) {
    LaunchedEffect(tasks.isEmpty()) { if (tasks.isEmpty() && sheetOpen) onSheetOpenChange(false) }
    if (tasks.isEmpty()) return
    val stats = remember(tasks) { UploadStats(tasks) }
    val speed = rememberUploadSpeed(stats.uploadedBytes, running = stats.uploading.isNotEmpty() && !paused)
    val eta = if (paused) null else etaSeconds(stats, speed)

    UploadPill(
        stats = stats,
        paused = paused,
        eta = eta,
        onOpen = { onSheetOpenChange(true) },
        onPause = onPause,
        onResume = onResume,
        onDismiss = onDismiss,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    )
    if (sheetOpen) UploadSheet(
        tasks = tasks,
        stats = stats,
        paused = paused,
        speed = speed,
        eta = eta,
        onClose = { onSheetOpenChange(false) },
        onDismiss = { onSheetOpenChange(false); onDismiss() },
        onPause = onPause,
        onResume = onResume,
        onCancelRemaining = onCancelRemaining,
        onSkipGroup = onSkipGroup,
        onCancelTask = onCancelTask,
        onRetryTask = onRetryTask,
        onRetryAll = { if (stats.failed.isNotEmpty()) onRetryFailed(); if (stats.stalled.isNotEmpty()) onRetryStalled() },
        onOverwrite = onOverwrite,
        onSkip = onSkip,
        onKeepBoth = onKeepBoth,
        onResolveAll = onResolveAll,
        onViewFiles = { onSheetOpenChange(false); onViewFiles() },
    )
}

// ───────────────────────────── Pílula ─────────────────────────────

@Composable
private fun UploadPill(
    stats: UploadStats,
    paused: Boolean,
    eta: Long?,
    onOpen: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDismiss: (() -> Unit)?,
    modifier: Modifier = Modifier,
    fill: Boolean = true,
) {
    val shape = RoundedCornerShape(22.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), shape)
            .clickable(onClick = onOpen)
            .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        if (stats.active > 0) {
            UploadRing(progress = stats.progress, encrypting = stats.encrypting, paused = paused, size = 40.dp)
        } else {
            val (tint, icon) = statusIcon(stats)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(40.dp).clip(CircleShape).background(tint.copy(alpha = 0.14f)),
            ) { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp)) }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f, fill = fill)) {
            Text(
                headTitle(stats, paused),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = headSubtitle(stats, eta, withBytes = false)
            if (sub.isNotEmpty()) Text(
                sub,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (stats.active > 0 && stats.problems.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(
                "%d com falha".tr().format(stats.problems.size),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.1f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        if (stats.active > 0) {
            IconButton(onClick = if (paused) onResume else onPause, modifier = Modifier.size(40.dp)) {
                Icon(
                    if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                    contentDescription = (if (paused) "Retomar" else "Pausar").tr(),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
        } else if (onDismiss != null) {
            IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Fechar".tr(),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else Spacer(Modifier.width(10.dp))
    }
}

@Composable
private fun statusIcon(stats: UploadStats): Pair<Color, ImageVector> = when {
    stats.conflicts.isNotEmpty() -> Warning to Icons.Outlined.WarningAmber
    stats.failed.isNotEmpty() -> MaterialTheme.colorScheme.error to Icons.Outlined.WarningAmber
    stats.stalled.isNotEmpty() -> Warning to Icons.Outlined.WarningAmber
    stats.done.isNotEmpty() -> MaterialTheme.colorScheme.primary to Icons.Filled.CheckCircle
    else -> MaterialTheme.colorScheme.onSurfaceVariant to Icons.Outlined.CloudUpload
}

// ───────────────────────────── Folha ─────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UploadSheet(
    tasks: List<UploadTask>,
    stats: UploadStats,
    paused: Boolean,
    speed: Long,
    eta: Long?,
    onClose: () -> Unit,
    onDismiss: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancelRemaining: () -> Unit,
    onSkipGroup: (String) -> Unit,
    onCancelTask: (String) -> Unit,
    onRetryTask: (String) -> Unit,
    onRetryAll: () -> Unit,
    onOverwrite: (String) -> Unit,
    onSkip: (String) -> Unit,
    onKeepBoth: (String) -> Unit,
    onResolveAll: (UploadManager.ConflictAction) -> Unit,
    onViewFiles: () -> Unit,
) {
    var confirmReplaceAll by remember { mutableStateOf(false) }
    var nextOpen by remember { mutableStateOf(true) }
    var doneOpen by remember { mutableStateOf(false) }
    // «A seguir»: pastas (o que falta de cada uma) e ficheiros soltos, pela ordem da fila.
    val folderQueue = remember(tasks) {
        stats.queued.filter { it.group?.folder == true }
            .groupBy { it.group!!.key }
            .map { (key, list) -> Triple(key, list.first().group!!.name, list.size) }
    }
    val looseQueue = remember(tasks) { stats.queued.filter { it.group?.folder != true } }
    val recentDone = remember(tasks) { stats.done.takeLast(5).reversed() }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val error = MaterialTheme.colorScheme.error

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 4.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
        },
    ) {
        Column(Modifier.fillMaxWidth()) {
            // Cabeçalho: anel, título, bytes + tempo da fila inteira, pausa.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
            ) {
                if (stats.active > 0) {
                    UploadRing(progress = stats.progress, encrypting = stats.encrypting, paused = paused, size = 52.dp)
                } else {
                    val (tint, icon) = statusIcon(stats)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(52.dp).clip(CircleShape).background(tint.copy(alpha = 0.14f)),
                    ) { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp)) }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(headTitle(stats, paused), fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = headSubtitle(stats, eta, withBytes = true)
                    if (sub.isNotEmpty()) Text(sub, fontSize = 12.5.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (stats.active > 0) {
                    Spacer(Modifier.width(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(onClick = if (paused) onResume else onPause)
                            .padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                    ) {
                        Icon(
                            if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text((if (paused) "Retomar" else "Pausar").tr(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
            // Nota E2E + velocidade.
            val anyEncrypted = remember(tasks) { tasks.any { it.encrypted } }
            if (stats.active > 0 && (anyEncrypted || speed > 0 || paused)) Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
            ) {
                if (anyEncrypted) {
                    Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    if (anyEncrypted) "Cada ficheiro é encriptado neste dispositivo antes de sair.".tr() else "",
                    fontSize = 12.sp,
                    color = muted,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (paused) "Em pausa".tr() else if (speed > 0) "${uploadBytesLabel(speed)}/s" else "",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (paused) muted else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                // Falhas e parados (vermelho): motivo + tentar de novo.
                if (stats.problems.isNotEmpty()) {
                    block(
                        key = "problems",
                        color = error,
                        title = { "%d com falha".tr().format(stats.problems.size) },
                        action = { if (stats.problems.size > 1) SmallAction("Tentar todos".tr(), error, onRetryAll) },
                        items = stats.problems,
                    ) { task ->
                        SheetRow(
                            name = task.name,
                            detail = problemReason(task),
                            detailColor = error,
                            badgeTint = error,
                        ) {
                            IconButton(onClick = { onRetryTask(task.id) }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Filled.Refresh, contentDescription = "Tentar de novo".tr(), tint = error, modifier = Modifier.size(20.dp))
                            }
                            IconButton(onClick = { onCancelTask(task.id) }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Filled.Close, contentDescription = "Remover".tr(), tint = muted, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                // Conflitos (âmbar): decisão por ficheiro ou para todos.
                if (stats.conflicts.isNotEmpty()) {
                    block(
                        key = "conflicts",
                        color = Warning,
                        title = { "A aguardar a tua decisão (%d)".tr().format(stats.conflicts.size) },
                        action = {},
                        // 2+ conflitos, ou 1 com o envio ainda a correr (podem surgir mais).
                        header = if (stats.conflicts.size > 1 || stats.active > 0) {
                            {
                                ConflictBulkBar(
                                    onReplaceAll = { confirmReplaceAll = true },
                                    onKeepAll = { onResolveAll(UploadManager.ConflictAction.KeepBoth) },
                                    onSkipAll = { onResolveAll(UploadManager.ConflictAction.Skip) },
                                )
                            }
                        } else null,
                        items = stats.conflicts,
                    ) { task ->
                        Column {
                            SheetRow(name = task.name, detail = "Já existe · substituir?".tr(), badgeTint = Warning) {}
                            Row(modifier = Modifier.padding(start = 54.dp, bottom = 4.dp)) {
                                val padding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                TextButton(onClick = { onOverwrite(task.id) }, contentPadding = padding) {
                                    Text("Substituir".tr(), fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                                TextButton(onClick = { onKeepBoth(task.id) }, contentPadding = padding) {
                                    Text("Manter ambos".tr(), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                                }
                                TextButton(onClick = { onSkip(task.id) }, contentPadding = padding) {
                                    Text("Ignorar".tr(), fontSize = 13.sp, color = muted, maxLines = 1)
                                }
                            }
                        }
                    }
                }
                // A enviar agora (até 3 em simultâneo).
                if (stats.uploading.isNotEmpty()) {
                    item(key = "now-h") { SectionLabel("A enviar agora".tr()) }
                    itemsIndexed(stats.uploading, key = { _, t -> t.id }) { _, task ->
                        val fraction = (if (task.encrypting) task.encryptProgress else task.progress).coerceIn(0f, 1f)
                        SheetRow(
                            name = task.name,
                            detail = activeDetail(task),
                            progress = fraction,
                        ) {
                            Text("${(fraction * 100).toInt()}%", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            // A finalizar: o servidor já junta as partes — cancelar não o desfaria.
                            IconButton(onClick = { onCancelTask(task.id) }, enabled = !task.finalizing, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Filled.Close, contentDescription = "Cancelar".tr(), tint = muted, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                // A seguir: pastas + próximos 3 ficheiros.
                if (stats.queued.isNotEmpty()) {
                    item(key = "next-h") {
                        SectionLabel("A seguir (%d)".tr().format(stats.queued.size), open = nextOpen, onToggle = { nextOpen = !nextOpen })
                    }
                    if (nextOpen) {
                        itemsIndexed(folderQueue, key = { _, f -> "q-${f.first}" }) { _, (key, name, left) ->
                            SheetRow(
                                name = name,
                                detail = "faltam %d".tr().format(left),
                                folder = true,
                            ) { SmallAction("Ignorar pasta".tr(), muted) { onSkipGroup(key) } }
                        }
                        itemsIndexed(looseQueue.take(3), key = { _, t -> t.id }) { _, task ->
                            SheetRow(
                                name = task.name,
                                detail = "${(if (paused) "Em pausa" else "Em fila").tr()} · ${uploadBytesLabel(task.sizeBytes)}",
                            ) {
                                IconButton(onClick = { onCancelTask(task.id) }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "Cancelar".tr(), tint = muted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                        if (looseQueue.size > 3) item(key = "next-more") {
                            MoreLine("e mais %d, por ordem".tr().format(looseQueue.size - 3))
                        }
                    }
                }
                // Concluídos: os últimos 5.
                if (stats.done.isNotEmpty()) {
                    item(key = "done-h") {
                        SectionLabel("Concluídos (%d)".tr().format(stats.done.size), open = doneOpen, onToggle = { doneOpen = !doneOpen })
                    }
                    if (doneOpen) {
                        itemsIndexed(recentDone, key = { _, t -> t.id }) { _, task ->
                            SheetRow(name = task.name, detail = uploadBytesLabel(task.sizeBytes)) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                            }
                        }
                        if (stats.done.size > recentDone.size) item(key = "done-more") {
                            MoreLine("e mais %d".tr().format(stats.done.size - recentDone.size))
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            ) {
                if (stats.active > 0) {
                    Text("Mantém a app aberta até terminar".tr(), fontSize = 12.sp, color = muted, modifier = Modifier.weight(1f))
                    TextButton(onClick = onCancelRemaining) {
                        Text("Cancelar restantes".tr(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = error, maxLines = 1)
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) {
                        Text("Dispensar".tr(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = muted, maxLines = 1)
                    }
                    if (stats.done.isNotEmpty()) TextButton(onClick = onViewFiles) {
                        Text("Ver ficheiros".tr(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                    }
                }
            }
        }
    }
    // "Substituir todos" apaga os ficheiros antigos de vez: confirma primeiro.
    if (confirmReplaceAll) {
        AlertDialog(
            onDismissRequest = { confirmReplaceAll = false },
            title = { Text("Substituir todos?".tr()) },
            text = { Text("Os ficheiros existentes serão apagados de vez.".tr()) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReplaceAll = false
                    onResolveAll(UploadManager.ConflictAction.Replace)
                }) { Text("Substituir todos".tr(), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmReplaceAll = false }) { Text("Cancelar".tr()) }
            },
        )
    }
}

/** Bloco colorido (falhas / conflitos): cabeçalho + linhas com o mesmo fundo, cantos só nas pontas. */
private fun LazyListScope.block(
    key: String,
    color: Color,
    title: @Composable () -> String,
    action: @Composable () -> Unit,
    items: List<UploadTask>,
    header: (@Composable () -> Unit)? = null,
    row: @Composable (UploadTask) -> Unit,
) {
    item(key = "$key-h") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 10.dp)
                .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                .background(color.copy(alpha = 0.1f)),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 6.dp),
            ) {
                Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(title(), fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
                action()
            }
            header?.invoke()
        }
    }
    itemsIndexed(items, key = { _, t -> "$key-${t.id}" }) { index, task ->
        val shape: Shape = if (index == items.lastIndex) RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp) else RoundedCornerShape(0.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .clip(shape)
                .background(color.copy(alpha = 0.1f)),
        ) { row(task) }
    }
}

@Composable
private fun SectionLabel(text: String, open: Boolean? = null, onToggle: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier)
            .padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
    ) {
        Text(
            text.uppercase(),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (open != null) Icon(
            if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            contentDescription = (if (open) "Encolher" else "Expandir").tr(),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun MoreLine(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 66.dp, end = 20.dp, top = 2.dp, bottom = 6.dp),
    )
}

@Composable
private fun SmallAction(label: String, color: Color, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
    }
}

/** Linha da folha: selo da extensão (ou pasta) · nome + detalhe (+ barra) · ações. */
@Composable
private fun SheetRow(
    name: String,
    detail: String,
    detailColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    badgeTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    folder: Boolean = false,
    progress: Float? = null,
    trailing: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(badgeTint.copy(alpha = 0.12f)),
        ) {
            // Selo da extensão (APK, JSON, PDF…), como no painel da web.
            val ext = if (folder) "" else co.golink.tester.domain.files.extOf(name).take(4).uppercase()
            when {
                folder -> Icon(Icons.Filled.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                ext.isNotEmpty() -> Text(ext, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = badgeTint, maxLines = 1)
                else -> Icon(Icons.Outlined.InsertDriveFile, contentDescription = null, tint = badgeTint, modifier = Modifier.size(17.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(name, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, fontSize = 12.sp, color = detailColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (progress != null) {
                Spacer(Modifier.height(5.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        trailing()
    }
}

@Composable
private fun ConflictBulkBar(onReplaceAll: () -> Unit, onKeepAll: () -> Unit, onSkipAll: () -> Unit) {
    val padding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
    Column(modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp)) {
        Text("Aplicar a todos:".tr(), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onReplaceAll, contentPadding = padding) {
                Text("Substituir todos".tr(), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            TextButton(onClick = onKeepAll, contentPadding = padding) {
                Text("Manter todos".tr(), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            }
            TextButton(onClick = onSkipAll, contentPadding = padding) {
                Text("Ignorar todos".tr(), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

private fun problemReason(task: UploadTask): String = when {
    task.state == UploadTask.State.Stalled -> "Parado — sem progresso".tr()
    !task.errorMessage.isNullOrBlank() -> task.errorMessage
    task.networkError -> "Sem ligação · retoma automaticamente".tr()
    else -> "Falhou · tentar de novo".tr()
}

private fun activeDetail(task: UploadTask): String = when {
    task.waitingForNetwork -> "Sem ligação · retoma automaticamente".tr()
    task.finalizing -> "A finalizar…".tr()
    task.encrypting -> "A encriptar neste dispositivo".tr()
    else -> {
        val uploaded = (task.progress.toDouble() * task.sizeBytes).roundToLong()
        "%s de %s".tr().format(uploadBytesLabel(uploaded), uploadBytesLabel(task.sizeBytes))
    }
}

/**
 * Anel de progresso com a % dentro (como na web) e, quando o ficheiro vai
 * cifrado, um cadeado a pulsar no canto. Em pausa fica cinzento.
 */
@Composable
internal fun UploadRing(progress: Float, encrypting: Boolean, paused: Boolean = false, size: Dp = 42.dp) {
    val tint = if (paused) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
    val track = tint.copy(alpha = 0.15f)
    val fraction = progress.coerceIn(0f, 1f)
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize().padding(2.dp)) {
            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
            drawArc(track, 0f, 360f, useCenter = false, style = stroke)
            drawArc(tint, -90f, 360f * fraction, useCenter = false, style = stroke)
        }
        Text(
            "${(fraction * 100).toInt()}%",
            fontSize = (size.value * 0.26f).sp,
            fontWeight = FontWeight.Bold,
            color = if (paused) tint else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        if (encrypting && !paused) LockBadge(Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun LockBadge(modifier: Modifier = Modifier) {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "upload-ring")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(800),
            androidx.compose.animation.core.RepeatMode.Reverse,
        ),
        label = "lock",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .graphicsLayer { scaleX = pulse; scaleY = pulse }
            .size(16.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface)
            .padding(2.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
    ) {
        Icon(Icons.Filled.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(8.dp))
    }
}

@dagger.hilt.android.lifecycle.HiltViewModel
class UploadPillViewModel @javax.inject.Inject constructor(
    val uploadManager: co.golink.tester.data.upload.UploadManager,
) : androidx.lifecycle.ViewModel()

/**
 * Pílula global (Calendar, Pass, Notes, Legacy…): o envio continua em fundo e
 * aqui só se vê o progresso e a pausa; tocar leva aos Ficheiros, onde está a
 * folha completa com as ações. Só aparece com envios do explorador em curso.
 */
@Composable
fun UploadMiniPill(
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: UploadPillViewModel = androidx.hilt.navigation.compose.hiltViewModel(),
) {
    val all by viewModel.uploadManager.tasks.collectAsStateWithLifecycle()
    val paused by viewModel.uploadManager.paused.collectAsStateWithLifecycle()
    val stats = remember(all) { UploadStats(all.filterNot { it.mobileBackup }) }
    if (stats.active == 0) return
    val speed = rememberUploadSpeed(stats.uploadedBytes, running = stats.uploading.isNotEmpty() && !paused)
    UploadPill(
        stats = stats,
        paused = paused,
        eta = if (paused) null else etaSeconds(stats, speed),
        onOpen = onOpen,
        onPause = viewModel.uploadManager::pause,
        onResume = viewModel.uploadManager::resume,
        onDismiss = null,
        modifier = modifier.navigationBarsPadding().padding(12.dp),
        fill = false,
    )
}
