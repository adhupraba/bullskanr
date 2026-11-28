package dev.bullskanr.data.sources.nse

import dev.bullskanr.data.net.Http
import dev.bullskanr.data.net.HttpStatusException
import dev.bullskanr.domain.Dates
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.time.LocalDate
import java.util.zip.ZipInputStream

/**
 * Public NSE endpoints (verified Nov 2026). NSE sits behind bot protection: we use a browser UA,
 * a Referer, warm the cookie jar on the home page, and follow its redirect to nseindia.in.
 * Calls are spaced out to stay polite.
 */
class NseClient(
    private val minGapMs: Long = 700,
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
    private var warmed = false
    private var lastCall = 0L

    private val apiHeaders =
        mapOf(
            "Referer" to "https://www.nseindia.com/",
            "Accept" to "application/json, text/plain, */*",
            "Accept-Language" to "en-IN,en;q=0.9",
        )

    private suspend fun pace() {
        val wait = lastCall + minGapMs - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastCall = System.currentTimeMillis()
    }

    private suspend fun warmUp() {
        if (warmed) return
        runCatching { Http.getString("https://www.nseindia.com/", mapOf("Accept" to "text/html")) }
        warmed = true // even a 403 usually sets the cookies NSE wants
    }

    private suspend fun api(path: String): JsonElement {
        warmUp()
        var lastError: Exception? = null
        repeat(3) { attempt ->
            pace()
            try {
                return json.parseToJsonElement(Http.getString("https://www.nseindia.com/api/$path", apiHeaders))
            } catch (e: HttpStatusException) {
                lastError = e
                if (e.code == 401 || e.code == 403) {
                    warmed = false
                    warmUp()
                }
            } catch (e: Exception) {
                lastError = e
            }
            delay(1500L * (attempt + 1))
        }
        throw lastError ?: IllegalStateException("NSE call failed: $path")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun rows(el: JsonElement): List<JsonObject> =
        when (el) {
            is JsonArray -> el.filterIsInstance<JsonObject>()
            is JsonObject -> (el["data"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
            else -> emptyList()
        }

    suspend fun announcements(
        symbol: String,
        from: LocalDate,
        to: LocalDate,
    ): List<JsonObject> =
        rows(
            api(
                "corporate-announcements?index=equities&symbol=${enc(
                    symbol,
                )}&from_date=${from.format(Dates.nseQuery)}&to_date=${to.format(Dates.nseQuery)}",
            ),
        )

    suspend fun insiderTrades(symbol: String): List<JsonObject> = rows(api("corporates-pit?index=equities&symbol=${enc(symbol)}"))

    suspend fun shareholding(symbol: String): List<JsonObject> =
        rows(api("corporate-share-holdings-master?index=equities&symbol=${enc(symbol)}"))

    suspend fun pledge(symbol: String): List<JsonObject> = rows(api("corporate-pledgedata?index=equities&symbol=${enc(symbol)}"))

    /** 2025+ results ("Integrated Filing - Financials"). */
    suspend fun integratedFinancials(symbol: String): List<JsonObject> =
        rows(api("integrated-filing-results?index=equities&symbol=${enc(symbol)}&type=${enc("Integrated Filing- Financials")}"))

    /** Results filed before the integrated format (≤ Dec 2024). */
    suspend fun legacyResults(symbol: String): List<JsonObject> =
        rows(api("corporates-financial-results?index=equities&symbol=${enc(symbol)}&period=Quarterly"))

    suspend fun fetchText(url: String): String {
        pace()
        return Http.getString(url, mapOf("Referer" to "https://www.nseindia.com/"))
    }

    /** All listed equities: symbol, name, series, ISIN. */
    suspend fun symbolMaster(): List<SymbolRow> {
        val csv = Http.getString("https://nsearchives.nseindia.com/content/equities/EQUITY_L.csv")
        return csv
            .lineSequence()
            .drop(1)
            .mapNotNull { line ->
                val c = splitCsv(line)
                if (c.size < 7 || c[0].isBlank()) null else SymbolRow(c[0].trim(), c[1].trim(), c[2].trim(), c[6].trim())
            }.toList()
    }

    /** End-of-day prices for every NSE equity on [date] (UDiFF bhavcopy), or null if there was no trading. */
    suspend fun bhavcopy(date: LocalDate): Map<String, BhavRow>? {
        val url =
            "https://nsearchives.nseindia.com/content/cm/BhavCopy_NSE_CM_0_0_0_%04d%02d%02d_F_0000.csv.zip"
                .format(date.year, date.monthValue, date.dayOfMonth)
        val bytes =
            try {
                Http.getBytes(url)
            } catch (e: HttpStatusException) {
                if (e.code == 404) return null else throw e
            }
        val csv =
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                zip.nextEntry ?: return null
                zip.readBytes().toString(Charsets.UTF_8)
            }
        return parseBhavcopy(csv).takeIf { it.isNotEmpty() }
    }

    /** Closing values of all NSE indices (incl. India VIX, sector indices with P/E) on [date]; null if none. */
    suspend fun indexCloses(date: LocalDate): List<IndexRow>? {
        val url =
            "https://nsearchives.nseindia.com/content/indices/ind_close_all_%02d%02d%04d.csv"
                .format(date.dayOfMonth, date.monthValue, date.year)
        val csv =
            try {
                Http.getString(url)
            } catch (e: HttpStatusException) {
                if (e.code == 404) return null else throw e
            }
        return parseIndexCloses(csv).takeIf { it.isNotEmpty() }
    }

    /** Live snapshot of all indices (during/after market hours). */
    suspend fun allIndices(): List<IndexRow> =
        rows(api("allIndices")).mapNotNull { r ->
            val name = r.s("index") ?: return@mapNotNull null
            val last = r.d("last") ?: return@mapNotNull null
            IndexRow(name.uppercase(), last, r.d("pe"))
        }

    /** Latest day's FII/FPI and DII net flows (₹ crore). */
    suspend fun fiiDii(): List<FlowRow> =
        rows(api("fiidiiTradeReact")).mapNotNull { r ->
            val date = Dates.parseDate(r.s("date")) ?: return@mapNotNull null
            val cat = r.s("category") ?: return@mapNotNull null
            val net = r.d("netValue") ?: return@mapNotNull null
            FlowRow(date, if (cat.startsWith("FII", ignoreCase = true)) "FII" else cat.uppercase(), net)
        }

    data class IndexRow(
        val name: String,
        val close: Double,
        val pe: Double?,
    )

    data class FlowRow(
        val date: LocalDate,
        val category: String,
        val netCrore: Double,
    )

    data class SymbolRow(
        val symbol: String,
        val name: String,
        val series: String,
        val isin: String,
    )

    data class BhavRow(
        val date: String,
        val close: Double,
        val prevClose: Double?,
    )

    companion object {
        fun parseBhavcopy(csv: String): Map<String, BhavRow> {
            val lines = csv.lineSequence().iterator()
            if (!lines.hasNext()) return emptyMap()
            val header = splitCsv(lines.next())

            fun idx(n: String) = header.indexOf(n)
            val iSym = idx("TckrSymb")
            val iSer = idx("SctySrs")
            val iClose = idx("ClsPric")
            val iPrev = idx("PrvsClsgPric")
            val iDate = idx("TradDt")
            if (iSym < 0 || iClose < 0) return emptyMap()
            val out = HashMap<String, BhavRow>()
            for (line in lines) {
                val c = splitCsv(line)
                if (c.size <= iClose) continue
                val series = c.getOrNull(iSer).orEmpty()
                if (series !in setOf("EQ", "BE", "BZ", "SM", "ST")) continue
                val close = c[iClose].toDoubleOrNull() ?: continue
                val sym = c[iSym]
                if (series != "EQ" && out.containsKey(sym)) continue
                out[sym] = BhavRow(c.getOrNull(iDate).orEmpty(), close, c.getOrNull(iPrev)?.toDoubleOrNull())
            }
            return out
        }

        fun parseIndexCloses(csv: String): List<IndexRow> =
            csv
                .lineSequence()
                .drop(1)
                .mapNotNull { line ->
                    val c = splitCsv(line)
                    if (c.size < 6) return@mapNotNull null
                    val close = c[5].trim().toDoubleOrNull() ?: return@mapNotNull null
                    IndexRow(c[0].trim().uppercase(), close, c.getOrNull(10)?.trim()?.toDoubleOrNull())
                }.distinctBy { it.name }
                .toList()

        /** Simple CSV split with quote support. */
        fun splitCsv(line: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var q = false
            for (ch in line) {
                when {
                    ch == '"' -> {
                        q = !q
                    }

                    ch == ',' && !q -> {
                        out += sb.toString()
                        sb.setLength(0)
                    }

                    else -> {
                        sb.append(ch)
                    }
                }
            }
            out += sb.toString()
            return out
        }
    }
}

/** Lenient field access: NSE mixes strings, numbers and nulls, often padded with spaces. */
fun JsonObject.s(key: String): String? =
    when (val v = this[key]) {
        null, is JsonNull -> null
        is JsonPrimitive -> v.content.trim().takeIf { it.isNotEmpty() && it != "-" && it != "null" }
        else -> v.toString()
    }

fun JsonObject.d(key: String): Double? = s(key)?.replace(",", "")?.toDoubleOrNull()
