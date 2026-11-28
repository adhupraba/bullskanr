package dev.bullskanr.ml.engine

import kotlinx.coroutines.CancellationException

/**
 * Storage and cipher abstraction for encrypted secrets, kept free of Android dependencies so decryption
 * failure recovery and key migration can be unit-tested in `:core`.
 */
interface EncryptedSlotStore {
    fun readCiphertext(name: String): String?

    fun writeCiphertext(
        name: String,
        ciphertext: String,
    )

    fun remove(name: String)

    fun encrypt(plaintext: String): String

    fun decrypt(ciphertext: String): String
}

/**
 * Pure read/write/recovery logic for encrypted secret slots backed by an [EncryptedSlotStore].
 *
 * When a stored entry fails to decrypt (for example after a device transfer where the Android Keystore key
 * is missing, or when ciphertext is corrupt), the undecryptable entry is removed, [get] returns `null`,
 * [has] returns `false`, and the slot name is recorded in [lostKeys] until cleared or replaced.
 */
class SecretVaultLogic(
    private val store: EncryptedSlotStore,
) {
    private val lock = Any()
    private val lost = LinkedHashSet<String>()

    /** Stores [value] encrypted under [name], or deletes [name] when [value] is null or empty. */
    fun put(
        name: String,
        value: String?,
    ) {
        synchronized(lock) {
            lost.remove(name)
            if (value.isNullOrEmpty()) {
                store.remove(name)
                return
            }
            store.writeCiphertext(name, store.encrypt(value))
        }
    }

    /**
     * Returns the decrypted secret for [name], or `null` when absent or undecryptable.
     * Undecryptable entries are deleted from storage and recorded in [lostKeys].
     */
    fun get(name: String): String? {
        synchronized(lock) {
            val stored = store.readCiphertext(name) ?: return null
            val plain =
                try {
                    store.decrypt(stored)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    store.remove(name)
                    lost.add(name)
                    return null
                }
            if (plain.isEmpty()) {
                store.remove(name)
                return null
            }
            return plain
        }
    }

    /** Returns `true` only when [name] is present and decrypts cleanly. */
    fun has(name: String): Boolean = get(name) != null

    /** Slot names whose stored ciphertext failed to decrypt during this session. */
    fun lostKeys(): Set<String> = synchronized(lock) { lost.toSet() }

    /** Whether [name] failed to decrypt during this session and has not yet been cleared or replaced. */
    fun wasLost(name: String): Boolean = synchronized(lock) { name in lost }

    /** Clears the lost notice for [name]; returns `true` if a notice was present. */
    fun clearLost(name: String): Boolean = synchronized(lock) { lost.remove(name) }

    /**
     * One-time migration from plain-text entries (`legacyKey -> secretName`). Non-blank legacy values are
     * encrypted into [secretName] unless a valid encrypted secret already exists there, and the plain-text
     * entry is removed. Returns the number of non-blank keys newly migrated.
     */
    fun migratePlaintextKeys(
        mappings: List<Pair<String, String>>,
        readPlaintext: (String) -> String?,
        removePlaintext: (String) -> Unit,
    ): Int {
        var migrated = 0
        for ((legacyKey, secretName) in mappings) {
            val raw = readPlaintext(legacyKey) ?: continue
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty() && !has(secretName)) {
                put(secretName, trimmed)
                migrated++
            }
            removePlaintext(legacyKey)
        }
        return migrated
    }
}
