package dev.bullskanr.data

import android.content.SharedPreferences
import dev.bullskanr.ml.engine.CustomProviderKeys

/**
 * Each hosted provider keeps its own API key (in [SecretStore], encrypted) and its own chosen model (in [Settings]),
 * so switching providers never loses either. Custom server keys are further scoped by normalized HTTPS host.
 */
object ProviderScoped {
    /** Names used before keys and models were stored per provider. */
    private const val LEGACY_KEY = "hostedApiKey"
    private const val LEGACY_MODEL = "hostedModel"

    /** Key slot name for preset (non-custom) providers. */
    fun keyName(providerId: String): String {
        require(providerId != CustomProviderKeys.CUSTOM_PROVIDER_ID) {
            "Custom provider keys must be scoped with customBaseUrl"
        }
        return CustomProviderKeys.keyName(providerId, null)!!
    }

    /**
     * Key slot name for [providerId], scoping `"custom"` to the normalized HTTPS host in [customBaseUrl]
     * (or returning `null` when `"custom"` lacks a valid HTTPS URL).
     */
    fun keyName(
        providerId: String,
        customBaseUrl: String?,
    ): String? = CustomProviderKeys.keyName(providerId, customBaseUrl)

    fun modelPref(providerId: String) = "$LEGACY_MODEL:$providerId"

    /** Minimal string store, so the migration can be unit-tested without Android. */
    interface RawPrefs {
        fun getString(key: String): String?

        fun putString(
            key: String,
            value: String,
        )

        fun remove(key: String)
    }

    fun SharedPreferences.raw(): RawPrefs =
        object : RawPrefs {
            override fun getString(key: String) = this@raw.getString(key, null)

            override fun putString(
                key: String,
                value: String,
            ) {
                edit().putString(key, value).apply()
            }

            override fun remove(key: String) {
                edit().remove(key).apply()
            }
        }

    /**
     * Moves legacy un-scoped keys/models to [currentProviderId] (and moves legacy `hostedApiKey:custom` to the
     * host-scoped custom slot when [customBaseUrl] has a valid HTTPS host), without overwriting existing entries.
     * Encrypted values are moved as-is: the ciphertext doesn't depend on the entry name.
     */
    fun migrateLegacy(
        prefs: RawPrefs,
        currentProviderId: String,
        customBaseUrl: String? = null,
    ) {
        moveOrDrop(prefs, LEGACY_KEY, keyName(currentProviderId, customBaseUrl))
        moveOrDrop(prefs, CustomProviderKeys.legacyCustomKeyName(), keyName(CustomProviderKeys.CUSTOM_PROVIDER_ID, customBaseUrl))
        moveOrDrop(prefs, LEGACY_MODEL, modelPref(currentProviderId))
    }

    private fun moveOrDrop(
        prefs: RawPrefs,
        from: String,
        to: String?,
    ) {
        val v = prefs.getString(from) ?: return
        if (to != null && prefs.getString(to) == null) prefs.putString(to, v)
        prefs.remove(from)
    }
}
