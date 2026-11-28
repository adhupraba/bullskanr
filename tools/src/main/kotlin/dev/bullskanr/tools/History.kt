package dev.bullskanr.tools

import dev.bullskanr.domain.Dates
import dev.bullskanr.domain.InsiderTrade
import dev.bullskanr.domain.OwnershipPoint
import dev.bullskanr.domain.QuarterFacts
import dev.bullskanr.domain.Sectors
import dev.bullskanr.domain.XbrlParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class UniverseRow(
    val symbol: String,
    val name: String,
    val industry: String,
    val sector: String,
)

/** Quarterly facts plus the moment they became public (exchange broadcast). */
data class DatedQuarter(
    val facts: QuarterFacts,
    val publishedAt: Long,
)

data class DatedInsider(
    val trade: InsiderTrade,
    val publishedAt: Long,
)

data class DatedOwnership(
    val point: OwnershipPoint,
    val publishedAt: Long,
)

/**
 * Downloads (once, cached in data/cache) and loads 3 years of point-in-time history for the backtest universe.
 */
class History(
    private val root: File = File("data"),
) {
    private companion object {
        const val INSIDER_DISCLOSURE_LAG_MS = 7 * 86_400_000L
    }

    private val cache = File(root, "cache")
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
    private val ist = ZoneId.of("Asia/Kolkata")
    private val mon = DateTimeFormatter.ofPattern("MMM", Locale.US)

    fun log(msg: String) = println("[${LocalTime.now().withNano(0)}] $msg")

    // ───────────── universe ─────────────

    fun universe(extra: List<String> = emptyList()): List<UniverseRow> {
        val csv =
            Net
                .cached(
                    File(cache, "universe/ind_nifty200list.csv"),
                    "https://nsearchives.nseindia.com/content/indices/ind_nifty200list.csv",
                )!!
                .toString(Charsets.UTF_8)
        val rows =
            csv
                .lineSequence()
                .drop(1)
                .mapNotNull { l ->
                    val c = l.split(',')
                    if (c.size < 3 || c[2].isBlank()) {
                        null
                    } else {
                        val name = c[0].trim()
                        val industry = c[1].trim()
                        // The index file says "Financial Services" for banks too; banks matter separately for macro exposure.
                        val sector =
                            if (industry.contains("Financial", true) &&
                                name.contains("Bank", true)
                            ) {
                                "BANK"
                            } else {
                                Sectors.bucket(industry)
                            }
                        UniverseRow(c[2].trim(), name, industry, sector)
                    }
                }.toMutableList()
        extra.filter { e -> rows.none { it.symbol == e } }.forEach { rows += UniverseRow(it, it, "", "OTHER") }
        return rows
    }

    // ───────────── prices ─────────────

    private val prices by lazy { PriceLoader(cache, ::log) }

    /** Split/bonus-adjusted daily closes for [symbols] and index closes, from cached NSE archives ([PriceLoader]). */
    fun loadPrices(
        symbols: Set<String>,
        from: LocalDate,
        to: LocalDate,
    ): PriceTable = prices.load(symbols, from, to)

    // ───────────── per-symbol filings ─────────────

    private fun obj(e: JsonElement?) = e as? JsonObject

    private fun JsonObject.s(k: String) =
        when (val v = this[k]) {
            null, is JsonNull -> {
                null
            }

            is JsonPrimitive -> {
                v.content.trim().takeIf {
                    it.isNotEmpty() &&
                        it != "-" &&
                        it != "null"
                }
            }

            else -> {
                v.toString()
            }
        }

    private fun JsonObject.d(k: String) = s(k)?.replace(",", "")?.toDoubleOrNull()

    private fun rows(b: ByteArray?): List<JsonObject> {
        if (b == null) return emptyList()
        val el = runCatching { json.parseToJsonElement(b.toString(Charsets.UTF_8)) }.getOrNull() ?: return emptyList()
        return when (el) {
            is JsonArray -> el.mapNotNull(::obj)
            is JsonObject -> (el["data"] as? JsonArray)?.mapNotNull(::obj).orEmpty()
            else -> emptyList()
        }
    }

    fun quarters(
        symbol: String,
        since: LocalDate,
    ): List<DatedQuarter> {
        val enc = URLEncoder.encode(symbol, "UTF-8")
        val integrated =
            rows(
                Net.nseApi(
                    File(cache, "nse/$symbol/integrated.json"),
                    "integrated-filing-results?index=equities&symbol=$enc&type=${URLEncoder.encode(
                        "Integrated Filing- Financials",
                        "UTF-8",
                    )}",
                ),
            ).mapNotNull { r ->
                Triple(
                    r.s("xbrl")?.takeIf { it.endsWith(".xml") } ?: return@mapNotNull null,
                    r.s("consolidated").equals("Consolidated", true),
                    Dates.parseDateTime(r.s("broadcast_Date")) ?: return@mapNotNull null,
                ) to
                    Dates.parseDate(r.s("qe_Date"))
            }
        val legacy =
            rows(
                Net.nseApi(
                    File(cache, "nse/$symbol/legacy.json"),
                    "corporates-financial-results?index=equities&symbol=$enc&period=Quarterly",
                ),
            ).mapNotNull { r ->
                Triple(
                    r.s("xbrl")?.takeIf { it.endsWith(".xml") } ?: return@mapNotNull null,
                    r.s("consolidated").equals("Consolidated", true),
                    Dates.parseDateTime(r.s("broadCastDate")) ?: return@mapNotNull null,
                ) to
                    Dates.parseDate(r.s("toDate"))
            }
        val all = (integrated + legacy).filter { (_, end) -> end != null && !end.isBefore(since) }
        val basis = if (all.any { it.first.second }) all.filter { it.first.second } else all
        // One filing per quarter: the FIRST broadcast is what the market saw first (point-in-time).
        val chosen = basis.groupBy { it.second }.values.map { fs -> fs.minBy { it.first.third } }
        return chosen.mapNotNull { (t, _) ->
            val (url, cons, at) = t
            val b =
                Net.cached(File(cache, "xbrl/$symbol/" + url.substringAfterLast('/')), url, mapOf("Referer" to "https://www.nseindia.com/"))
                    ?: return@mapNotNull null
            val f = runCatching { XbrlParser.parse(b.toString(Charsets.UTF_8)) }.getOrNull() ?: return@mapNotNull null
            DatedQuarter(f.copy(consolidated = cons), at)
        }
    }

    fun insider(
        symbol: String,
        from: LocalDate,
        to: LocalDate,
    ): List<DatedInsider> {
        val enc = URLEncoder.encode(symbol, "UTF-8")
        val out = mutableListOf<DatedInsider>()
        var y = from.year
        while (y <= to.year) {
            val a = maxOf(from, LocalDate.of(y, 1, 1))
            val b = minOf(to, LocalDate.of(y, 12, 31))
            rows(
                Net.nseApi(
                    File(cache, "nse/$symbol/pit-$y.json"),
                    "corporates-pit?index=equities&symbol=$enc&from_date=${a.format(Dates.nseQuery)}&to_date=${b.format(Dates.nseQuery)}",
                ),
            ).forEach { r ->
                val tradeAt = Dates.parseDateTime(r.s("acqtoDt")) ?: return@forEach
                // Without a disclosure date, the trade date would be look-ahead: SEBI allows two trading days to
                // disclose, so assume a week (TOOLS-04).
                val pub = Dates.parseDateTime(r.s("date")) ?: (tradeAt + INSIDER_DISCLOSURE_LAG_MS)
                var buy = r.d("buyValue") ?: 0.0
                var sell = r.d("sellValue") ?: 0.0
                if (buy == 0.0 && sell == 0.0) {
                    val v = r.d("secVal") ?: 0.0
                    when (r.s("tdpTransactionType")?.lowercase()) {
                        "buy" -> buy = v
                        "sell" -> sell = v
                    }
                    if (buy == 0.0 && sell == 0.0) {
                        val bf = r.d("befAcqSharesNo")
                        val af = r.d("afterAcqSharesNo")
                        if (bf != null && af != null) {
                            if (af > bf) {
                                buy = v
                            } else if (af < bf) {
                                sell = v
                            }
                        }
                    }
                }
                out +=
                    DatedInsider(
                        InsiderTrade(
                            tradeAt,
                            r.s("acqName").orEmpty(),
                            r.s("personCategory").orEmpty(),
                            r.s("acqMode").orEmpty(),
                            r.s("secType").orEmpty(),
                            buy,
                            sell,
                        ),
                        pub,
                    )
            }
            y++
        }
        return out
    }

    fun ownership(symbol: String): List<DatedOwnership> {
        val enc = URLEncoder.encode(symbol, "UTF-8")
        return rows(
            Net.nseApi(File(cache, "nse/$symbol/shareholding.json"), "corporate-share-holdings-master?index=equities&symbol=$enc"),
        ).mapNotNull { r ->
            val date = Dates.parseDate(r.s("date")) ?: return@mapNotNull null
            val pub =
                Dates.parseDateTime(r.s("broadcastDate")) ?: date
                    .plusDays(21)
                    .atStartOfDay(ist)
                    .toInstant()
                    .toEpochMilli()
            DatedOwnership(OwnershipPoint(date, r.d("pr_and_prgrp"), null), pub)
        }
    }

    /** Downloads everything needed (idempotent; safe to interrupt and re-run). */
    fun downloadAll(
        universe: List<UniverseRow>,
        from: LocalDate,
        to: LocalDate,
    ) {
        log("Universe: ${universe.size} stocks")
        loadPrices(universe.map { it.symbol }.toSet(), from.minusDays(400), to)
        universe.forEachIndexed { i, u ->
            log("[${i + 1}/${universe.size}] ${u.symbol}: results, insiders, shareholding")
            runCatching { quarters(u.symbol, from.minusYears(2)) }.onFailure { log("  quarters failed: ${it.message}") }
            runCatching { insider(u.symbol, from.minusDays(200), to) }.onFailure { log("  insider failed: ${it.message}") }
            runCatching { ownership(u.symbol) }.onFailure { log("  ownership failed: ${it.message}") }
        }
        log("Download complete")
    }
}
