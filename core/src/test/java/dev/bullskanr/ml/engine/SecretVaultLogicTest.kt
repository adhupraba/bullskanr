package dev.bullskanr.ml.engine

import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecretVaultLogicTest {
    private class FakeEncryptedStore(
        var failDecrypt: Boolean = false,
        var decryptException: Exception? = null,
    ) : EncryptedSlotStore {
        val raw = mutableMapOf<String, String>()

        override fun readCiphertext(name: String): String? = raw[name]

        override fun writeCiphertext(
            name: String,
            ciphertext: String,
        ) {
            raw[name] = ciphertext
        }

        override fun remove(name: String) {
            raw.remove(name)
        }

        override fun encrypt(plaintext: String): String = "enc:$plaintext"

        override fun decrypt(ciphertext: String): String {
            decryptException?.let { throw it }
            if (failDecrypt || !ciphertext.startsWith("enc:")) throw IllegalStateException("Decryption failed")
            return ciphertext.removePrefix("enc:")
        }
    }

    @Test fun `put and get round-trip encrypts value and reports has true`() {
        val store = FakeEncryptedStore()
        val vault = SecretVaultLogic(store)

        vault.put("newsApiKey:marketaux", "mk-secret")

        assertEquals("enc:mk-secret", store.raw["newsApiKey:marketaux"])
        assertTrue(vault.has("newsApiKey:marketaux"))
        assertEquals("mk-secret", vault.get("newsApiKey:marketaux"))
        assertFalse(vault.wasLost("newsApiKey:marketaux"))
    }

    @Test fun `put null or empty deletes entry and clears lost notice`() {
        val store = FakeEncryptedStore()
        val vault = SecretVaultLogic(store)
        vault.put("k", "val")
        assertTrue(vault.has("k"))

        vault.put("k", null)
        assertFalse(vault.has("k"))
        assertNull(vault.get("k"))
        assertFalse("k" in store.raw)

        vault.put("k", "val2")
        vault.put("k", "")
        assertFalse(vault.has("k"))
        assertFalse("k" in store.raw)
    }

    @Test fun `undecryptable entry on get deletes entry returns null and records lost key`() {
        val store = FakeEncryptedStore()
        store.raw["hostedApiKey:openai"] = "old-device-ciphertext"
        store.failDecrypt = true
        val vault = SecretVaultLogic(store)

        assertNull(vault.get("hostedApiKey:openai"))
        assertFalse("hostedApiKey:openai" in store.raw)
        assertTrue(vault.wasLost("hostedApiKey:openai"))
        assertEquals(setOf("hostedApiKey:openai"), vault.lostKeys())
        assertNull(vault.get("hostedApiKey:openai"))
        assertTrue(vault.wasLost("hostedApiKey:openai"))
    }

    @Test fun `has returns false and deletes corrupt or undecryptable entry`() {
        val store = FakeEncryptedStore()
        store.raw["newsApiKey:newsdata"] = "corrupt"
        val vault = SecretVaultLogic(store)

        assertFalse(vault.has("newsApiKey:newsdata"))
        assertFalse("newsApiKey:newsdata" in store.raw)
        assertTrue(vault.wasLost("newsApiKey:newsdata"))
    }

    @Test fun `replacing or clearing lost key clears lost status`() {
        val store = FakeEncryptedStore()
        store.raw["k1"] = "bad"
        store.raw["k2"] = "bad"
        val vault = SecretVaultLogic(store)

        assertFalse(vault.has("k1"))
        assertFalse(vault.has("k2"))
        assertEquals(setOf("k1", "k2"), vault.lostKeys())

        vault.put("k1", "fresh-secret")
        assertFalse(vault.wasLost("k1"))
        assertTrue(vault.has("k1"))
        assertEquals("fresh-secret", vault.get("k1"))

        assertTrue(vault.clearLost("k2"))
        assertFalse(vault.wasLost("k2"))
        assertFalse(vault.clearLost("k2"))
    }

    @Test fun `cancellation exception from decrypt is rethrown without deleting entry`() {
        val store = FakeEncryptedStore(decryptException = CancellationException("cancelled"))
        store.raw["k"] = "enc:secret"
        val vault = SecretVaultLogic(store)

        assertFailsWith<CancellationException> { vault.get("k") }
        assertEquals("enc:secret", store.raw["k"])
        assertFalse(vault.wasLost("k"))
    }

    @Test fun `migratePlaintextKeys copies non-blank keys skips blank preserves existing and removes originals`() {
        val store = FakeEncryptedStore()
        val vault = SecretVaultLogic(store)
        vault.put("newsApiKey:existing", "already-encrypted")

        val legacy =
            mutableMapOf(
                "marketaux" to "  mk-123  ",
                "newsdata" to "   ",
                "existing" to "old-plaintext",
            )

        val migrated =
            vault.migratePlaintextKeys(
                mappings =
                    listOf(
                        "marketaux" to "newsApiKey:marketaux",
                        "newsdata" to "newsApiKey:newsdata",
                        "existing" to "newsApiKey:existing",
                        "missing" to "newsApiKey:missing",
                    ),
                readPlaintext = { legacy[it] },
                removePlaintext = { legacy.remove(it) },
            )

        assertEquals(1, migrated)
        assertEquals("mk-123", vault.get("newsApiKey:marketaux"))
        assertFalse(vault.has("newsApiKey:newsdata"))
        assertEquals("already-encrypted", vault.get("newsApiKey:existing"))
        assertFalse(vault.has("newsApiKey:missing"))
        assertTrue(legacy.isEmpty())
    }
}
