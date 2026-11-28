package dev.bullskanr.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.bullskanr.ml.engine.EncryptedSlotStore
import dev.bullskanr.ml.engine.SecretVaultLogic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores secrets (hosted-model API keys and optional news API keys) encrypted with an AES key that lives in
 * the Android Keystore and never leaves secure hardware. Values are never logged or backed up.
 */
class SecretStore(
    context: Context,
) {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val alias = "bullskanr-secrets"

    private val _version = MutableStateFlow(0)

    /** Bumps whenever stored secrets change or a lost-key notice is cleared. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private val cachedKey: SecretKey by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return@lazy it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec
                .Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        gen.generateKey()
    }

    private val vault =
        SecretVaultLogic(
            object : EncryptedSlotStore {
                override fun readCiphertext(name: String): String? = prefs.getString(name, null)

                override fun writeCiphertext(
                    name: String,
                    ciphertext: String,
                ) {
                    prefs.edit().putString(name, ciphertext).apply()
                }

                override fun remove(name: String) {
                    prefs.edit().remove(name).apply()
                }

                override fun encrypt(plaintext: String): String {
                    val c = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, cachedKey) }
                    val enc = c.doFinal(plaintext.toByteArray(Charsets.UTF_8))
                    return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
                }

                override fun decrypt(ciphertext: String): String {
                    val parts = ciphertext.split(':')
                    require(parts.size == 2) { "Malformed secret entry" }
                    val iv = Base64.decode(parts[0], Base64.NO_WRAP)
                    val data = Base64.decode(parts[1], Base64.NO_WRAP)
                    require(iv.isNotEmpty() && data.isNotEmpty()) { "Empty secret payload" }
                    val c =
                        Cipher.getInstance(TRANSFORMATION).apply {
                            init(Cipher.DECRYPT_MODE, cachedKey, GCMParameterSpec(GCM_TAG_BITS, iv))
                        }
                    return String(c.doFinal(data), Charsets.UTF_8)
                }
            },
        )

    fun put(
        name: String,
        value: String?,
    ) {
        vault.put(name, value)
        _version.update { it + 1 }
    }

    /** Returns the decrypted secret for [name], or `null` when absent or undecryptable (deleting invalid entries). */
    fun get(name: String): String? {
        val lostBefore = vault.lostKeys()
        val value = vault.get(name)
        if (vault.lostKeys() != lostBefore) _version.update { it + 1 }
        return value
    }

    /** Returns `true` only when [name] exists and decrypts cleanly; deletes undecryptable entries. */
    fun has(name: String): Boolean = get(name) != null

    /** Whether [name] failed to decrypt in this session and was cleared. */
    fun wasLost(name: String): Boolean = vault.wasLost(name)

    /** Clears the lost-key notice for [name] after the user dismisses it. */
    fun clearLost(name: String) {
        if (vault.clearLost(name)) _version.update { it + 1 }
    }

    /** Moves legacy API keys to their provider (and host-scoped custom) slot, copying ciphertext unchanged. */
    fun migrateLegacy(
        currentProviderId: String,
        customBaseUrl: String? = null,
    ) = with(ProviderScoped) { migrateLegacy(prefs.raw(), currentProviderId, customBaseUrl) }

    /** Migrates legacy plain-text news API keys into encrypted storage and removes the plain-text originals. */
    fun migrateNewsKeys(
        readPlaintext: (String) -> String?,
        removePlaintext: (String) -> Unit,
    ) {
        val migrated =
            vault.migratePlaintextKeys(
                listOf(
                    LEGACY_MARKETAUX_PREF to KEY_MARKETAUX,
                    LEGACY_NEWSDATA_PREF to KEY_NEWSDATA,
                ),
                readPlaintext,
                removePlaintext,
            )
        if (migrated > 0) _version.update { it + 1 }
    }

    companion object {
        const val KEY_MARKETAUX = "newsApiKey:marketaux"
        const val KEY_NEWSDATA = "newsApiKey:newsdata"
        private const val LEGACY_MARKETAUX_PREF = "marketaux"
        private const val LEGACY_NEWSDATA_PREF = "newsdata"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
