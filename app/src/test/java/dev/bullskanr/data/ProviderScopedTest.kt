package dev.bullskanr.data

import kotlin.test.Test
import kotlin.test.assertEquals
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
}
