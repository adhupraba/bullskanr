package dev.bullskanr.ml.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class CustomProviderKeysTest {
    @Test fun `changed host produces different key slot so old key is isolated`() {
        val first = CustomProviderKeys.keyName("custom", "https://host-a.example.com/v1")
        val second = CustomProviderKeys.keyName("custom", "https://host-b.example.com/v1")
        val subdomain = CustomProviderKeys.keyName("custom", "https://other.host-a.example.com/v1")
        val differentPort = CustomProviderKeys.keyName("custom", "https://host-a.example.com:8443/v1")

        assertEquals("hostedApiKey:custom:host-a.example.com", first)
        assertEquals("hostedApiKey:custom:host-b.example.com", second)
        assertNotEquals(first, second)
        assertNotEquals(first, subdomain)
        assertNotEquals(first, differentPort)
    }

    @Test fun `same host with different path case whitespace or default port preserves key`() {
        val base = CustomProviderKeys.keyName("custom", "https://my-llm.example.com/v1")
        val differentPath = CustomProviderKeys.keyName("custom", "https://my-llm.example.com/api/v2/chat")
        val upperHost = CustomProviderKeys.keyName("custom", "  HTTPS://MY-LLM.Example.Com/v1  ")
        val explicitDefaultPort = CustomProviderKeys.keyName("custom", "https://my-llm.example.com:443/v1")

        assertEquals("hostedApiKey:custom:my-llm.example.com", base)
        assertEquals(base, differentPath)
        assertEquals(base, upperHost)
        assertEquals(base, explicitDefaultPort)
    }

    @Test fun `non-https blank or invalid url returns null`() {
        assertNull(CustomProviderKeys.keyName("custom", null))
        assertNull(CustomProviderKeys.keyName("custom", ""))
        assertNull(CustomProviderKeys.keyName("custom", "   "))
        assertNull(CustomProviderKeys.keyName("custom", "http://my-llm.example.com/v1"))
        assertNull(CustomProviderKeys.keyName("custom", "ftp://my-llm.example.com/v1"))
        assertNull(CustomProviderKeys.keyName("custom", "https://"))
        assertNull(CustomProviderKeys.keyName("custom", "https:///v1"))
        assertNull(CustomProviderKeys.keyName("custom", "not a url"))

        assertNull(CustomProviderKeys.normalizedHttpsHost("http://example.com"))
        assertNull(CustomProviderKeys.normalizedHttpsHost(""))
    }

    @Test fun `ipv6 host normalizes cleanly with and without non-default port`() {
        assertEquals("[::1]", CustomProviderKeys.normalizedHttpsHost("https://[::1]/v1"))
        assertEquals("[::1]:8443", CustomProviderKeys.normalizedHttpsHost("https://[::1]:8443/v1"))
    }

    @Test fun `preset providers ignore customBaseUrl`() {
        assertEquals("hostedApiKey:openai", CustomProviderKeys.keyName("openai", null))
        assertEquals("hostedApiKey:openai", CustomProviderKeys.keyName("openai", "http://ignored"))
        assertEquals("hostedApiKey:groq", CustomProviderKeys.keyName("groq", "https://other.example/v1"))
    }
}
