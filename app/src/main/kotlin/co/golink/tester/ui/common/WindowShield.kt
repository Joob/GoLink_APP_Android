package co.golink.tester.ui.common

import android.os.Build
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import co.golink.tester.data.settings.AppSecurityPreferences
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.launch

/**
 * Proteção de uma janela contra quem lê ou conduz o ecrã (assistentes, agentes, sobreposições),
 * aplicada na raiz da janela e herdada pelos descendentes:
 *  - Android 14+: o conteúdo só chega a serviços declarados como ferramenta de acessibilidade
 *    (o TalkBack continua a funcionar; os outros serviços deixam de ver e de tocar);
 *  - Android 10+: fora da captura de conteúdo do sistema;
 *  - toques ignorados enquanto outra app tapa a janela (tapjacking).
 * Com [on] a falso volta ao comportamento por defeito. O FLAG_SECURE é tratado à parte
 * (MainActivity.applyPrivacyMode; os diálogos herdam-no da atividade).
 */
fun applyWindowShield(root: View, on: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        root.setAccessibilityDataSensitive(
            if (on) View.ACCESSIBILITY_DATA_SENSITIVE_YES else View.ACCESSIBILITY_DATA_SENSITIVE_AUTO,
        )
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        root.importantForContentCapture =
            if (on) View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS else View.IMPORTANT_FOR_CONTENT_CAPTURE_AUTO
    }
    root.filterTouchesWhenObscured = on
}

/**
 * Para pôr dentro de um Dialog/ModalBottomSheet: são janelas próprias e não herdam o que a
 * MainActivity aplica à dela. Segue «Bloquear capturas de ecrã»; com [always] fica sempre
 * ligado (bloqueio da app, passphrase). Desde o [WindowShields] só é preciso para o [always]
 * e para fechar o intervalo até a janela nova ser vista (e no Android 9 e anteriores).
 */
@Composable
fun WindowShield(always: Boolean = false) {
    val view = LocalView.current
    val prefs = remember(view) {
        EntryPointAccessors.fromApplication(view.context.applicationContext, WindowShieldAccessor::class.java).securityPreferences()
    }
    // Lido para recompor quando a definição muda.
    val block by prefs.blockCapturesFlow.collectAsState()
    SideEffect {
        @Suppress("UNUSED_EXPRESSION") block
        WindowShields.shield(view.rootView, always)
    }
}

/**
 * Proteção de todas as janelas do processo (atividades, diálogos, folhas, menus e outros popups),
 * sem tocar em cada sítio que abre uma: no Android 10+ o WindowInspector dá as raízes de todas as
 * janelas, e cada raiz conhecida avisa quando muda o foco de janela (abrir um diálogo ou um menu
 * tira o foco à de baixo) ou quando desenha — a seguir volta-se a ver a lista e protege-se o que
 * for novo. Mudar «Bloquear capturas de ecrã» reaplica (ou reverte) em todas.
 *
 * Limites: uma janela nova fica por proteger até ao primeiro destes avisos (uns frames; um popup
 * sem foco só no desenho seguinte de outra janela). No Android 9 e anteriores não há lista de
 * janelas: ficam só as registadas à mão ([WindowShield], atividades) — e aí a proteção resume-se
 * ao filtro de toques. Só na thread principal.
 */
object WindowShields {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Estado aplicado a cada raiz (para não repetir e para reverter). */
    private val applied = java.util.WeakHashMap<View, Boolean>()

    /** Raízes sempre protegidas, seja qual for a definição (bloqueio da app, passphrase). */
    private val pinned = java.util.WeakHashMap<View, Unit>()

    /** Raízes com os avisos postos, e em que ViewTreeObserver (muda se a janela for recriada). */
    private val hooked = java.util.WeakHashMap<View, java.lang.ref.WeakReference<android.view.ViewTreeObserver>>()

    private var prefs: AppSecurityPreferences? = null
    private var queued = false
    private val queuedScan = Runnable {
        queued = false
        scan()
    }

    /** Uma vez, no arranque da app (App.onCreate). */
    fun install(app: android.app.Application) {
        if (prefs != null) return
        val p = EntryPointAccessors.fromApplication(app, WindowShieldAccessor::class.java).securityPreferences()
        prefs = p
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            // A janela da atividade só entra na lista depois do onResume: ver a seguir.
            override fun onActivityResumed(activity: android.app.Activity) {
                shield(activity.window.decorView)
                request()
            }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) {}
            override fun onActivityStarted(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivityStopped(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
        kotlinx.coroutines.MainScope().launch { p.blockCapturesFlow.collect { scan() } }
    }

    /** Protege (ou reverte) esta raiz já; com [always] fica sempre protegida. */
    fun shield(root: View, always: Boolean = false) {
        if (always) pinned[root] = Unit
        val want = root in pinned || prefs?.blockCaptures != false
        if (applied[root] != want) {
            applyWindowShield(root, want)
            applied[root] = want
        }
    }

    /** Pede uma passagem pelas janelas (junta os pedidos do mesmo ciclo). */
    fun request() {
        if (queued) return
        queued = true
        main.post(queuedScan)
    }

    private fun scan() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            applied.keys.toList().forEach { shield(it) }
            return
        }
        val roots = runCatching { android.view.inspector.WindowInspector.getGlobalWindowViews() }.getOrNull() ?: return
        roots.forEach { root ->
            shield(root)
            hook(root)
        }
    }

    private fun hook(root: View) {
        // Antes de ligada à janela o observador é provisório: fica para a passagem seguinte.
        if (!root.isAttachedToWindow) return
        val observer = root.viewTreeObserver
        if (!observer.isAlive || hooked[root]?.get() === observer) return
        runCatching {
            observer.addOnWindowFocusChangeListener { scan() }
            // Dentro do desenho não se pode mexer nos observadores: a passagem vai para a fila.
            observer.addOnDrawListener { request() }
            hooked[root] = java.lang.ref.WeakReference(observer)
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface WindowShieldAccessor {
    fun securityPreferences(): AppSecurityPreferences
}
