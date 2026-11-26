package co.golink.tester.ui.components

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxHeight
import co.golink.tester.ui.i18n.tr
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import co.golink.tester.domain.browse.BrowseItem
import co.golink.tester.domain.browse.TeamMember
import co.golink.tester.ui.common.relativeAgo

// Candidatos a preview, por ordem: thumbnail do servidor e, como fallback, o
// próprio ficheiro. Logo após um upload o thumbnail ainda não foi gerado
// (null ou 404) — sem o fallback o ícone ficava genérico até nova visita.
// Para vídeos o VideoFrameDecoder do Coil extrai um frame do ficheiro.
private fun previewCandidates(item: BrowseItem.File): List<String> = when (item.type) {
    "image", "video" -> listOfNotNull(
        item.thumbnailUrl?.takeIf { it.isNotBlank() },
        item.fileUrl?.takeIf { it.isNotBlank() },
    )
    else -> emptyList()
}

// Preview de imagem/vídeo com fallback: se um candidato falhar (thumbnail
// ainda por gerar, URL assinado expirado), tenta o seguinte; esgotados todos,
// volta ao ícone genérico do tipo.
@Composable
internal fun FilePreview(
    item: BrowseItem.File,
    iconSize: Dp,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    // E2E: thumbnail cifrado — decifra em memória (não há URL do servidor).
    if (item.encrypted && (item.type == "image" || item.type == "video")) {
        Box(modifier = modifier) {
            EncryptedThumbnail(
                fileId = item.id,
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                fallback = {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        FileTypeIcon(item, Modifier.height(iconSize))
                    }
                },
            )
            if (item.type == "video") {
                PlayBadge(Modifier.align(Alignment.Center))
            }
        }
        return
    }

    val candidates = remember(item.id, item.thumbnailUrl, item.fileUrl) { previewCandidates(item) }
    var index by remember(candidates) { mutableIntStateOf(0) }
    if (index >= candidates.size) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            FileTypeIcon(item, Modifier.height(iconSize))
        }
    } else {
        Box(modifier = modifier) {
            val ctx = LocalContext.current
            val url = candidates[index]
            val req = remember(url) {
                ImageRequest.Builder(ctx)
                    .data(url)
                    .setHeader("Accept", "*/*")
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = req,
                contentDescription = null,
                contentScale = contentScale,
                onState = { state -> if (state is AsyncImagePainter.State.Error) index++ },
                modifier = Modifier.fillMaxSize(),
            )
            if (item.type == "video") {
                PlayBadge(Modifier.align(Alignment.Center))
            }
        }
    }
}

