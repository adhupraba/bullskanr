package dev.bullskanr.ml.tagger

import dev.bullskanr.domain.Sectors
import dev.bullskanr.domain.macro.MacroFactor
import dev.bullskanr.domain.macro.Persistence
import dev.bullskanr.ml.engine.GenRequest
import dev.bullskanr.ml.engine.GenResult
import dev.bullskanr.ml.engine.LlmEngine
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One factor movement as tagged by the model. */
data class FactorMove(
    val factor: MacroFactor,
    val direction: Double,
    val magnitude: Double,
    val sectors: List<String>,
)

data class MacroTag(
    val factors: List<FactorMove>,
    val persistence: Persistence,
    val credibility: Double,
    val indiaRelevance: Double,
)

sealed interface MacroParse {
    data class Ok(
        val tag: MacroTag,
    ) : MacroParse

    data class Failed(
        val reason: String,
    ) : MacroParse
}

@Serializable
internal data class FactorWire(
    val factor: String? = null,
    val direction: Double? = null,
    val magnitude: Double? = null,
    val sectors: List<String>? = null,
)

@Serializable
internal data class MacroWire(
    val factors: List<FactorWire>? = null,
    val persistence: String? = null,
    val credibility: Double? = null,
    val india_relevance: Double? = null,
)

object MacroSchema {
    val json: String =
        buildString {
            append("""{"type":"object","properties":{""")
            append(""""factors":{"type":"array","maxItems":4,"items":{"type":"object","properties":{""")
            append(
                """"factor":{"type":"string","enum":[""",
            ).append(MacroFactor.entries.joinToString(",") { "\"${it.wire}\"" }).append("]},")
            append(""""direction":{"type":"number","minimum":-1,"maximum":1},""")
            append(""""magnitude":{"type":"number","minimum":0,"maximum":1},""")
            append(""""sectors":{"type":"array","maxItems":4,"items":{"type":"string","enum":[""")
            append(Sectors.buckets.joinToString(",") { "\"$it\"" }).append("]}}")
            append("""},"required":["factor","direction","magnitude"],"additionalProperties":false}},""")
            append(""""persistence":{"type":"string","enum":["transient","lasting"]},""")
            append(""""credibility":{"type":"number","minimum":0,"maximum":1},""")
            append(""""india_relevance":{"type":"number","minimum":0,"maximum":1}""")
            append("""},"required":["factors","persistence","credibility","india_relevance"],"additionalProperties":false}""")
        }
}

object MacroPrompt {
    private const val BODY_CHARS = 1200

    val system: String =
        """
You read market-wide, economic and geopolitical news for an Indian stock investor. You do NOT judge any single company.
Identify which macro forces this news moves, and reply with one compact JSON object:
- factors: up to 4 of ${MacroFactor.entries.joinToString(", ") { it.wire }}.
  direction -1..1 in the factor's named direction: crude_oil +1 = oil price up; inr_strength +1 = rupee stronger;
  rates_india / rates_us +1 = rates up; us_trade_restriction / us_visa_restriction +1 = more restrictive;
  china_demand +1 = stronger; war_conflict +1 = escalation, -1 = de-escalation/ceasefire; global_risk_off +1 = global sell-off / fear;
  fii_flows +1 = foreign money flowing into India; commodity_metals +1 = metal prices up; monsoon_agri +1 = good monsoon/farm output;
  sector_policy: a government/regulator decision for specific sectors (list them in "sectors"; direction +1 = good for them).
  magnitude 0..1: 0.2 minor, 0.5 notable, 0.8+ major shock.
- persistence: "transient" (a one-off scare, a single day's move) or "lasting" (tariffs imposed, sanctions, policy change, war).
- credibility: 0..1 (official/major newspaper ≈ 0.9; speculation or unnamed sources ≈ 0.4; social media rumour ≈ 0.1).
- india_relevance: 0..1 how much it matters for Indian listed companies.
If the item is not market-relevant (sports, entertainment, a single company's routine news), return "factors": [] and india_relevance 0.
$UNTRUSTED_ITEM_NOTE
Output JSON only.
""".trim()

