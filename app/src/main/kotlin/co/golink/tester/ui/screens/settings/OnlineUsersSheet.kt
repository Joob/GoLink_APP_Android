package co.golink.tester.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import co.golink.tester.domain.admin.OnlineUser
import co.golink.tester.ui.common.relativeAgo
import co.golink.tester.ui.i18n.I18n
import co.golink.tester.ui.i18n.tr
import co.golink.tester.ui.screens.admin.AdminAvatar
import co.golink.tester.ui.screens.admin.AdminListItem
import kotlinx.coroutines.delay

private const val ONLINE_POLL_MS = 30_000L

/**
 * Admin › Dashboard: quem está online (o mesmo que o popup da web). Recarrega
 * de 30 em 30 s enquanto aberta; tocar num user abre a ficha dele.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OnlineUsersSheet(
    state: DashboardViewModel.UiState,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onOpenUser: (String) -> Unit,
    onOpenRealtime: () -> Unit,
    dotColor: Color,
) {
    LaunchedEffect(Unit) {
        while (true) {
            onRefresh()
            delay(ONLINE_POLL_MS)
        }
    }
    val online = state.online
    val users = online?.data.orEmpty()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text("Utilizadores online".tr(), style = MaterialTheme.typography.titleMedium)
                Text(
                    "Atividade nos últimos %d minutos".tr().format(online?.freshnessMinutes ?: 15),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.size(8.dp))

            when {
                online == null && state.onlineError -> Message("Não foi possível carregar a lista.".tr()) {
                    TextButton(onClick = onRefresh) { Text("Tentar de novo".tr()) }
                }
                online == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                }
                users.isEmpty() -> Message("Nenhum utilizador autenticado neste momento.".tr())
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                    items(users, key = { it.id }) { u ->
                        AdminListItem(
                            title = u.name?.takeIf { it.isNotBlank() } ?: u.email ?: "—",
                            subtitle = u.email,
                            leading = { AdminAvatar(u.avatar, size = 36, name = u.name ?: u.email) },
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(6.dp).background(dotColor, CircleShape))
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        relativeAgo(u.lastActivityAt),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            footer = {
                                deviceLine(u).takeIf { it.isNotEmpty() }?.let {
                                    Text(
                                        it,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                            onClick = { onDismiss(); onOpenUser(u.id) },
                        )
                        SettingsRowDivider()
                    }
                    val hidden = online.total - users.size
                    if (hidden > 0) item {
                        Text(
                            "+%d outros".tr().format(hidden),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        )
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "%d não autenticados".tr().format(online?.guests ?: 0),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { onDismiss(); onOpenRealtime() }) { Text("Tempo real".tr() + " →") }
            }
        }
    }
}

@Composable
private fun Message(text: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        action?.invoke()
    }
}

/** "Pixel 8 · Chrome · Portugal · 2 sessões" */
private fun deviceLine(u: OnlineUser): String {
    val device = u.device?.takeIf { it.isNotBlank() } ?: u.platform
    val country = u.countryCode?.takeIf { it.isNotBlank() }?.let {
        java.util.Locale("", it.uppercase()).getDisplayCountry(java.util.Locale(I18n.lang)).ifBlank { it }
    }
    val parts = listOfNotNull(
        device,
        u.browser?.takeIf { it.isNotBlank() && it != device },
        country,
        if (u.sessions > 1) "%d sessões".tr().format(u.sessions) else null,
    )
    return parts.joinToString(" · ")
}