@Composable
private fun PlayBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(24.dp)
            .background(Color.Black.copy(alpha = 0.45f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.PlayArrow,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(16.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.itemClicks(onClick: () -> Unit, onLongClick: () -> Unit, clicks: Modifier?): Modifier =
    if (clicks != null) then(clicks) else combinedClickable(onClick = onClick, onLongClick = onLongClick)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BrowseItemRow(
    item: BrowseItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onMoreClick: () -> Unit = onLongClick,
    onMembersClick: ((List<TeamMember>) -> Unit)? = null,
    // false = sem o botão ⋮ (pesquisa: só abrir, como no Spotlight da web).
    showMore: Boolean = true,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    // Itens partilhados: botão de copiar link ao lado do ⋮ (null = sem botão).
    onCopyLinkClick: (() -> Unit)? = null,
    // Zoom por pinça, nível 0: miniatura grande e nome em 2 linhas.
    large: Boolean = false,
    // Maior item da lista: escala da barra de tamanho (0 = sem barra).
    maxBytes: Long = 0,
    // Substitui os cliques (ex.: arrastar para pasta, ver dragToFolderClicks).
    clicks: Modifier? = null,
) {
    // Cartão branco (mockup 2026-11): selecionado = contorno 2dp + fundo do tema e ✓ redondo.
    val isSel = selected && selectionMode
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .itemClicks(onClick, onLongClick, clicks),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = selectionContainer(isSel)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(2.dp, if (isSel) MaterialTheme.colorScheme.primary else Color.Transparent),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 2.dp, top = if (large) 12.dp else 8.dp, bottom = if (large) 12.dp else 8.dp),
        ) {
            if (selectionMode) {
                SelectCircle(selected)
                Spacer(Modifier.width(10.dp))
            }
            Leading(item, large, tile = !large)
            Spacer(Modifier.width(if (large) 14.dp else 12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.name,
                    style = if (large) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = if (large) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                // "5 itens · 7 mai 2026" / "JPG · 7 jul 2026".
                Text(
                    listOf(cardDetail(item), co.golink.tester.ui.common.formatDay(rowDateIso(item)))
                        .filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val members = (item as? BrowseItem.Folder)?.members.orEmpty()
                if (item is BrowseItem.Folder && members.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    MemberAvatarRow(
                        members = members,
                        onClick = onMembersClick?.let { cb -> { cb(members) } },
                    )
                }
            }
            val bytes = when (item) {
                is BrowseItem.Folder -> item.filesizeBytes
                is BrowseItem.File -> item.filesizeBytes
            }
            Text(
                if (bytes > 0) co.golink.tester.ui.common.formatBytes(bytes) else "—",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp, end = if (selectionMode) 12.dp else 0.dp),
            )
            if (onCopyLinkClick != null && !selectionMode) {
                CopyLinkButton(onCopyLinkClick, Modifier.size(40.dp), iconSize = 18.dp)
            }
            if (!selectionMode && showMore) {
                IconButton(onClick = onMoreClick, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "Mais opções".tr(),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

// Círculo de seleção (vazio / ✓ verde), como no mockup.
@Composable
private fun SelectCircle(checked: Boolean) {
    val primary = MaterialTheme.colorScheme.primary
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(22.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(if (checked) primary else Color.Transparent)
            .border(2.dp, if (checked) primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), androidx.compose.foundation.shape.CircleShape),
    ) {
        if (checked) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
    }
}

// Pastas: "5 itens"; ficheiros: extensão ("JPG") ou estado da análise.
private fun cardDetail(item: BrowseItem): String = when (item) {
    is BrowseItem.Folder -> item.devicePath ?: item.itemCount?.let { if (it == 1) "1 item".tr() else "%d itens".tr().format(it) }.orEmpty()
    is BrowseItem.File -> scanLabel(item)
        ?: co.golink.tester.domain.files.extOf(item.name).takeIf { it.isNotEmpty() && it.length <= 5 }?.uppercase()
        ?: ""
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BrowseItemGridCard(
    item: BrowseItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onMoreClick: () -> Unit = onLongClick,
    onMembersClick: ((List<TeamMember>) -> Unit)? = null,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    onCopyLinkClick: (() -> Unit)? = null,
    // Secção "Pastas": cartão horizontal compacto (ícone · nome · "2 itens · 8 MB" · ⋮).
    compactFolder: Boolean = false,
    // Zoom por pinça: NORMAL (2 col.), SMALL (3 col.), TINY (5 col., só miniatura).
    density: CardDensity = CardDensity.NORMAL,
    clicks: Modifier? = null,
) {
    if (compactFolder && item is BrowseItem.Folder) {
        if (density == CardDensity.NORMAL) CompactFolderCard(item, onClick, onLongClick, onMoreClick, selected, selectionMode, clicks)
        else FolderTile(item, onClick, onLongClick, onMoreClick, selected, selectionMode, clicks)
        return
    }
    if (density == CardDensity.TINY) {
        TinyTile(item, onClick, onLongClick, onMoreClick, selected, selectionMode, clicks)
        return
    }
    val small = density == CardDensity.SMALL
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .itemClicks(onClick, onLongClick, clicks),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = selectionContainer(selected && selectionMode)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = selectionBorder(selected && selectionMode),
    ) {
        Column(modifier = Modifier.padding(if (small) 6.dp else 8.dp)) {
            Box(modifier = Modifier.fillMaxWidth()) {
                if (selectionMode) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onClick() },
                        modifier = Modifier.align(Alignment.TopStart).size(if (small) 20.dp else 24.dp),
                    )
                }
                if (onCopyLinkClick != null && !selectionMode && !small) {
                    CopyLinkButton(
                        onCopyLinkClick,
                        Modifier.align(Alignment.TopEnd).padding(end = 30.dp).size(28.dp),
                        iconSize = 16.dp,
                    )
                }
                IconButton(
                    onClick = onMoreClick,
                    enabled = !selectionMode,
                    // 3 colunas: o ⋮ era minúsculo (22/15 dp) e passava despercebido.
                    modifier = Modifier.align(Alignment.TopEnd).size(28.dp),
                ) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "Mais opções".tr(),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    // Área de pré-visualização mais alta (era 1.6f) para caberem
                    // ícones/miniaturas maiores no modo grelha.
                    .aspectRatio(if (small) 1f else 1.25f)
                    .clip(RoundedCornerShape(if (small) 8.dp else 10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                when (item) {
                    is BrowseItem.Folder -> {
                        val tint = parseHexColor(item.color) ?: MaterialTheme.colorScheme.primary
                        if (!item.emoji.isNullOrBlank()) {
                            Text(item.emoji, fontSize = 56.sp)
                        } else {
                            Icon(
                                Icons.Filled.Folder,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(80.dp),
                            )
                        }
                        // Member avatars overlay at bottom-start
                        if (item.members.isNotEmpty()) {
                            MemberAvatarRow(
                                members = item.members,
                                size = 20.dp,
                                onClick = onMembersClick?.let { cb -> { cb(item.members) } },
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(start = 4.dp, bottom = 4.dp),
                            )
                        }
                    }
                    is BrowseItem.File -> {
                        // Documentos: "página" com a etiqueta da extensão (como na web).
                        if (item.type == "image" || item.type == "video" || item.type == "audio") {
                            FilePreview(
                                item = item,
                                iconSize = if (small) 48.dp else 80.dp,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            DocPlaceholder(item, Modifier.fillMaxSize())
                        }
                        if (!item.filesize.isNullOrBlank() && !small) {
                            SizeBadge(item.filesize, Modifier.align(Alignment.BottomEnd))
                        }
                    }
                }
                if (item.share != null) {
                    ShareBadge(modifier = Modifier.align(Alignment.BottomStart).padding(6.dp), expired = item.share?.active == false)
                }
            }
            Spacer(Modifier.height(if (small) 4.dp else 6.dp))
            Text(
                item.name,
                style = if (small) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!small) Text(
                if (item is BrowseItem.File) gridMetaFor(item) else metaFor(item),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// Grelha: o tamanho já vai no selo da miniatura → "Vídeo · 16 out 2026".
private fun gridMetaFor(item: BrowseItem.File): String {
    val date = (item.capturedAtIso ?: item.createdAtIso)?.let { co.golink.tester.ui.common.formatDay(it) }
        ?.takeIf { it.isNotEmpty() } ?: item.createdAt
    return listOfNotNull(scanLabel(item), fileTypeLabel(item), date).joinToString(" · ")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactFolderCard(
    item: BrowseItem.Folder,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMoreClick: () -> Unit,
    selected: Boolean,
    selectionMode: Boolean,
    clicks: Modifier?,
) {
    val tint = parseHexColor(item.color) ?: MaterialTheme.colorScheme.primary
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .itemClicks(onClick, onLongClick, clicks),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = selectionContainer(selected && selectionMode)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = selectionBorder(selected && selectionMode),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 0.dp),
        ) {
            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = { onClick() }, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(6.dp))
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                if (!item.emoji.isNullOrBlank()) {
                    Text(item.emoji, fontSize = 18.sp)
                } else {
                    Icon(Icons.Filled.Folder, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                }
                item.share?.let { ShareBadge(Modifier.align(Alignment.BottomEnd).size(14.dp), expired = !it.active) }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    metaFor(item),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onMoreClick, enabled = !selectionMode, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = "Mais opções".tr(),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

enum class CardDensity { NORMAL, SMALL, TINY }

/** Nível de zoom (0–4) → densidade do cartão da grelha. */
fun cardDensityFor(zoomLevel: Int): CardDensity = when (zoomLevel) {
    3 -> CardDensity.SMALL
    4 -> CardDensity.TINY
    else -> CardDensity.NORMAL
}

// Grelha de 3: pasta em mosaico vertical (ícone + nome).
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderTile(
    item: BrowseItem.Folder,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMoreClick: () -> Unit,
    selected: Boolean,
    selectionMode: Boolean,
    clicks: Modifier?,
) {
    val tint = parseHexColor(item.color) ?: MaterialTheme.colorScheme.primary
    Card(
        modifier = Modifier.fillMaxWidth().itemClicks(onClick, onLongClick, clicks),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = selectionContainer(selected && selectionMode)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = selectionBorder(selected && selectionMode),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp),
            ) {
                if (!item.emoji.isNullOrBlank()) Text(item.emoji, fontSize = 28.sp)
                else Icon(Icons.Filled.Folder, contentDescription = null, tint = tint, modifier = Modifier.size(36.dp))
                Spacer(Modifier.height(4.dp))
                Text(
                    item.name,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Seleção: quadrado no canto do cartão, como nos ficheiros.
            if (selectionMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onClick() },
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(20.dp),
                )
            } else {
                TileMoreButton(onMoreClick, Modifier.align(Alignment.TopEnd), scrim = false)
            }
        }
    }
}

/**
 * ⋮ das grelhas densas (3 colunas e compacta), no canto do mosaico. Alvo de
 * toque de 30 dp; com [scrim] leva um disco escuro para se ler por cima das
 * miniaturas de fotos e vídeos.
 */
@Composable
private fun TileMoreButton(onClick: () -> Unit, modifier: Modifier = Modifier, scrim: Boolean = true) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(30.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (scrim) Color.Black.copy(alpha = 0.42f) else Color.Transparent),
        ) {
            Icon(
                Icons.Filled.MoreVert,
                contentDescription = "Mais opções".tr(),
                tint = if (scrim) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(if (scrim) 15.dp else 18.dp),
            )
        }
    }
}

// Grelha de 5: só a miniatura (ícone da extensão nos documentos), sem texto; ⋮ no canto.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TinyTile(
    item: BrowseItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMoreClick: () -> Unit,
    selected: Boolean,
    selectionMode: Boolean,
    clicks: Modifier?,
) {
    val active = selected && selectionMode
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .then(if (active) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp)) else Modifier)
            .itemClicks(onClick, onLongClick, clicks),
        contentAlignment = Alignment.Center,
    ) {
        when (item) {
            is BrowseItem.Folder -> Icon(
                Icons.Filled.Folder, contentDescription = item.name,
                tint = parseHexColor(item.color) ?: MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxSize(0.6f),
            )
            is BrowseItem.File ->
                if (item.type == "image" || item.type == "video") FilePreview(item, iconSize = 32.dp, modifier = Modifier.fillMaxSize())
                else FileTypeIcon(item, Modifier.fillMaxHeight(0.6f))
        }
        if (selectionMode) {
            Checkbox(checked = selected, onCheckedChange = { onClick() }, modifier = Modifier.align(Alignment.TopStart).size(20.dp))
        } else {
            TileMoreButton(onMoreClick, Modifier.align(Alignment.TopEnd))
        }
    }
}

