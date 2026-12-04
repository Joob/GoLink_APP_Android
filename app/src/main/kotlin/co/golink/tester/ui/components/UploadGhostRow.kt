package co.golink.tester.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import co.golink.tester.data.upload.UploadTask
import co.golink.tester.ui.i18n.tr
import co.golink.tester.ui.theme.Warning
import kotlin.math.roundToLong

internal enum class UploadGhostState { Uploading, Queued, Paused, Failed, Stalled, Conflict }

/** Linha de upload na listagem: uma por pasta de topo (upload de pasta) ou por ficheiro solto. */
internal data class UploadGhost(
    val key: String,
    val name: String,
    val folder: Boolean,
    /** Pasta já criada no servidor: tocar abre-a (e a linha real fica escondida). */
    val folderId: String?,
    val state: UploadGhostState,
    val progress: Float,
    val done: Int,
    val total: Int,
    val bytes: Long,
    /** Linha-resumo dos ficheiros soltos sem linha própria: [more] em fila, [problems] com problemas. */
    val summary: Boolean = false,
    val more: Int = 0,
    val problems: Int = 0,
    /** Resumo por baixo de linhas de ficheiro («e mais N») ou sozinho («N na fila»). */
    val afterRows: Boolean = false,
)

/** Ficheiros soltos com linha própria na listagem (os que estão a enviar); o resto vai no resumo. */
internal const val MAX_FILE_GHOSTS = 3
private const val SUMMARY_KEY = "summary"

/**
 * Uploads por terminar cujo destino é a pasta [dest], pela ordem da fila: uma
 * linha por pasta de topo, os ficheiros soltos a enviar (máx. [MAX_FILE_GHOSTS])
 * e uma linha-resumo com o resto (fila, conflitos, falhados, parados) — com
 * centenas de ficheiros a lista não cresce. [settled]: concluídos que a
 * listagem já mostra; os outros concluídos mantêm a linha até a real chegar.
 */
internal fun buildUploadGhosts(
    tasks: List<UploadTask>,
    dest: String?,
    paused: Boolean,
    settled: Set<String> = emptySet(),
): List<UploadGhost> {
    val groups = LinkedHashMap<String, MutableList<UploadTask>>()
    tasks.forEach { t ->
        val g = t.group ?: return@forEach
        if (t.mobileBackup || g.dest != dest || t.state == UploadTask.State.Cancelled) return@forEach
        groups.getOrPut(g.key) { mutableListOf() } += t
    }
    val folders = ArrayList<UploadGhost>()
    val files = ArrayList<UploadGhost>()
    var more = 0
    var problems = 0
    groups.forEach { (key, list) ->
        val pending = list.filter { it.state != UploadTask.State.Completed }
        if (list.first().group!!.folder) {
            if (pending.isNotEmpty()) folders += ghostOf(key, list, pending, paused)
            return@forEach
        }
        when {
            // Concluído: a linha fica até a listagem recarregar com o ficheiro real.
            pending.isEmpty() -> if (list.any { it.id !in settled }) {
                if (files.size < MAX_FILE_GHOSTS) files += ghostOf(key, list, list, paused).copy(state = UploadGhostState.Uploading, progress = 1f)
            }
            pending.any { it.state == UploadTask.State.Uploading } ->
                if (files.size < MAX_FILE_GHOSTS) files += ghostOf(key, list, pending, paused) else more++
            pending.any { it.state == UploadTask.State.Queued } -> more++
            else -> problems++
        }
    }
    if (more == 0 && problems == 0) return folders + files
    val summary = UploadGhost(
        key = SUMMARY_KEY, name = "", folder = false, folderId = null,
        state = when {
            problems > 0 -> UploadGhostState.Failed
            paused -> UploadGhostState.Paused
            else -> UploadGhostState.Queued
        },
        progress = 0f, done = 0, total = more + problems, bytes = 0,
        summary = true, more = more, problems = problems, afterRows = files.isNotEmpty(),
    )
    return folders + files + summary
}