    fun user(
        title: String,
        body: String,
        source: String,
    ): String = "Item: " + quotedItem(source, title, body, BODY_CHARS)
}

object MacroParser {
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    fun parse(raw: String): MacroParse {
        var from = raw.indexOf('{')
        if (from < 0) return MacroParse.Failed("no JSON object in output")
        var first: MacroParse.Failed? = null
        while (from >= 0) {
            val obj = TagParser.extractJsonObject(raw, from)
            if (obj != null) {
                when (val r = parseObject(obj)) {
                    is MacroParse.Ok -> return r
                    is MacroParse.Failed -> if (first == null) first = r
                }
            }
            from = raw.indexOf('{', from + 1)
        }
        return first ?: MacroParse.Failed("no JSON object in output")
    }

    private fun parseObject(obj: String): MacroParse {
        val w =
            try {
                json.decodeFromString(MacroWire.serializer(), obj)
            } catch (e: Exception) {
                return MacroParse.Failed("invalid JSON: ${e.message?.take(80)}")
            }
        val factorsWire = w.factors ?: return MacroParse.Failed("missing factors")
        val factors =
            factorsWire.mapNotNull { f ->
                val factor = f.factor?.let(MacroFactor::fromWire) ?: return@mapNotNull null
                val dir = f.direction?.takeIf { it.isFinite() } ?: return@mapNotNull null
                val mag = f.magnitude?.takeIf { it.isFinite() } ?: return@mapNotNull null
                FactorMove(
                    factor,
                    dir.coerceIn(-1.0, 1.0),
                    mag.coerceIn(0.0, 1.0),
                    f.sectors
                        .orEmpty()
                        .map { it.trim().uppercase() }
                        .filter { it in Sectors.buckets },
                )
            }
        val persistence =
            when (w.persistence?.trim()?.lowercase()) {
                "lasting" -> Persistence.LASTING
                "transient" -> Persistence.TRANSIENT
                else -> return MacroParse.Failed("missing persistence")
            }
        val cred = w.credibility?.takeIf { it.isFinite() } ?: return MacroParse.Failed("missing credibility")
        val rel = w.india_relevance?.takeIf { it.isFinite() } ?: return MacroParse.Failed("missing india_relevance")
        return MacroParse.Ok(MacroTag(factors, persistence, cred.coerceIn(0.0, 1.0), rel.coerceIn(0.0, 1.0)))
    }
}

data class MacroOutcome(
    val parse: MacroParse,
    val raw: String,
    val gen: GenResult?,
    /** Set only when the engine itself failed (no answer at all), as opposed to a bad answer. */
    val error: String? = null,
)

/**
 * Tags one market-wide story with the on-device LLM. Retries once on unparseable output. An engine failure comes back
 * as [MacroOutcome.error]: the model never answered, so callers must not count it against the story.
 */
class MacroTagger(
    private val engine: LlmEngine,
    var constrainedJson: Boolean = true,
    var reusePrefix: Boolean = true,
) {
    private companion object {
        /** 4 factors × 4 sectors plus the other fields is ~170 tokens; room to spare so a big story isn't cut off. */
        const val MAX_OUTPUT_TOKENS = 320
    }

    suspend fun tag(
        title: String,
        body: String,
        source: String,
    ): MacroOutcome {
        var last: GenResult? = null
        var lastParse: MacroParse = MacroParse.Failed("not run")
        for (attempt in 1..2) {
            val r =
                try {
                    engine.generate(
                        GenRequest(
                            MacroPrompt.system,
                            MacroPrompt.user(title, body, source),
                            if (constrainedJson) MacroSchema.json else null,
                            maxOutputTokens = MAX_OUTPUT_TOKENS,
                            temperature = if (attempt == 1) 0.0 else 0.4,
                            reusePrefix = reusePrefix,
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    return MacroOutcome(MacroParse.Failed("engine error"), "", last, t.toString())
                }
            last = r
            lastParse = MacroParser.parse(r.text)
            if (lastParse is MacroParse.Ok) return MacroOutcome(lastParse, r.text, r)
        }
        return MacroOutcome(lastParse, last?.text.orEmpty(), last)
    }
}
