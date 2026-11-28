package dev.bullskanr.data

import android.content.SharedPreferences

/**
 * Each hosted provider keeps its own API key (in [SecretStore], encrypted) and its own chosen model (in [Settings]),
 * so switching providers never loses either.
 */
object ProviderScoped {
    /** Names used before keys and models were stored per provider. */
    private const val LEGACY_KEY = "hostedApiKey"
    private const val LEGACY_MODEL = "hostedModel"

    fun keyName(providerId: String) = "$LEGACY_KEY:$providerId"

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
     * Moves the old single key/model to [currentProviderId] (the provider they were used with), without overwriting
     * a per-provider value. Encrypted values are moved as-is: the ciphertext doesn't depend on the entry name.
     */
    fun migrateLegacy(
        prefs: RawPrefs,
        currentProviderId: String,
    ) {
        move(prefs, LEGACY_KEY, keyName(currentProviderId))
        move(prefs, LEGACY_MODEL, modelPref(currentProviderId))
    }

    private fun move(
        prefs: RawPrefs,
        from: String,
        to: String,
    ) {
        val v = prefs.getString(from) ?: return
        if (prefs.getString(to) == null) prefs.putString(to, v)
        prefs.remove(from)
    }
}
