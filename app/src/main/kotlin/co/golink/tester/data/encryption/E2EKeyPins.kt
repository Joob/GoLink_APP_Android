package co.golink.tester.data.encryption

import android.content.Context
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import co.golink.tester.ui.i18n.tr
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Fixação de chaves públicas (TOFU — trust on first use), como na web
 * (e2eKeyPins.js).
 *
 * As chaves públicas dos outros utilizadores vêm do servidor. Sem mais nada, um
 * servidor comprometido trocava a chave de um membro pela sua e a app selava-lhe
 * as data keys dos ficheiros. Aqui o aparelho guarda a primeira chave que viu de
 * cada utilizador e recusa selar a uma chave DIFERENTE até o utilizador a
 * confirmar, com a impressão digital à vista ([changed] → diálogo).
 *
 * Uma chave só muda legitimamente quando a conta é reposta ou recriada. A
 * fixação é por aparelho e por conta (o espaço de nomes é a própria chave
 * pública: outra conta, ou a mesma depois de reposta, começa de novo).
 */
@Singleton
class E2EKeyPins @Inject constructor(
    @ApplicationContext context: Context,
    private val keys: E2EKeyManager,
) {
    data class ChangedKey(val userId: String, val publicKey: String, val fingerprint: String, val label: String?)

    private val prefs = context.getSharedPreferences("e2e_key_pins", Context.MODE_PRIVATE)

    private val _changed = MutableStateFlow<List<ChangedKey>>(emptyList())
    /** Chaves mudadas à espera de confirmação (o diálogo mostra a primeira). */
    val changed: StateFlow<List<ChangedKey>> = _changed.asStateFlow()

    // Um aviso por (utilizador, chave) e por sessão: uploads em lote e o heal passam aqui muitas vezes.
    private val warned = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private fun slot(userId: String): String? {
        val own = keys.myPublicKeyB64 ?: keys.pinnedPublicKeyOrNull() ?: return null
        return keys.fingerprintOf(own).replace(" ", "") + ":" + userId
    }

    /**
     * Pode selar-se à chave [publicKey] do utilizador [userId]? false = mudou e
     * ainda não foi confirmada (fica em [changed]). A primeira chave vista é aceite.
     */
    fun vet(userId: String?, publicKey: String?, label: String? = null): Boolean {
        if (userId.isNullOrBlank() || publicKey.isNullOrBlank()) return true
        if (keys.isOwnPublicKey(publicKey)) return true
        val slot = slot(userId) ?: return true
        val pinned = prefs.getString(slot, null)
        if (pinned == null) {
            prefs.edit().putString(slot, publicKey).apply()
            return true
        }
        if (pinned == publicKey) return true
        if (warned.add("$userId:$publicKey")) {
            val fp = runCatching { keys.fingerprintOf(publicKey) }.getOrDefault("")
            _changed.update { it + ChangedKey(userId, publicKey, fp, label) }
        }
        return false
    }

    /** O utilizador confirmou a chave nova: passa a ser a fixada. */
    fun trust(userId: String, publicKey: String) {
        slot(userId)?.let { prefs.edit().putString(it, publicKey).apply() }
        _changed.update { list -> list.filterNot { it.userId == userId && it.publicKey == publicKey } }
    }

    /** "Agora não": o aviso sai, a chave continua recusada. */
    fun dismiss(entry: ChangedKey) {
        _changed.update { list -> list.filterNot { it === entry || (it.userId == entry.userId && it.publicKey == entry.publicKey) } }
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Accessor {
        fun e2eKeyPins(): E2EKeyPins
    }

    companion object {
        fun get(context: Context): E2EKeyPins =
            EntryPointAccessors.fromApplication(context.applicationContext, Accessor::class.java).e2eKeyPins()
    }
}

/**
 * A chave pública de um destinatário mudou e ainda não foi confirmada. Não é
 * IOException de propósito: nos envios isso seria lido como "sem rede" e repetido.
 */
class KeyChangedException : IllegalStateException(
    "A chave de encriptação desta pessoa mudou. Confirma a chave nova antes de continuar.".tr(),
)
