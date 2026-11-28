package dev.bullskanr.data

import android.content.Context
import dev.bullskanr.domain.RunSchedule
import dev.bullskanr.ml.engine.BackendChoice
import dev.bullskanr.ml.models.ModelCatalog
import dev.bullskanr.ml.models.ModelFileNames
import dev.bullskanr.ml.models.ModelTrust
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Prefix of the preference that remembers a model file's passed SHA-256 check ([Settings.checkedModel]). */
private const val CHECKED_MODEL_PREFIX = "modelChecked."

/** App settings in private SharedPreferences (never leaves the device). */
class Settings(
    private val context: Context,
) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    init {
        // Before models were kept per provider there was one "hostedModel"; it belongs to the selected provider.
        with(ProviderScoped) { migrateLegacy(prefs.raw(), providerId) }
    }

    private val _version = MutableStateFlow(0)

    /** Bumps on every change so UIs can recompose. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private fun changed() {
        _version.update { it + 1 }
    }

    /** Call after models are added/removed on disk so observers re-check. */
    fun notifyChanged() = changed()

    var schedule: RunSchedule
        @Synchronized
        get() =
            RunSchedule(
                times = prefs.getString("times", null)?.let(RunSchedule::decode) ?: RunSchedule.DEFAULT.times,
                weekdaysOnly = prefs.getBoolean("weekdaysOnly", RunSchedule.DEFAULT.weekdaysOnly),
            )

        @Synchronized
        set(v) {
            prefs
                .edit()
                .putString("times", RunSchedule.encode(v.times))
                .putBoolean("weekdaysOnly", v.weekdaysOnly)
                .apply()
            changed()
        }

    /** Atomically reads, transforms, and persists [schedule]. */
    @Synchronized
    fun updateSchedule(transform: (RunSchedule) -> RunSchedule) {
        schedule = transform(schedule)
    }

    @Synchronized
    fun addTime(t: LocalTime) {
        updateSchedule { it.copy(times = (it.times + t).distinct().sorted()) }
    }

    @Synchronized
    fun removeTime(t: LocalTime) {
        updateSchedule { it.copy(times = it.times - t) }
    }

    /**
     * One-time migration of legacy plain-text Marketaux and NewsData keys out of `settings` into encrypted
     * [SecretStore], removing the plain-text preference entries afterwards.
     */
    fun migrateNewsKeysTo(secrets: SecretStore) {
        secrets.migrateNewsKeys(
            readPlaintext = { key -> prefs.getString(key, null) },
            removePlaintext = { key -> prefs.edit().remove(key).apply() },
        )
    }

    var backend: BackendChoice
        get() = runCatching { BackendChoice.valueOf(prefs.getString("backend", "GPU")!!) }.getOrDefault(BackendChoice.GPU)
        set(v) {
            prefs.edit().putString("backend", v.name).apply()
            changed()
        }

    var modelFileName: String?
        get() = prefs.getString("model", null)
        set(v) {
            prefs.edit().putString("model", v).apply()
            changed()
        }

    var nextRunAt: Long
        get() = prefs.getLong("nextRunAt", 0)
        set(v) {
            prefs.edit().putLong("nextRunAt", v).apply()
            changed()
        }

    /** Weekdays with no NSE archive file (holidays), so backfill doesn't retry them. */
    var noDataDates: Set<String>
        get() = prefs.getStringSet("noDataDates", emptySet()).orEmpty().toSet()
        set(v) {
            prefs.edit().putStringSet("noDataDates", v).apply()
        }

    /** True once the notification permission was asked for, so the app asks only once, not on every start (UI-11). */
    var askedNotificationPermission: Boolean
        get() = prefs.getBoolean("askedNotifications", false)
        set(v) {
            prefs.edit().putBoolean("askedNotifications", v).apply()
        }

    /** One-time startup repair flag: clears pre-fix [noDataDates] entries from non-404 errors. */
    var repairedNoDataDates: Boolean
        get() = prefs.getBoolean("repairedNoDataDates", false)
        set(v) {
            prefs.edit().putBoolean("repairedNoDataDates", v).apply()
        }

    /** One-time startup repair flag: retries filings previously marked processed after parse failures. */
    var repairedFailedFilings: Boolean
        get() = prefs.getBoolean("repairedFailedFilings", false)
        set(v) {
            prefs.edit().putBoolean("repairedFailedFilings", v).apply()
        }

    /** Minutes of on-device tagging per scheduled run; the rest is read by the catch-up job while charging. */
    var tagBudgetMinutes: Int
        get() = prefs.getInt("tagBudgetMin", 12)
        set(v) {
            prefs.edit().putInt("tagBudgetMin", v.coerceIn(1, 120)).apply()
            changed()
        }

    var catchUpEnabled: Boolean
        get() = prefs.getBoolean("catchUp", true)
        set(v) {
            prefs.edit().putBoolean("catchUp", v).apply()
            changed()
        }

    var watchEnabled: Boolean
        get() = prefs.getBoolean("watch", true)
        set(v) {
            prefs.edit().putBoolean("watch", v).apply()
            changed()
        }

    // ── where news is read ──

    /** "ON_DEVICE" (model on this phone) or "HOSTED" (user's OpenAI-compatible provider). */
    var llmMode: String
        get() = prefs.getString("llmMode", "ON_DEVICE")!!
        set(v) {
            prefs.edit().putString("llmMode", v).apply()
            changed()
        }
    val useHosted: Boolean get() = llmMode == "HOSTED"

    var providerId: String
        get() = prefs.getString("provider", "cloudflare")!!
        set(v) {
            prefs.edit().putString("provider", v).apply()
            changed()
        }

    /** Cloudflare account id (part of the base URL; not a secret). */
    var accountId: String
        get() = prefs.getString("accountId", "").orEmpty()
        set(v) {
            prefs.edit().putString("accountId", v.trim()).apply()
            changed()
        }

    var customBaseUrl: String
        get() = prefs.getString("customBaseUrl", "").orEmpty()
        set(v) {
            prefs.edit().putString("customBaseUrl", v.trim()).apply()
            changed()
        }

    /** Chosen model of the selected provider (each provider remembers its own). Empty = the preset's default model. */
    var hostedModel: String
        get() = hostedModel(providerId)
        set(v) {
            prefs.edit().putString(ProviderScoped.modelPref(providerId), v.trim()).apply()
            changed()
        }

    fun hostedModel(providerId: String): String = prefs.getString(ProviderScoped.modelPref(providerId), "").orEmpty()

    /** ReasoningEffort name; NOT_SET = send nothing (provider default). */
    var reasoningEffort: String
        get() = prefs.getString("reasoningEffort", "NOT_SET")!!
        set(v) {
            prefs.edit().putString("reasoningEffort", v).apply()
            changed()
        }

    /** If the hosted model fails (offline, key, quota), read on the phone instead of waiting. */
    var fallbackToLocal: Boolean
        get() = prefs.getBoolean("fallbackToLocal", true)
        set(v) {
            prefs.edit().putBoolean("fallbackToLocal", v).apply()
            changed()
        }

    /** What a provider+model+effort accepts on the wire (WireCaps.encode()), learned from its errors. */
    fun wireCaps(key: String): String? = prefs.getString("wire:$key", null)

    fun setWireCaps(
        key: String,
        caps: String,
    ) {
        prefs.edit().putString("wire:$key", caps).apply()
    }

    /** Token usage reported by the provider, per IST day and month. */
    data class Usage(
        val day: String,
        val dayIn: Long,
        val dayOut: Long,
        val month: String,
        val monthIn: Long,
        val monthOut: Long,
        val requestsDay: Long,
    )

    val usage: Usage
        get() =
            Usage(
                prefs.getString("u.day", "")!!,
                prefs.getLong("u.dayIn", 0),
                prefs.getLong("u.dayOut", 0),
                prefs.getString("u.month", "")!!,
                prefs.getLong("u.monthIn", 0),
                prefs.getLong("u.monthOut", 0),
                prefs.getLong("u.req", 0),
            )

    @Synchronized
    fun addUsage(
        inTokens: Int,
        outTokens: Int,
    ) {
        val today = LocalDate.now(ZoneId.of("Asia/Kolkata"))
        val day = today.toString()
        val month = day.take(7)
        val u = usage
        val sameDay = u.day == day
        val sameMonth = u.month == month
        prefs
            .edit()
            .putString("u.day", day)
            .putLong("u.dayIn", (if (sameDay) u.dayIn else 0) + inTokens)
            .putLong(
                "u.dayOut",
                (if (sameDay) u.dayOut else 0) + outTokens,
            ).putLong("u.req", (if (sameDay) u.requestsDay else 0) + 1)
            .putString("u.month", month)
            .putLong("u.monthIn", (if (sameMonth) u.monthIn else 0) + inTokens)
            .putLong(
                "u.monthOut",
                (if (sameMonth) u.monthOut else 0) + outTokens,
            ).apply()
        changed()
    }

    var symbolsLoadedAt: Long
        get() = prefs.getLong("symbolsLoadedAt", 0)
        set(v) {
            prefs.edit().putLong("symbolsLoadedAt", v).apply()
        }

    val modelsDir: File
        get() = (context.getExternalFilesDir("models") ?: File(context.filesDir, "models")).apply { mkdirs() }

    fun modelFiles(): List<File> = modelsDir.listFiles { f -> f.isFile && f.name.endsWith(".litertlm") }?.sortedBy { it.name }.orEmpty()

    /**
     * The model runs use: the selected one, else a catalog model (recommended first). Any other file in the folder
     * (copied over USB, say) is never picked on its own; the user selects it in the Model tab (SEC-10).
     */
    fun resolveModel(): File? {
        val files = modelFiles()
        val name = ModelFileNames.autoPick(files.map { it.name }, modelFileName, ModelCatalog.all.map { it.fileName }) ?: return null
        return files.firstOrNull { it.name == name }
    }

    /** [ModelTrust.fingerprint] of model file [name] when it last passed the SHA-256 check, or null. */
    fun checkedModel(name: String): String? = prefs.getString(CHECKED_MODEL_PREFIX + name, null)

    /** Records (or with null, forgets) that model file [name] passed the SHA-256 check as [fingerprint]. */
    fun setCheckedModel(
        name: String,
        fingerprint: String?,
    ) {
        prefs.edit().putString(CHECKED_MODEL_PREFIX + name, fingerprint).apply()
    }
}