/** Grelha de 5: as pastas numa faixa horizontal de chips (ícone + nome). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FolderChipsRow(
    folders: List<BrowseItem.Folder>,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    onClick: (BrowseItem) -> Unit,
    onLongClick: (BrowseItem) -> Unit,
    onMoreClick: ((BrowseItem) -> Unit)? = null,
) {
    androidx.compose.foundation.lazy.LazyRow(
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(folders.size, key = { folders[it].id }) { i ->
            val f = folders[i]
            val active = selectionMode && f.id in selectedIds
            val tint = parseHexColor(f.color) ?: MaterialTheme.colorScheme.primary
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    .border(1.dp, if (active) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(50))
                    .combinedClickable(onClick = { onClick(f) }, onLongClick = { onLongClick(f) })
                    .padding(start = 10.dp, end = if (onMoreClick != null && !selectionMode) 2.dp else 12.dp, top = 3.dp, bottom = 3.dp)
                    .heightIn(min = 30.dp),
            ) {
                if (!f.emoji.isNullOrBlank()) Text(f.emoji, fontSize = 14.sp)
                else Icon(Icons.Filled.Folder, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    f.name,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
                if (onMoreClick != null && !selectionMode) {
                    TileMoreButton({ onMoreClick(f) }, scrim = false)
                }
            }
        }
    }
}

// Miniatura de documento: ícone colorido da extensão (PDF, TXT, APK…), como na web.
@Composable
private fun DocPlaceholder(item: BrowseItem.File, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        contentAlignment = Alignment.Center,
    ) {
        FileTypeIcon(item, Modifier.fillMaxHeight(0.62f))
    }
}

@Composable
internal fun MemberAvatarRow(
    members: List<TeamMember>,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 24.dp,
    maxVisible: Int = 4,
    onClick: (() -> Unit)? = null,
) {
    val visible = members.take(maxVisible)
    val overflow = members.size - maxVisible
    val overlap = (size * 0.35f)

    Row(
        modifier = modifier
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.height(size)) {
            visible.forEachIndexed { i, member ->
                MemberAvatar(
                    member = member,
                    size = size,
                    modifier = Modifier.offset(x = overlap * i),
                )
            }
            if (overflow > 0) {
                Box(
                    modifier = Modifier
                        .offset(x = overlap * visible.size)
                        .size(size)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "+$overflow",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = (size.value * 0.38f).sp,
                    )
                }
            }
        }
        val extraWidth = overlap * (visible.size - 1) + if (overflow > 0) overlap else 0.dp
        Spacer(Modifier.width(extraWidth + 6.dp))
        if (onClick != null) {
            Text(
                "${members.size} membro${if (members.size != 1) "s" else ""}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun MemberAvatar(
    member: TeamMember,
    size: androidx.compose.ui.unit.Dp = 28.dp,
    modifier: Modifier = Modifier,
) {
    val borderMod = Modifier
        .size(size)
        .clip(CircleShape)
        .background(MaterialTheme.colorScheme.surface)
    // Avatar que não carrega (link expirado, ficheiro em falta): mostra as iniciais.
    var avatarFailed by remember(member.avatarUrl) { androidx.compose.runtime.mutableStateOf(false) }
    Box(modifier = modifier.size(size)) {
    Box(modifier = borderMod.padding(1.dp)) {
        if (!member.avatarUrl.isNullOrBlank() && !avatarFailed) {
            val ctx = LocalContext.current
            val req = remember(member.avatarUrl) {
                ImageRequest.Builder(ctx)
                    .data(member.avatarUrl)
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = req,
                contentDescription = member.name,
                contentScale = ContentScale.Crop,
                onError = { avatarFailed = true },
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape),
            )
        } else {
            val bg = parseHexColor(member.color) ?: MaterialTheme.colorScheme.primary
            val initials = member.name
                ?.split(" ")
                ?.mapNotNull { it.firstOrNull()?.uppercaseChar()?.toString() }
                ?.take(2)
                ?.joinToString("") ?: member.email.take(1).uppercase()
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(bg),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    initials,
                    color = Color.White,
                    fontSize = (size.value * 0.38f).sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
    // Online agora (como o ponto verde da web).
    if (member.online) {
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size((size.value * 0.32f).coerceAtLeast(8f).dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface)
                .padding(1.5.dp)
                .clip(CircleShape)
                .background(Color(0xFF22C55E)),
        )
    }
    }
}

@Composable
internal fun Leading(item: BrowseItem, large: Boolean = false, tile: Boolean = false) {
    val boxSize = if (large) 68.dp else 44.dp
    val iconSize = if (large) 56.dp else 38.dp
    Box(modifier = Modifier.size(boxSize)) {
        when (item) {
            is BrowseItem.Folder -> {
                val tint = parseHexColor(item.color) ?: MaterialTheme.colorScheme.primary
                Box(
                    // Lista em cartões: pasta num mosaico com a cor do tema (12%).
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (tile) Modifier.background(tint.copy(alpha = 0.12f), RoundedCornerShape(12.dp)) else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!item.emoji.isNullOrBlank()) {
                        Text(item.emoji, fontSize = if (large) 40.sp else 28.sp)
                    } else {
                        Icon(
                            Icons.Filled.Folder,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(if (tile) 24.dp else iconSize),
                        )
                    }
                }
            }
            is BrowseItem.File -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    val hasPreview = previewCandidates(item).isNotEmpty()
                    if (hasPreview) {
                        FilePreview(
                            item = item,
                            iconSize = iconSize,
                            modifier = Modifier
                                .size(boxSize)
                                .clip(RoundedCornerShape(if (tile) 12.dp else 8.dp)),
                        )
                    } else {
                        FileTypeIcon(item, Modifier.height(iconSize))
                    }
                }
            }
        }
        if (item.share != null) {
            ShareBadge(modifier = Modifier.align(Alignment.BottomEnd), expired = item.share?.active == false)
        }
    }
}

// Seleção (multi-select): fundo verde suave + contorno do tema, como na web.
@Composable
private fun selectionContainer(active: Boolean): Color =
    if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.07f) else MaterialTheme.colorScheme.surface

@Composable
private fun selectionBorder(active: Boolean) = androidx.compose.foundation.BorderStroke(
    1.dp,
    if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
)

@Composable
private fun CopyLinkButton(onClick: () -> Unit, modifier: Modifier, iconSize: Dp) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(
            Icons.Outlined.Link,
            contentDescription = "Copiar link".tr(),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun ShareBadge(modifier: Modifier = Modifier, expired: Boolean = false) {
    // Expirado/esgotado: a vermelho, como o badge "expirado" da web.
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .size(18.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(if (expired) colors.error else colors.primary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.Link,
            contentDescription = (if (expired) "Expirado" else "Partilhado").tr(),
            tint = if (expired) colors.onError else colors.onPrimary,
            modifier = Modifier.size(11.dp),
        )
    }
}

internal fun parseHexColor(hex: String?): Color? {
    if (hex.isNullOrBlank()) return null
    val cleaned = hex.removePrefix("#")
    return runCatching {
        when (cleaned.length) {
            6 -> Color(0xFF000000 or cleaned.toLong(16))
            8 -> Color(cleaned.toLong(16))
            else -> null
        }
    }.getOrNull()
}

// Sub-linha (como na web): "Vídeo · 13.51 MB · 16 out 2026" (data da captura
// EXIF, senão do upload); pastas: "3 itens · 8.74 MB" ou o caminho no telemóvel.
internal fun metaFor(item: BrowseItem): String = when (item) {
    is BrowseItem.Folder -> {
        val count = item.itemCount?.let { if (it == 1) "1 item".tr() else "%d itens".tr().format(it) }
        listOfNotNull(item.devicePath, count, item.filesize?.takeIf { item.filesizeBytes > 0 || item.devicePath == null })
            .joinToString(" · ")
    }
    is BrowseItem.File -> {
        val date = (item.capturedAtIso ?: item.createdAtIso)?.let { co.golink.tester.ui.common.formatDay(it) }
            ?.takeIf { it.isNotEmpty() } ?: item.createdAt
        listOfNotNull(scanLabel(item), fileTypeLabel(item), item.filesize, date).joinToString(" · ")
    }
}

/** Antivírus: aviso na linha de meta (em análise / quarentena). */
internal fun scanLabel(item: BrowseItem.File): String? = when (item.scanStatus) {
    "pending" -> "⏳ " + "Em análise".tr()
    "infected" -> "⚠ " + "Quarentena".tr()
    else -> null
}

