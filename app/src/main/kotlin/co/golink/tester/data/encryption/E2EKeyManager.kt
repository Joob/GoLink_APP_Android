package co.golink.tester.data.encryption

import co.golink.tester.domain.encryption.StoreUserEncryptionBody
import co.golink.tester.domain.encryption.UpdateSecretBody
import co.golink.tester.network.UserEncryptionApi
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Gestão das chaves E2E no cliente Android (espelha o módulo Vuex `e2e`).
 * A chave privada vive APENAS em memória; ao logout limpa-se.
 *
 * Interopera com o servidor: as data keys são seladas à chave pública (o servidor
 * sela na migração; aqui abrimos com a privada) — nunca vê a privada em claro.
 */
@Singleton
class E2EKeyManager @Inject constructor(
    private val api: UserEncryptionApi,
    private val backendUrl: co.golink.tester.data.config.BackendUrlHolder,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) {
    /**
     * Chave PÚBLICA fixada no último desbloqueio. Não é segredo (só serve para
     * cifrar), por isso pode ficar em disco: permite ao backup automático cifrar
     * com a app trancada / processo morto. Antes de a usar sem a privada em
     * memória, [verifyPinnedKey] confirma que o servidor ainda anuncia a mesma
     * chave — se mudar (reset/troca), nada é enviado até novo desbloqueio.
     */
    private val pinPrefs = context.getSharedPreferences("e2e_public_pin", android.content.Context.MODE_PRIVATE)
    @Volatile private var pinnedPublicKeyB64: String? = pinPrefs.getString(PIN_KEY, null)
    @Volatile private var pinVerified = false

    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    // Tem E2E configurada no servidor. Serve para decidir se escondemos a
    // tabela e bloqueamos a navegação (só quando configurado E trancado).
    private val _configured = MutableStateFlow(false)
    val configured: StateFlow<Boolean> = _configured.asStateFlow()

    // O servidor disse que a conta NÃO tem chaves (E2E obrigatório): a listagem
    // esconde-se e o gate pede a configuração. false enquanto não se sabe.
    private val _setupRequired = MutableStateFlow(false)
    val setupRequired: StateFlow<Boolean> = _setupRequired.asStateFlow()

    /** 409 `e2e_setup_required` do servidor (ver E2ESetupInterceptor). */
    fun markSetupRequired() {
        if (isUnlocked) return
        _configured.value = false
        _setupRequired.value = true
    }

    /** A chave pública fixada no último desbloqueio (pode ainda não estar verificada). */
    fun pinnedPublicKeyOrNull(): String? = pinnedPublicKeyB64

    @Volatile private var publicKeyB64: String? = null
    @Volatile private var publicKey: ByteArray? = null
    @Volatile private var secretKey: ByteArray? = null

    val isUnlocked: Boolean get() = secretKey != null

    /** A própria chave pública (desbloqueada), em base64. */
    fun ownPublicKeyB64(): String? = publicKey?.let(Envelope::b64)
    /** Sempre cifrado: basta a chave estar desbloqueada. */
    val shouldEncrypt: Boolean get() = isUnlocked

    /** Chave pública usável para CIFRAR: a do desbloqueio, ou a fixada já verificada. */
    private val sealingPublicKey: ByteArray?
        get() = publicKey ?: pinnedPublicKeyB64?.takeIf { pinVerified }?.let { Envelope.unb64(it) }

    /**
     * Consegue cifrar uploads (ficheiro + nome) sem precisar da privada —
     * desbloqueado, ou trancado com a chave pública fixada e verificada.
     */
    val canEncrypt: Boolean get() = sealingPublicKey != null

    /** Há uma chave fixada neste dispositivo (ainda por verificar ou já verificada). */
    val hasPinnedKey: Boolean get() = pinnedPublicKeyB64 != null

    /**
     * Confirma que a chave fixada é a que o servidor anuncia. Devolve false se
     * não há pin, se o servidor não responde ou se a chave mudou (nesse caso o
     * backup tem de esperar por um novo desbloqueio).
     */
    suspend fun verifyPinnedKey(): Boolean {
        if (isUnlocked) return true
        val pinned = pinnedPublicKeyB64 ?: return false
        val serverKey = runCatching { api.get().body()?.public_key }.getOrNull() ?: return false
        pinVerified = serverKey == pinned
        if (pinVerified) _configured.value = true
        return pinVerified
    }
    val myPublicKeyB64: String? get() = publicKeyB64

    /**
     * A chave pública [b64] é a desta conta (a do desbloqueio ou a fixada verificada)?
     * O member-keys devolve sempre o dono, mesmo em pastas do espaço privado.
     */
    fun isOwnPublicKey(b64: String?): Boolean {
        if (b64.isNullOrBlank()) return false
        val mine = sealingPublicKey ?: return false
        return runCatching { Envelope.unb64(b64).contentEquals(mine) }.getOrDefault(false)
    }

    /**
     * Fingerprint curto e estável da chave pública (deteta key-substitution):
     * SHA-256(pubkey) → primeiros 8 bytes → hex em grupos de 4. Igual ao web
     * para a mesma chave, por isso pode ser comparado out-of-band.
     */
    fun fingerprint(): String? {
        val pub = publicKey ?: return null
        return fingerprintBytes(pub)
    }

    /** Fingerprint de uma chave pública arbitrária (ex.: destinatário de partilha). */
    fun fingerprintOf(publicKeyB64: String): String = fingerprintBytes(Envelope.unb64(publicKeyB64))

    private fun fingerprintBytes(pub: ByteArray): String {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(pub)
        // 128 bits (8 grupos de 4), igual ao e2e.fingerprint() da web: é o que se compara fora da app.
        return hash.take(16).joinToString("") { "%02X".format(it) }
            .chunked(4).joinToString(" ")
    }

    /** true se já existe configuração E2E no servidor (para decidir setup vs unlock). */
    suspend fun isConfigured(): Boolean = checkConfigured() ?: false

    /**
     * Como [isConfigured], mas null quando não se sabe (sem rede, HTTP de erro):
     * logo após ligar o telemóvel a rede ainda não existe e "sem resposta" era
     * lido como "por configurar" → o gate pedia para criar uma passphrase nova.
     */
    suspend fun checkConfigured(): Boolean? =
        runCatching { api.get() }.getOrNull()?.takeIf { it.isSuccessful }?.body()?.configured
            ?.also { _configured.value = it; _setupRequired.value = !it && !isUnlocked }

    /**
     * Como [configured], mas seguro em processos sem UI (ex.: backup automático):
     * o flag só é preenchido pelo gate, por isso num worker arrancado a frio vinha
     * `false` e um "não está configurado" falso deixava passar uploads em claro.
     * Confirma no servidor quando ainda não sabemos. Em erro de rede assume
     * configurado — falhar o upload é recuperável; enviar em claro não é.
     */
    suspend fun isConfiguredOrUnknown(): Boolean =
        if (_configured.value || isUnlocked) true
        else checkConfigured() ?: true

    /**
     * Setup 1x (devolve a recovery key formatada) ou unlock com o segredo
     * (password normal ou passphrase E2E). Devolve null no unlock.
     */
    suspend fun setupOrUnlock(secret: String): String? {
        // Distinguir falha de rede/sessão de passphrase errada: um 401/500 vinha
        // com body() a null e acabava a ser mostrado como "segredo errado".
        val resp = api.get()
        if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code()}")
        val body = resp.body() ?: throw java.io.IOException("resposta vazia do servidor")

        if (body.configured) {
            val salt = Envelope.unb64(body.pwd_salt!!)
            val wrapped = Envelope.unb64(body.wrapped_sk_password!!)
            val nonce = Envelope.unb64(body.wrapped_sk_password_nonce!!)
            val alg = body.kdf_alg ?: Envelope.KDF_ALG_ARGON2
            val key = Envelope.deriveKey(secret, salt, body.kdf_ops!!, body.kdf_mem!!, alg)
            val sk = runCatching { Envelope.unwrapSecretKey(wrapped, nonce, key) }.also { key.fill(0) }.getOrElse {
                // Antes de culpar a passphrase, confirmar que o secretbox funciona
                // de todo: se o R8 voltar a partir a ligação nativa ao libsodium,
                // nenhuma passphrase abriria e o erro seria enganador.
                if (!Envelope.selfTestSecretBox()) {
                    error("e2e_sodium_broken: secretbox não faz round-trip neste dispositivo")
                }
                android.util.Log.w(
                    "E2EUnlock",
                    "unwrap falhou: alg=$alg ops=${body.kdf_ops} mem=${body.kdf_mem} " +
                        "salt=${salt.size}B wrap=${wrapped.size}B nonce=${nonce.size}B",
                )
                throw it
            }
            setKeys(body.public_key!!, sk)
            return null
        }

        // Setup inicial.
        val kp = Envelope.generateKeypair()
        val salt = Envelope.generateSalt()
        val alg = Envelope.defaultKdfAlg()
        val ops = Envelope.defaultKdfOps()
        val mem = Envelope.defaultKdfMem()

        val pwKey = Envelope.deriveKey(secret, salt, ops, mem, alg)
        val wrappedPw = Envelope.wrapSecretKey(kp.secretKey, pwKey)

        val recovery = Envelope.generateRecoveryKey()
        val wrappedRec = Envelope.wrapSecretKey(kp.secretKey, recovery)

        // SELF-TEST antes de registar (igual à Web): simula o unlock completo com
        // os MESMOS parâmetros que vão ser gravados. Se algum passo falhar, o
        // setup aborta aqui — nunca se guarda no servidor uma chave que depois
        // não abre com a passphrase, que é irrecuperável sem a recovery key.
        val rederived = Envelope.deriveKey(secret, salt, ops, mem, alg)
        check(rederived.contentEquals(pwKey)) { "e2e_selftest: KDF não determinístico ($alg)" }
        val reopened = runCatching {
            Envelope.unwrapSecretKey(wrappedPw.ciphertext, wrappedPw.nonce, rederived)
        }.getOrNull()
        check(reopened != null && reopened.contentEquals(kp.secretKey)) {
            "e2e_selftest: o wrap por passphrase não reabre"
        }
        val reopenedRec = runCatching {
            Envelope.unwrapSecretKey(wrappedRec.ciphertext, wrappedRec.nonce, recovery)
        }.getOrNull()
        check(reopenedRec != null && reopenedRec.contentEquals(kp.secretKey)) {
            "e2e_selftest: o wrap por recovery não reabre"
        }
        check(Envelope.publicFromSecret(kp.secretKey).contentEquals(kp.publicKey)) {
            "e2e_selftest: par de chaves inconsistente"
        }

        val pubB64 = Envelope.b64(kp.publicKey)
        val setupResp = api.setup(
            StoreUserEncryptionBody(
                public_key = pubB64,
                wrapped_sk_password = Envelope.b64(wrappedPw.ciphertext),
                wrapped_sk_password_nonce = Envelope.b64(wrappedPw.nonce),
                pwd_salt = Envelope.b64(salt),
                wrapped_sk_recovery = Envelope.b64(wrappedRec.ciphertext),
                wrapped_sk_recovery_nonce = Envelope.b64(wrappedRec.nonce),
                kdf_ops = ops,
                kdf_mem = mem,
                kdf_alg = alg,
            )
        )
        // Chaves intermédias já não servem: zerar (a privada fica em memória via setKeys).
        pwKey.fill(0)
        rederived.fill(0)
        reopened.fill(0)
        reopenedRec.fill(0)
        if (!setupResp.isSuccessful) {
            recovery.fill(0)
            error("setup falhou: HTTP ${setupResp.code()}")
        }

        setKeys(pubB64, kp.secretKey)
        return Envelope.formatRecovery(recovery).also { recovery.fill(0) }
    }

    /** "Esqueci a password": desbloqueia com a recovery key. */
    suspend fun recoverWithKey(recoveryKey: String) {
        val resp = api.recovery()
        if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code()}")
        val body = resp.body() ?: throw java.io.IOException("resposta vazia do servidor")
        val recBytes = Envelope.parseRecovery(recoveryKey)
        // Chave colada a meio: dizer que está incompleta (e nunca passar < 32 bytes ao secretbox).
        require(recBytes.size == Envelope.KEY_BYTES) { "e2e_recovery_incomplete" }
        val sk = try {
            Envelope.unwrapSecretKey(
                Envelope.unb64(body.wrapped_sk_recovery),
                Envelope.unb64(body.wrapped_sk_recovery_nonce),
                recBytes,
            )
        } finally {
            recBytes.fill(0)
        }
        setKeys(body.public_key, sk)
    }

    /**
     * Confirma a passphrase ATUAL: tem de abrir a mesma privada que está em
     * memória. Só o cliente o pode verificar (o servidor nunca a conhece).
     */
    suspend fun verifyCurrentSecret(secret: String): Boolean {
        val sk = secretKey ?: return false
        val resp = api.get()
        if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code()}")
        val body = resp.body() ?: throw java.io.IOException("resposta vazia do servidor")
        // Argon2/PBKDF2 demoram centenas de ms: nunca no thread de UI (ANR).
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching {
            val key = Envelope.deriveKey(
                secret,
                Envelope.unb64(body.pwd_salt!!),
                body.kdf_ops!!,
                body.kdf_mem!!,
                body.kdf_alg ?: Envelope.KDF_ALG_ARGON2,
            )
            try {
                Envelope.unwrapSecretKey(Envelope.unb64(body.wrapped_sk_password!!), Envelope.unb64(body.wrapped_sk_password_nonce!!), key)
            } finally {
                key.fill(0)
            }
        }.getOrNull()?.let { opened -> opened.contentEquals(sk).also { opened.fill(0) } } == true }
    }

    /** Envia o código de confirmação para o email da conta. */
    suspend fun requestSecretCode(): co.golink.tester.domain.encryption.SecretCodeResponse {
        val resp = api.requestSecretCode()
        val body = resp.body()
        if (!resp.isSuccessful || body == null) {
            val err = errorJson(resp.errorBody()?.string())
            throw SecretCodeException(err.str("message"), err.str("resend_in")?.toIntOrNull())
        }
        return body
    }

    /** Valida o código e devolve o change_token de uso único. */
    suspend fun confirmSecretCode(code: String): String {
        val resp = api.confirmSecretCode(co.golink.tester.domain.encryption.SecretCodeConfirmBody(code))
        val body = resp.body()
        if (!resp.isSuccessful || body == null) {
            val err = errorJson(resp.errorBody()?.string())
            throw SecretCodeException(err.str("message"), null)
        }
        return body.change_token
    }

    private fun errorJson(raw: String?): kotlinx.serialization.json.JsonObject? = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(raw ?: "") as kotlinx.serialization.json.JsonObject
    }.getOrNull()

    private fun kotlinx.serialization.json.JsonObject?.str(key: String): String? =
        (this?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.content

    /** Rotação: re-embrulha a privada (em memória) com um novo segredo. */
    suspend fun rotateSecret(secret: String, changeToken: String?) {
        val sk = secretKey ?: error("e2e locked")
        val salt = Envelope.generateSalt()
        val alg = Envelope.defaultKdfAlg()
        val ops = Envelope.defaultKdfOps()
        val mem = Envelope.defaultKdfMem()
        // As duas derivações (wrap + self-test) fora do thread de UI.
        val (wrapped, reopened) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val key = Envelope.deriveKey(secret, salt, ops, mem, alg)
            val w = Envelope.wrapSecretKey(sk, key)
            // Self-test: o novo wrap tem de reabrir antes de o gravar. Se falhasse,
            // a passphrase antiga deixava de servir e a nova nunca abriria.
            w to runCatching {
                Envelope.unwrapSecretKey(w.ciphertext, w.nonce, Envelope.deriveKey(secret, salt, ops, mem, alg))
            }.getOrNull()
        }
        check(reopened != null && reopened.contentEquals(sk)) {
            "e2e_selftest: o novo wrap não reabre — rotação abortada"
        }
        val resp = api.updateSecret(
            UpdateSecretBody(
                wrapped_sk_password = Envelope.b64(wrapped.ciphertext),
                wrapped_sk_password_nonce = Envelope.b64(wrapped.nonce),
                pwd_salt = Envelope.b64(salt),
                kdf_ops = ops,
                kdf_mem = mem,
                kdf_alg = alg,
                change_token = changeToken,
            )
        )
        if (resp.code() == 422 && resp.errorBody()?.string()?.contains("change_token_required") == true) {
            throw ChangeTokenExpiredException()
        }
        // Sem isto, um 4xx/5xx passava despercebido e o utilizador ficava
        // convencido de que a passphrase tinha mudado.
        check(resp.isSuccessful) { "rotação falhou: HTTP ${resp.code()}" }
    }

    /** Abre a data key selada de um ficheiro (para decifrar). */
    fun openFileDataKey(wrappedDataKeyB64: String): ByteArray {
        val pk = publicKey ?: error("e2e locked")
        val sk = secretKey ?: error("e2e locked")
        return Envelope.openDataKey(Envelope.unb64(wrappedDataKeyB64), pk, sk)
    }

    // ---- chave própria inválida (re-selagem) ----
    private val badKeyScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val badKeyReported = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Como [openFileDataKey], mas se a linha de [fileId] não abrir com a privada
     * desta conta (selada a uma chave antiga, ou corrompida) pede ao servidor que
     * a apague — o heal das equipas só sela a quem NÃO tem linha, por isso ficava
     * "sem acesso" para sempre. Só com o par local comprovado (senão o problema é
     * deste aparelho); o servidor só apaga em ficheiros de equipa e se outra
     * pessoa tiver a chave. Uma vez por ficheiro. A exceção original segue.
     */
    fun openFileDataKey(wrappedDataKeyB64: String, fileId: String): ByteArray = try {
        openFileDataKey(wrappedDataKeyB64)
    } catch (e: Exception) {
        reportBadFileKey(fileId)
        throw e
    }

    private fun reportBadFileKey(fileId: String) {
        val pk = publicKey ?: return
        val sk = secretKey ?: return
        if (!runCatching { Envelope.publicFromSecret(sk).contentEquals(pk) }.getOrDefault(false)) return
        if (!badKeyReported.add(fileId)) return
        badKeyScope.launch { runCatching { api.deleteFileKey(fileId) } }
    }

    /** Sela uma data key à própria chave pública (para upload). */
    fun sealForSelf(dataKey: ByteArray): String {
        val pk = sealingPublicKey ?: error("e2e locked")
        return Envelope.b64(Envelope.sealDataKey(dataKey, pk))
    }

    /** Sela uma data key a uma chave pública arbitrária (dono/membro de team folder). */
    fun sealForPublicKey(dataKey: ByteArray, publicKeyB64: String): String =
        Envelope.b64(Envelope.sealDataKey(dataKey, Envelope.unb64(publicKeyB64)))

    // ---- nomes cifrados (Fase 2) ----
    /** Capaz de cifrar nomes: unlocked (par de chaves em memória). */
    val canSealNames: Boolean get() = publicKey != null && secretKey != null

    /** Pode cifrar o nome de um upload (só precisa da pública). */
    val canSealUploadNames: Boolean get() = sealingPublicKey != null

    /** Sela um nome à própria chave pública. Devolve base64 ou null se trancado. */
    fun sealName(name: String): String? {
        val pub = sealingPublicKey ?: return null
        return Envelope.b64(Envelope.sealName(name, pub))
    }

    /** Abre um nome cifrado (base64) com o próprio par. Null se ausente/falhar. */
    fun openNameOrNull(nameEncryptedB64: String?): String? {
        if (nameEncryptedB64.isNullOrEmpty()) return null
        val pub = publicKey ?: return null
        val sec = secretKey ?: return null
        return runCatching { Envelope.openName(Envelope.unb64(nameEncryptedB64), pub, sec) }.getOrNull()
    }

    /**
     * E2E Fase 2 — migração de nomes: re-cifra em background os nomes ainda em
     * claro (itens do próprio utilizador). Corre por lotes até não sobrar nada.
     * Silencioso — qualquer erro (rede/endpoint) apenas termina; tenta no próximo
     * unlock. Chamar de um coroutine scope (ex.: viewModelScope, Dispatchers.IO).
     */
    suspend fun migrateNames() {
        if (!canSealNames) return
        // Não cruzar com a migração dos FICHEIROS (bucket antigo → E2E): os nomes
        // só começam depois dessa passagem terminar. Espera em fundo até acabar.
        var waits = 0
        while (true) {
            val status = runCatching { api.migrationStatus().body() }.getOrNull()
                ?: return // sem estado fiável → tenta no próximo unlock
            if (!status.in_progress) break
            if (++waits >= 240) return
            kotlinx.coroutines.delay(15_000)
            if (!canSealNames) return
        }
        repeat(2000) {
            val resp = runCatching { api.plainNames() }.getOrNull() ?: return
            if (!resp.isSuccessful) return
            val body = resp.body() ?: return
            if (body.files.isEmpty() && body.folders.isEmpty()) return

            val outFiles = body.files.mapNotNull { f ->
                sealName(f.name)?.let { co.golink.tester.domain.encryption.EncryptedNameItem(f.id, it) }
            }
            val outFolders = body.folders.mapNotNull { f ->
                sealName(f.name)?.let { co.golink.tester.domain.encryption.EncryptedNameItem(f.id, it) }
            }
            if (outFiles.isEmpty() && outFolders.isEmpty()) return

            val post = runCatching {
                api.encryptNames(co.golink.tester.domain.encryption.EncryptNamesBody(outFiles, outFolders))
            }.getOrNull() ?: return
            if (!post.isSuccessful) return
            // Lote incompleto = já não há mais (lotes de 500 → menos idas ao servidor).
            if (body.files.size + body.folders.size < 500) return
        }
    }

    // Callbacks de limpeza no lock (ex.: caches de nomes decifrados noutros
    // singletons). Registados uma vez; corridos em todos os locks.
    private val onLockCallbacks = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun addOnLock(callback: () -> Unit) {
        onLockCallbacks.add(callback)
    }

    // ---- Manter desbloqueado neste dispositivo (como na web) -----------------
    //
    // A privada fica cifrada (AES-GCM) com uma chave do Android Keystore que
    // nunca sai do hardware; dura 24 h, como na web (depois volta a pedir a passphrase, para não ser esquecida) e é apagada no lock/logout. Ao abrir
    // a app, [restoreFromDevice] repõe-na sem pedir a passphrase.

    private val devicePrefs = context.getSharedPreferences("e2e_device_key", android.content.Context.MODE_PRIVATE)

    val hasDeviceKey: Boolean
        get() {
            val expires = devicePrefs.getLong(DEVICE_EXPIRES, 0L)
            val now = System.currentTimeMillis()
            // expires - now > TTL ⇒ o relógio andou para trás desde que se guardou: não prolongar.
            return expires > now && expires - now <= DEVICE_TTL_MS && devicePrefs.contains(DEVICE_CIPHER)
        }

    /** Guarda a privada atual cifrada no dispositivo (24 h). */
    fun rememberOnDevice() {
        val sk = secretKey ?: return
        val pub = publicKeyB64 ?: return
        runCatching {
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, deviceAesKey())
            val sealed = cipher.doFinal(sk)
            devicePrefs.edit()
                .putString(DEVICE_CIPHER, Envelope.b64(sealed))
                .putString(DEVICE_IV, Envelope.b64(cipher.iv))
                .putString(DEVICE_PUB, pub)
                .putString(DEVICE_BACKEND, backendUrl.current)
                .putLong(DEVICE_EXPIRES, System.currentTimeMillis() + DEVICE_TTL_MS)
                .apply()
        }.onFailure { forgetDevice() }
    }

    /**
     * Repõe a privada guardada. Só aceita se não expirou, se é do mesmo servidor
     * e se o servidor ainda anuncia a mesma chave pública (senão esquece-a).
     */
    suspend fun restoreFromDevice(): Boolean {
        if (isUnlocked) return true
        if (!hasDeviceKey || devicePrefs.getString(DEVICE_BACKEND, null) != backendUrl.current) {
            forgetDevice()
            return false
        }
        val pub = devicePrefs.getString(DEVICE_PUB, null) ?: return false
        val serverPub = runCatching { api.get().body()?.public_key }.getOrNull()
        if (serverPub == null) return false // sem rede: tenta outra vez mais tarde
        if (serverPub != pub) {
            forgetDevice()
            return false
        }
        return runCatching {
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                javax.crypto.Cipher.DECRYPT_MODE,
                deviceAesKey(),
                javax.crypto.spec.GCMParameterSpec(128, Envelope.unb64(devicePrefs.getString(DEVICE_IV, "")!!)),
            )
            val sk = cipher.doFinal(Envelope.unb64(devicePrefs.getString(DEVICE_CIPHER, "")!!))
            setKeys(pub, sk)
            true
        }.getOrElse {
            forgetDevice()
            false
        }
    }

    fun forgetDevice() {
        devicePrefs.edit().clear().apply()
        runCatching {
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(DEVICE_ALIAS)
        }
    }

    private fun generateDeviceAesKey(strongBox: Boolean): javax.crypto.SecretKey {
        val gen = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                DEVICE_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .apply {
                    // StrongBox quando o aparelho o tem (chave num elemento seguro dedicado).
                    if (strongBox && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) setIsStrongBoxBacked(true)
                }
                .build(),
        )
        return gen.generateKey()
    }

    private fun deviceAesKey(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(DEVICE_ALIAS, null) as? java.security.KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val hasStrongBox = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        if (hasStrongBox) runCatching { return generateDeviceAesKey(strongBox = true) }
        return generateDeviceAesKey(strongBox = false)
    }

    fun lock() {
        // "Manter desbloqueado" acaba no lock/logout.
        forgetDevice()
        // Zera os bytes da privada antes de largar a referência (defesa contra
        // memory-scraping) — em vez de esperar pelo GC.
        secretKey?.fill(0)
        secretKey = null
        publicKey = null
        publicKeyB64 = null
        // lock() só é chamado no logout: o pin pertence à conta que saiu.
        pinnedPublicKeyB64 = null
        pinVerified = false
        pinPrefs.edit().remove(PIN_KEY).apply()
        // Chaves #k= das partilhas (cache; a canónica está no cofre do servidor): não ficam no aparelho.
        context.getSharedPreferences(E2EShareService.SHARE_KEYS_PREFS_LEGACY, android.content.Context.MODE_PRIVATE).edit().clear().apply()
        runCatching { co.golink.tester.data.settings.EncryptedPrefs.create(context, E2EShareService.SHARE_KEYS_PREFS).edit().clear().apply() }
        _unlocked.value = false
        _configured.value = false
        _setupRequired.value = false
        badKeyReported.clear()
        onLockCallbacks.forEach { runCatching { it() } }
    }

    private fun setKeys(pubB64: String, sk: ByteArray) {
        val pub = Envelope.unb64(pubB64)
        // Verifier: a privada aberta tem de corresponder à pública guardada —
        // deteta wraps inválidos/corrompidos/trocados.
        require(Envelope.publicFromSecret(sk).contentEquals(pub)) { "e2e_key_mismatch" }
        publicKeyB64 = pubB64
        publicKey = pub
        secretKey = sk
        // Fixa a pública (verificada contra a privada acima) para o backup trancado.
        pinnedPublicKeyB64 = pubB64
        pinVerified = true
        pinPrefs.edit().putString(PIN_KEY, pubB64).apply()
        _unlocked.value = true
        _configured.value = true
        _setupRequired.value = false
    }

    private companion object {
        const val PIN_KEY = "public_key"
        const val DEVICE_ALIAS = "golink_e2e_device_key"
        const val DEVICE_CIPHER = "sk_cipher"
        const val DEVICE_IV = "sk_iv"
        const val DEVICE_PUB = "public_key"
        const val DEVICE_BACKEND = "backend"
        const val DEVICE_EXPIRES = "expires_at"
        const val DEVICE_TTL_MS = 24L * 60 * 60 * 1000
    }
}

/** Erro do passo do código (mensagem do servidor; resendIn em 429). */
class SecretCodeException(message: String?, val resendIn: Int?) : Exception(message)

/** O change_token expirou ou já foi usado: é preciso um código novo. */
class ChangeTokenExpiredException : Exception("change_token_required")
