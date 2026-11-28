package dev.bullskanr.eval

import dev.bullskanr.domain.AnnouncementRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One labelled real-world item (see core/src/main/resources/gold). */
sealed interface GoldItem {
    val id: Int
    val title: String
    val source: String

    data class Company(
        override val id: Int,
        override val title: String,
        override val source: String,
        val symbol: String,
        val company: String,
        val isFiling: Boolean,
        val direction: Int,
        val event: String,
        val materiality: Double,
        val about: Boolean,
    ) : GoldItem

    data class Macro(
        override val id: Int,
        override val title: String,
        override val source: String,
        val factors: Set<Pair<String, Int>>,
        val persistence: String,
        val relevance: Double,
    ) : GoldItem
}

object GoldSet {
    fun load(resource: String = "/gold/gold_v1.json"): Pair<String, List<GoldItem>> {
        val text =
            GoldSet::class.java
                .getResourceAsStream(resource)!!
                .bufferedReader()
                .use { it.readText() }
        val root = Json.parseToJsonElement(text).jsonObject
        val items =
            root["items"]!!.jsonArray.map { el ->
                val o = el.jsonObject
                val l = o["label"]!!.jsonObject
                val kind = o.str("kind")
                if (kind == "macro") {
                    GoldItem.Macro(
                        o["id"]!!.jsonPrimitive.int,
                        o.str("title"),
                        o.str("source"),
                        l["factors"]!!
                            .jsonArray
                            .map { f ->
                                f.jsonObject.str("factor") to f.jsonObject["direction"]!!.jsonPrimitive.int
                            }.toSet(),
                        l.str("persistence"),
                        l["india_relevance"]!!.jsonPrimitive.double,
                    )
                } else {
                    GoldItem.Company(
                        o["id"]!!.jsonPrimitive.int,
                        o.str("title"),
                        o.str("source"),
                        o.str("symbol"),
                        o.str("company"),
                        kind == "filing",
                        l["direction"]!!.jsonPrimitive.int,
                        l.str("event"),
                        l["materiality"]!!.jsonPrimitive.double,
                        l["about"]!!.jsonPrimitive.boolean,
                    )
                }
            }
        return root.str("version") to items
    }

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content.orEmpty()

    /** Filings our rules mark routine never reach the model, so they are excluded from evaluation. */
    fun evaluable(items: List<GoldItem>) =
        items.filter {
            it !is GoldItem.Company || !it.isFiling ||
                !AnnouncementRules.isRoutine(it.source.substringAfter("NSE filing · "), it.title)
        }
}
