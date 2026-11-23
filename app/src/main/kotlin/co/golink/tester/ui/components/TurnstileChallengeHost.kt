package co.golink.tester.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.WebViewCompat
import co.golink.tester.data.auth.TurnstileChallenge
import co.golink.tester.data.config.BackendUrlHolder
import co.golink.tester.ui.common.WindowShield
import co.golink.tester.ui.i18n.I18n
import co.golink.tester.ui.i18n.tr
import co.golink.tester.ui.screens.editor.WEBVIEW_UPDATE_MSG
import co.golink.tester.ui.screens.editor.pageBridgeSupported
import co.golink.tester.ui.screens.editor.siteOrigins
import co.golink.tester.ui.screens.notes.sameSite
import co.golink.tester.ui.theme.AppThemeMode
import org.json.JSONObject

/** Nome do objeto JS que a página /turnstile-embed usa: window.golinkTurnstile.postMessage(json). */
private const val BRIDGE_NAME = "golinkTurnstile"

/**
 * Janela da verificação Turnstile, mostrada enquanto houver um pedido em [TurnstileChallenge]
 * (o servidor respondeu "captcha necessário" a entrar, registo ou recuperar password).
 * A página /turnstile-embed do servidor corre numa WebView e entrega o token por mensagens,
 * como o editor e as Notes (ver PageBridge): o objeto só existe na origem do servidor e só o
 * frame principal é ouvido. Cancelar devolve null a quem pediu.
 */
@Composable
fun TurnstileChallengeHost(challenge: TurnstileChallenge, backendUrl: BackendUrlHolder) {
    val pending by challenge.pending.collectAsState()
    val request = pending ?: return
    val dark = AppThemeMode.isDark()
    val page = remember(request, dark) {
        Uri.parse(backendUrl.current.trimEnd('/') + "/turnstile-embed").buildUpon()
            .appendQueryParameter("theme", if (dark) "dark" else "light")
            .appendQueryParameter("lang", I18n.lang)
            .build()
    }
    val supported = remember { pageBridgeSupported() }
    var loading by remember(request) { mutableStateOf(true) }
    var error by remember(request) { mutableStateOf<String?>(null) }
    // Cada tentativa é uma WebView nova (tentar de novo, widget expirado).
    var attempt by remember(request) { mutableIntStateOf(0) }

    Dialog(
        onDismissRequest = challenge::cancel,
        // Tocar fora não fecha: perdia-se o pedido (login/registo) por um toque ao lado do widget.
        properties = DialogProperties(dismissOnClickOutside = false),
    ) {
        WindowShield()
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp)) {
                Text("Verificação de segurança".tr(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Confirma que és uma pessoa para continuar.".tr(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Box(Modifier.fillMaxWidth().height(170.dp), contentAlignment = Alignment.Center) {
                    val message = if (supported) error else WEBVIEW_UPDATE_MSG.tr()
                    if (message != null) {
                        Text(
                            message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        key(attempt, page) {
                            TurnstileWebView(
                                page = page,
                                onLoaded = { loading = false },
                                onToken = challenge::deliver,
                                onExpired = { loading = true; attempt++ },
                                onError = { error = it; loading = false },
                            )
                        }
                        if (loading) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = challenge::cancel) { Text("Cancelar".tr()) }
                    if (supported && error != null) {
                        TextButton(onClick = { error = null; loading = true; attempt++ }) { Text("Tentar de novo".tr()) }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun TurnstileWebView(
    page: Uri,
    onLoaded: () -> Unit,
    onToken: (String) -> Unit,
    onExpired: () -> Unit,
    onError: (String) -> Unit,
) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                )
                settings.javaScriptEnabled = true
                // O Turnstile precisa do DOM storage.
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.setSupportZoom(false)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)

                // Ponte só para a origem do servidor e só para o frame principal: o iframe do
                // widget (challenges.cloudflare.com) não vê o objeto nem consegue entregar tokens.
                val bridged = runCatching {
                    WebViewCompat.addWebMessageListener(this, BRIDGE_NAME, siteOrigins(page)) { _, message, sourceOrigin, isMainFrame, _ ->
                        if (!isMainFrame || !sameSite(sourceOrigin, page)) return@addWebMessageListener
                        val msg = message.data?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@addWebMessageListener
                        when (msg.optString("type")) {
                            "token" -> msg.optString("token").takeIf { it.isNotBlank() }?.let(onToken)
                            // O token caducou antes de ser usado: widget novo.
                            "expired" -> onExpired()
                            "error" -> onError("Não foi possível concluir a verificação.".tr())
                        }
                    }
                }.isSuccess

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        // O iframe do widget navega dentro da Cloudflare: não é connosco (não tem a ponte).
                        if (!request.isForMainFrame) return false
                        val url = request.url
                        // Só a página da verificação carrega aqui (também depois de redirecionada www/apex).
                        if (url.path?.trimEnd('/') == page.path?.trimEnd('/') && sameSite(url, page)) return false
                        // Ligações do widget (privacidade, termos): fora da app; só web.
                        if (url.scheme?.lowercase() in setOf("http", "https")) {
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }
                        return true
                    }

                    override fun onPageFinished(view: WebView, url: String) = onLoaded()

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) onError("Sem ligação ao servidor. Tenta novamente.".tr())
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                        if (request.isForMainFrame) onError("Não foi possível carregar a verificação.".tr())
                    }
                }

                if (bridged) loadUrl(page.toString()) else post { onError("Não foi possível carregar a verificação.".tr()) }
            }
        },
        onRelease = { view ->
            view.stopLoading()
            view.destroy()
        },
    )
}
