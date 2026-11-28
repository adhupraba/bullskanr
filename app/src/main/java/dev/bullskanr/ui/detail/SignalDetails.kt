package dev.bullskanr.ui.detail

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

internal val componentOrder = listOf("fundamentals", "news", "macro", "regime", "insider", "ownership")

/** Everything the verdict card needs, parsed once from the stored signal. */
internal data class SignalDetails(
    val reasons: Map<String, List<String>>,
    val notes: List<String>,
    val contributions: Map<String, Double>?,
    val evidence: Map<String, Double>?,
    /** "buy", "trim", "sell" cut-offs the verdict used; null for verdicts stored before they were saved. */
    val cuts: Map<String, Double>? = null,
)

internal fun parseDetails(json: String): SignalDetails =
    runCatching {
        val o = Json.parseToJsonElement(json) as JsonObject

        fun list(k: String) = (o[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()

        fun map(k: String) =
            (o[k] as? JsonObject)?.mapNotNull { (key, v) -> (v as? JsonPrimitive)?.doubleOrNull?.let { key to it } }?.toMap()
        SignalDetails(componentOrder.associateWith(::list), list("notes"), map("contrib"), map("evidence"), map("cuts"))
    }.getOrDefault(SignalDetails(emptyMap(), emptyList(), null, null))
