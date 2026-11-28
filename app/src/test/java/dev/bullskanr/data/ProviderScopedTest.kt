package dev.bullskanr.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class ProviderScopedTest {
    private class MapPrefs(
        vararg init: Pair<String, String>,
    ) : ProviderScoped.RawPrefs {
        val map = mutableMapOf(*init)

        override fun getString(key: String) = map[key]

        override fun putString(
            key: String,
            value: String,
        ) {
            map[key] = value
        }

        override fun remove(key: String) {
            map.remove(key)
        }
    }

    @Test fun `each provider has its own key and model slot`() {
        assertNotEquals(ProviderScoped.keyName("openai"), ProviderScoped.keyName("groq"))
        assertNotEquals(ProviderScoped.modelPref("openai"), ProviderScoped.modelPref("groq"))
    }

    @Test fun `old single key and model move to the provider selected at upgrade time`() {
        val p = MapPrefs("hostedApiKey" to "iv:cipher", "hostedModel" to "gpt-6-luna")
        ProviderScoped.migrateLegacy(p, "openai")
        assertEquals("iv:cipher", p.getString(ProviderScoped.keyName("openai")))
        assertEquals("gpt-6-luna", p.getString(ProviderScoped.modelPref("openai")))
        assertNull(p.getString("hostedApiKey"))
        assertNull(p.getString("hostedModel"))
        assertNull(p.getString(ProviderScoped.keyName("groq")))
    }

    @Test fun `migration never overwrites a per-provider value and is a no-op afterwards`() {
        val p = MapPrefs("hostedApiKey" to "old", ProviderScoped.keyName("openai") to "new")
        ProviderScoped.migrateLegacy(p, "openai")
        assertEquals("new", p.getString(ProviderScoped.keyName("openai")))
        assertNull(p.getString("hostedApiKey"))
        val before = p.map.toMap()
        ProviderScoped.migrateLegacy(p, "groq")
        assertEquals(before, p.map)
    }

    @Test fun `custom provider keys follow normalized https host and reject blank or non-https`() {
        val slotA1 = ProviderScoped.keyName("custom", "https://LLM.Example.com/v1")
        val slotA2 = ProviderScoped.keyName("custom", "https://llm.example.com/api/v2")
        val slotB = ProviderScoped.keyName("custom", "https://other.example.com/v1")
        assertEquals("hostedApiKey:custom:llm.example.com", slotA1)
        assertEquals(slotA1, slotA2)
        assertNotEquals(slotA1, slotB)
        assertNull(ProviderScoped.keyName("custom", ""))
        assertNull(ProviderScoped.keyName("custom", "http://llm.example.com/v1"))
        assertFailsWith<IllegalArgumentException> { ProviderScoped.keyName("custom") }
    }

    @Test fun `legacy hostedApiKey custom migrates to host-scoped slot when customBaseUrl is valid https`() {
        val p = MapPrefs("hostedApiKey:custom" to "iv:cipher", "hostedModel" to "llama")
        ProviderScoped.migrateLegacy(p, "openai", "https://My.Server.local/v1")
        assertEquals("iv:cipher", p.getString("hostedApiKey:custom:my.server.local"))
        assertNull(p.getString("hostedApiKey:custom"))
        assertEquals("llama", p.getString(ProviderScoped.modelPref("openai")))
    }

    @Test fun `legacy hostedApiKey and hostedApiKey custom are dropped when customBaseUrl is blank or non-https`() {
        val p = MapPrefs("hostedApiKey" to "iv:single", "hostedApiKey:custom" to "iv:custom")
        ProviderScoped.migrateLegacy(p, "custom", "http://insecure.local/v1")
        assertNull(p.getString("hostedApiKey"))
        assertNull(p.getString("hostedApiKey:custom"))
        assertNull(p.getString("hostedApiKey:custom:insecure.local"))
    }
}