internal fun fileTypeLabel(item: BrowseItem.File): String = when (item.type) {
    "image" -> "Imagem".tr()
    "video" -> "Vídeo".tr()
    "audio" -> "Áudio".tr()
    else -> co.golink.tester.domain.files.extOf(item.name).takeIf { it.isNotEmpty() && it.length <= 5 }?.uppercase() ?: "Ficheiro".tr()
}

// Data da linha: no lixo = quando foi para o lixo; ficheiros = EXIF ("Gravado") → upload; pastas = última alteração.
private fun rowDateIso(item: BrowseItem): String? = item.deletedAtIso ?: when (item) {
    is BrowseItem.File -> item.capturedAtIso ?: item.createdAtIso ?: item.updatedAtIso
    is BrowseItem.Folder -> item.updatedAtIso ?: item.createdAtIso
}

// Linha da lista: "2 itens · Partilhada" nas pastas; nos ficheiros multimédia a
// extensão ("MP4") — nos outros a pílula já mostra a extensão.
private fun rowDetail(item: BrowseItem): String = when (item) {
    is BrowseItem.Folder -> listOfNotNull(
        item.devicePath ?: item.itemCount?.let { if (it == 1) "1 item".tr() else "%d itens".tr().format(it) },
        item.share?.let { (if (it.active) "Partilhada" else "Expirado").tr() },
    ).joinToString(" · ")
    is BrowseItem.File -> listOfNotNull(
        scanLabel(item),
        co.golink.tester.domain.files.extOf(item.name).takeIf { it.isNotEmpty() && it.length <= 5 && item.type in setOf("image", "video", "audio") }?.uppercase(),
    ).joinToString(" · ")
}

