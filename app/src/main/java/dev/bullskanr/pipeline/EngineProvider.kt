package dev.bullskanr.pipeline

import dev.bullskanr.data.ProviderScoped
import dev.bullskanr.data.SecretStore
import dev.bullskanr.data.Settings
import dev.bullskanr.ml.engine.CustomProviderKeys
import dev.bullskanr.ml.engine.HostedConfig
import dev.bullskanr.ml.engine.HostedModels
import dev.bullskanr.ml.engine.OpenAiCompatEngine
import dev.bullskanr.ml.engine.Providers
import dev.bullskanr.ml.engine.ReasoningEffort
import dev.bullskanr.ml.engine.WireCaps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Builds the hosted engine the user chose, with per-provider keys and models. On-device models are loaded by [TaggingService]. */
class EngineProvider(
    private val settings: Settings,
    private val secrets: SecretStore,
) {
    init {
        secrets.migrateLegacy(settings.providerId, settings.customBaseUrl)
    }

    /** API key slot of [providerId]; `"custom"` is scoped to the normalized HTTPS host in `settings.customBaseUrl`. */
    private fun keyName(providerId: String = settings.providerId): String? = ProviderScoped.keyName(providerId, settings.customBaseUrl)

    private fun apiKey(): String? = keyName()?.let { secrets.get(it) }

    fun hasKey(providerId: String = settings.providerId): Boolean = keyName(providerId)?.let { secrets.has(it) } ?: false

    fun saveKey(key: String?) {
        val name = keyName() ?: return
        secrets.put(name, key?.trim())
    }

    /** Providers that already have a saved key (shown on the Model tab). */
    fun providersWithKey(): Set<String> =
        Providers.all
            .map { it.id }
            .filter { hasKey(it) }
            .toSet()

    private fun baseUrl(): String {
        val preset = Providers.byId(settings.providerId)
        return if (preset.id == "custom") settings.customBaseUrl else preset.resolveBaseUrl(settings.accountId)
    }

    /** Null when the hosted option isn't fully configured yet. */
    fun hostedConfig(): HostedConfig? {
        val preset = Providers.byId(settings.providerId)
        val base = baseUrl()
        val model = settings.hostedModel.ifBlank { preset.defaultModel }
        val key = apiKey()
        if (base.isBlank() || model.isBlank() || key.isNullOrBlank()) return null
        if (preset.needsAccountId && settings.accountId.isBlank()) return null
        if (CustomProviderKeys.normalizedHttpsHost(base) == null) return null // keys only over HTTPS with valid host
        val effort = ReasoningEffort.from(settings.reasoningEffort)
        return HostedConfig(base, key, model, preset.name, preset.extraParams, effort.wire, preset.reasoningStyle, effort.headroom)
    }

    /** Settings needed to reach the provider at all (listing models doesn't need a model). */
    private fun missingConnectionSetting(): String? {
        val preset = Providers.byId(settings.providerId)
        return when {
            preset.needsAccountId && settings.accountId.isBlank() -> {
                "Enter your ${preset.name} account ID"
            }

            preset.id == "custom" && settings.customBaseUrl.isBlank() -> {
                "Enter the base URL"
            }

            preset.id == "custom" && !settings.customBaseUrl.trim().startsWith("https://", ignoreCase = true) -> {
                "The base URL must start with https://"
            }

            preset.id == "custom" && CustomProviderKeys.normalizedHttpsHost(settings.customBaseUrl) == null -> {
                "Enter a valid https:// base URL"
            }

            !hasKey() -> {
                "Enter your API key"
            }

            else -> {
                null
            }
        }
    }

    fun missingHostedSetting(): String? {
        val preset = Providers.byId(settings.providerId)
        return missingConnectionSetting()
            ?: if (settings.hostedModel.isBlank() && preset.defaultModel.isBlank()) "Choose a model" else null
    }

    /**
     * The hosted engine with what's already known about this provider+model+effort.
     * [fresh] starts again from the preset's documented defaults (used by "Test connection" to re-check).
     */
    fun hostedEngine(fresh: Boolean = false): OpenAiCompatEngine? {
        val cfg = hostedConfig() ?: return null
        val preset = Providers.byId(settings.providerId)
        val capsKey = "${preset.id}:${cfg.model}:${settings.reasoningEffort}"
        val known = if (fresh) null else WireCaps.decode(settings.wireCaps(capsKey))
        val caps = known ?: WireCaps(tokenParam = preset.tokenParam).also { settings.setWireCaps(capsKey, it.encode()) }
        return OpenAiCompatEngine(cfg, caps, onCapsChanged = { settings.setWireCaps(capsKey, it.encode()) })
    }

    /** Chat models the provider offers. Throws with a readable message when settings are missing or the request fails. */
    suspend fun listModels(): List<String> =
        withContext(Dispatchers.IO) {
            missingConnectionSetting()?.let { throw IllegalStateException(it) }
            val key = apiKey() ?: throw IllegalStateException("Enter your API key")
            HostedModels.list(Providers.byId(settings.providerId).modelList, baseUrl(), key)
        }
}
