package co.golink.tester.ui.screens.encryption

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import co.golink.tester.data.encryption.E2EKeyPins
import co.golink.tester.ui.i18n.tr

/**
 * A chave de encriptação de outra pessoa mudou (ver [E2EKeyPins]): nada lhe é
 * cifrado até o utilizador confirmar a chave nova, com a impressão digital à
 * vista para comparar por outro meio.
 */
@Composable
fun KeyChangedPrompt() {
    val context = LocalContext.current
    val pins = remember { E2EKeyPins.get(context) }
    val pending by pins.changed.collectAsState()
    val entry = pending.firstOrNull() ?: return

    AlertDialog(
        onDismissRequest = { pins.dismiss(entry) },
        title = { Text("A chave de encriptação mudou".tr()) },
        text = {
            Text(
                "A chave de encriptação de %s já não é a que este aparelho conhecia. Isto só é normal se a conta dessa pessoa foi reposta. Até confirmares, nada é cifrado para essa pessoa.\n\nImpressão digital da chave nova:\n%s\n\nConfirma-a com a pessoa por outro meio antes de confiar."
                    .tr().format(entry.label ?: "um membro".tr(), entry.fingerprint),
            )
        },
        confirmButton = {
            TextButton(onClick = { pins.trust(entry.userId, entry.publicKey) }) {
                Text("Confiar na chave nova".tr(), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { pins.dismiss(entry) }) { Text("Agora não".tr()) } },
    )
}