private fun ghostOf(key: String, list: List<UploadTask>, pending: List<UploadTask>, paused: Boolean): UploadGhost {
    val g = list.first().group!!
    // Só conta para a barra o que ainda pode chegar ao fim (como no painel).
    val counted = list.filter {
        it.state == UploadTask.State.Completed || it.state == UploadTask.State.Uploading || it.state == UploadTask.State.Queued
    }
    val total = counted.sumOf { it.sizeBytes }
    val sent = counted.sumOf {
        if (it.state == UploadTask.State.Completed) it.sizeBytes else (it.progress.toDouble() * it.sizeBytes).roundToLong()
    }
    val state = when {
        pending.any { it.state == UploadTask.State.Uploading } -> UploadGhostState.Uploading
        pending.any { it.state == UploadTask.State.Queued } -> if (paused) UploadGhostState.Paused else UploadGhostState.Queued
        pending.any { it.state == UploadTask.State.Conflict } -> UploadGhostState.Conflict
        pending.any { it.state == UploadTask.State.Failed } -> UploadGhostState.Failed
        else -> UploadGhostState.Stalled
    }
    return UploadGhost(
        key = key,
        name = g.name,
        folder = g.folder,
        folderId = g.folderId,
        state = state,
        progress = if (total > 0) (sent.toFloat() / total).coerceIn(0f, 1f) else 0f,
        done = list.count { it.state == UploadTask.State.Completed },
        total = list.size,
        bytes = list.sumOf { it.sizeBytes },
    )
}

/** «e mais N na fila · M com problemas»: abre o painel de uploads. */
@Composable
private fun UploadGhostSummaryRow(ghost: UploadGhost, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val parts = buildList {
        if (ghost.more > 0) add((if (ghost.afterRows) "e mais %d na fila" else "%d ficheiro(s) na fila").tr().format(ghost.more))
        if (ghost.problems > 0) add("%d com problemas".tr().format(ghost.problems))
        if (ghost.state == UploadGhostState.Paused) add("Em pausa".tr())
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            parts.joinToString(" · "),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (ghost.problems > 0) MaterialTheme.colorScheme.error else muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = muted, modifier = Modifier.size(20.dp))
    }
}

/**
 * Cartão cinzento, com o feitio do [BrowseItemRow]: barra lateral da cor do
 * estado, nome esbatido, estado + barra fina, tamanho à direita.
 */
@Composable
internal fun UploadGhostRow(ghost: UploadGhost, onClick: () -> Unit, modifier: Modifier = Modifier, large: Boolean = false) {
    if (ghost.summary) {
        UploadGhostSummaryRow(ghost, onClick, modifier)
        return
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = when (ghost.state) {
        UploadGhostState.Uploading -> MaterialTheme.colorScheme.primary
        UploadGhostState.Failed -> MaterialTheme.colorScheme.error
        UploadGhostState.Stalled, UploadGhostState.Conflict -> Warning
        UploadGhostState.Queued, UploadGhostState.Paused -> muted.copy(alpha = 0.5f)
    }
    val status = when (ghost.state) {
        UploadGhostState.Uploading -> "A carregar · %d%%".tr().format((ghost.progress * 100).toInt())
        UploadGhostState.Queued -> "Em fila".tr()
        UploadGhostState.Paused -> "Em pausa".tr()
        UploadGhostState.Failed -> "Falhou".tr()
        UploadGhostState.Stalled -> "Parado — sem progresso".tr()
        UploadGhostState.Conflict -> "A aguardar decisão".tr()
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(accent))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f).padding(start = 7.dp, end = 14.dp, top = if (large) 12.dp else 8.dp, bottom = if (large) 12.dp else 8.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(muted.copy(alpha = 0.1f)),
            ) {
                val ext = if (ghost.folder) "" else co.golink.tester.domain.files.extOf(ghost.name).take(4).uppercase()
                when {
                    ghost.folder -> Icon(Icons.Filled.Folder, contentDescription = null, tint = muted.copy(alpha = 0.7f), modifier = Modifier.size(24.dp))
                    ext.isNotEmpty() -> Text(ext, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = muted, maxLines = 1)
                    else -> Icon(Icons.Outlined.InsertDriveFile, contentDescription = null, tint = muted, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    ghost.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    maxLines = if (large) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    if (ghost.folder) "${ghost.done} / ${ghost.total} · $status" else status,
                    fontSize = 12.5.sp,
                    color = if (ghost.state == UploadGhostState.Failed) MaterialTheme.colorScheme.error else muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (ghost.state == UploadGhostState.Uploading || (ghost.progress > 0f && ghost.state == UploadGhostState.Paused)) {
                    Spacer(Modifier.height(5.dp))
                    LinearProgressIndicator(
                        progress = { ghost.progress },
                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                        color = accent,
                        trackColor = muted.copy(alpha = 0.15f),
                    )
                }
            }
            Text(
                if (ghost.bytes > 0) co.golink.tester.ui.common.formatBytes(ghost.bytes) else "—",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = muted,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}