// Pílula do tipo (Pasta verde, Vídeo roxo, Imagem azul, Áudio laranja), igual à web.
@Composable
private fun TypePill(item: BrowseItem) {
    val dark = co.golink.tester.ui.theme.LocalDarkTheme.current
    val brand = MaterialTheme.colorScheme.primary
    val (label, bg, fg) = when {
        item is BrowseItem.Folder -> Triple("Pasta".tr(), brand.copy(alpha = if (dark) 0.18f else 0.12f), if (dark) Color(0xFF7FCCA8) else Color(0xFF0B6E4B))
        item is BrowseItem.File && item.type == "video" -> Triple("Vídeo".tr(), if (dark) Color(0x298B5CF6) else Color(0xFFF1EDFD), if (dark) Color(0xFFC4B5FD) else Color(0xFF6D4BD8))
        item is BrowseItem.File && item.type == "image" -> Triple("Imagem".tr(), if (dark) Color(0x2660A5FA) else Color(0xFFE8F1FD), if (dark) Color(0xFF93C5FD) else Color(0xFF2563EB))
        item is BrowseItem.File && item.type == "audio" -> Triple("Áudio".tr(), if (dark) Color(0x26FB923C) else Color(0xFFFDF0E6), if (dark) Color(0xFFFDBA74) else Color(0xFFC2580C))
        else -> Triple(fileTypeLabel(item as BrowseItem.File), if (dark) Color(0xFF2A2B2F) else Color(0xFFF3F4F6), if (dark) Color(0xFFD1D5DB) else Color(0xFF4B5563))
    }
    Text(
        label,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = fg,
        maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(bg).padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

// Tamanho do item (sem barra).
@Composable
private fun SizeBarLine(item: BrowseItem, maxBytes: Long) {
    val bytes = when (item) {
        is BrowseItem.Folder -> item.filesizeBytes
        is BrowseItem.File -> item.filesizeBytes
    }
    val size = when (item) {
        is BrowseItem.Folder -> item.filesize?.takeIf { bytes > 0 }
        is BrowseItem.File -> item.filesize
    } ?: return
    Text(
        size,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        modifier = Modifier.padding(top = 6.dp),
    )
}

// Pílula escura com o tamanho, no canto da miniatura (grelha, como na web).
@Composable
private fun SizeBadge(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        modifier = modifier
            .padding(6.dp)
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}
