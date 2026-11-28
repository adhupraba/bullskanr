package dev.bullskanr.data.sources.nse

import dev.bullskanr.data.net.Http
import dev.bullskanr.data.net.HttpStatusException
import dev.bullskanr.domain.Dates
import dev.bullskanr.domain.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.time.LocalDate
import java.util.zip.ZipInputStream

/**
 * Public NSE endpoints (verified Nov 2026). NSE sits behind bot protection: we use a browser UA,
 * a Referer, warm the cookie jar on the home page, and follow its redirect to nseindia.in.
 * Calls are spaced out to stay polite.
 */
class NseClient private constructor(
    private val minGapMs: Long,
    private val retryBaseMs: Long,
    private val httpGet: suspend (String, Map<String, String>) -> String,
    private val httpGetBytes: suspend (String, Map<String, String>) -> ByteArray,
    @Suppress("UNUSED_PARAMETER") marker: Unit,
) {
    constructor(minGapMs: Long = DEFAULT_MIN_GAP_MS) : this(
        minGapMs = minGapMs,
        retryBaseMs = DEFAULT_RETRY_BASE_MS,
        httpGet = { url, headers -> Http.getString(url, headers) },
        httpGetBytes = { url, headers -> Http.getBytes(url, headers) },
        marker = Unit,
    )

    internal constructor(
        minGapMs: Long = DEFAULT_MIN_GAP_MS,
        retryBaseMs: Long = DEFAULT_RETRY_BASE_MS,
        httpGet: suspend (String, Map<String, String>) -> String,
        httpGetBytes: suspend (String, Map<String, String>) -> ByteArray = { url, headers ->
            Http.getBytes(url, headers)
        },
    ) : this(minGapMs, retryBaseMs, httpGet, httpGetBytes, Unit)

    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    @Volatile private var warmed = false

    @Volatile private var lastCall = 0L

    @Volatile private var consecutiveFailures = 0

    private val apiHeaders =
        mapOf(
            "Referer" to "https://www.nseindia.com/",
            "Accept" to "application/json, text/plain, */*",
            "Accept-Language" to "en-IN,en;q=0.9",
        )

    private suspend fun pace() {
        if (minGapMs <= 0L) {
            lastCall = System.currentTimeMillis()
            return
        }
        val wait = lastCall + minGapMs - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastCall = System.currentTimeMillis()
    }

    private suspend fun warmUp() {
        if (warmed) return
        runCatchingCancellable { httpGet("https://www.nseindia.com/", mapOf("Accept" to "text/html")) }
        warmed = true // even a 403 usually sets the cookies NSE wants
    }

    private suspend fun api(path: String): JsonElement {
        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            throw IOException("NSE circuit open after $MAX_CONSECUTIVE_FAILURES failures")
        }
        warmUp()
        var lastError: Exception? = null
        for (attempt in 0 until MAX_ATTEMPTS) {
            pace()
            try {
                val el = json.parseToJsonElement(httpGet("https://www.nseindia.com/api/$path", apiHeaders))
                consecutiveFailures = 0
                return el
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpStatusException) {
                lastError = e
                if (e.code in CLIENT_ERROR_MIN..CLIENT_ERROR_MAX && e.code !in RETRYABLE_4XX) {
                    throw e
                }
                if (e.code == HTTP_UNAUTHORIZED || e.code == HTTP_FORBIDDEN) {
                    warmed = false
                    if (attempt < MAX_ATTEMPTS - 1) warmUp()
                }
            } catch (e: Exception) {
                lastError = e
            }
            if (attempt < MAX_ATTEMPTS - 1) {
                delay(retryBaseMs * (attempt + 1))
            }
        }
        consecutiveFailures++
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
        return httpGet(url, mapOf("Referer" to "https://www.nseindia.com/"))
    }

    /** All listed equities: symbol, name, series, ISIN. */
    suspend fun symbolMaster(): List<SymbolRow> {
        pace()
        val csv = httpGet("https://nsearchives.nseindia.com/content/equities/EQUITY_L.csv", emptyMap())
        return csv
            .lineSequence()
            .drop(1)
            .mapNotNull { line ->
                val c = splitCsv(line)
                if (c.size < 7 || c[0].isBlank()) null else SymbolRow(c[0].trim(), c[1].trim(), c[2].trim(), c[6].trim())
            }.toList()
    }

    /**
     * End-of-day prices for every NSE equity on [date] (UDiFF bhavcopy), or null only on HTTP 404
     * (no trading). Non-404 errors and malformed/empty archives throw so callers do not mark the date as a holiday.
     */
    suspend fun bhavcopy(date: LocalDate): Map<String, BhavRow>? {
        val url =
            "https://nsearchives.nseindia.com/content/cm/BhavCopy_NSE_CM_0_0_0_%04d%02d%02d_F_0000.csv.zip"
                .format(date.year, date.monthValue, date.dayOfMonth)
        pace()
        val bytes =
            try {
                httpGetBytes(url, emptyMap())
            } catch (e: HttpStatusException) {
                if (e.code == HTTP_NOT_FOUND) return null else throw e
            }
        return bhavcopyFromBytes(bytes, date)
    }

    /**
     * Closing values of all NSE indices (incl. India VIX, sector indices with P/E) on [date]; null only on HTTP 404.
     * Non-404 errors and malformed/empty bodies (e.g. HTML challenge pages) throw [IOException].
     */
    suspend fun indexCloses(date: LocalDate): List<IndexRow>? {
        val url =
            "https://nsearchives.nseindia.com/content/indices/ind_close_all_%02d%02d%04d.csv"
                .format(date.dayOfMonth, date.monthValue, date.year)
        pace()
        val csv =
            try {
                httpGet(url, emptyMap())
            } catch (e: HttpStatusException) {
                if (e.code == HTTP_NOT_FOUND) return null else throw e
            }
        return indexClosesFromCsv(csv, date)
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

    private class ZipBombException(
        message: String,
    ) : IOException(message)

    companion object {
        private const val DEFAULT_MIN_GAP_MS = 700L
        private const val DEFAULT_RETRY_BASE_MS = 1500L
        private const val MAX_ATTEMPTS = 3
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val CLIENT_ERROR_MIN = 400
        private const val CLIENT_ERROR_MAX = 499
        private val RETRYABLE_4XX = setOf(HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_TOO_MANY_REQUESTS)
        private const val ZIP_CHUNK_SIZE = 8192

        const val MAX_CONSECUTIVE_FAILURES = 5
        const val MAX_BHAVCOPY_UNCOMPRESSED_BYTES = 64L * 1024 * 1024

        /**
         * Decodes a downloaded bhavcopy ZIP archive for [date].
         *
         * Throws [IOException] when the archive has no file entry, exceeds [maxUncompressedBytes]
         * (zip-bomb guard), fails ZIP decoding (`ZipException` or truncated stream), or yields no
         * equity rows (e.g. an HTTP 200 HTML challenge page or renamed columns).
         */
        internal fun bhavcopyFromBytes(
            bytes: ByteArray,
            date: LocalDate,
            maxUncompressedBytes: Long = MAX_BHAVCOPY_UNCOMPRESSED_BYTES,
        ): Map<String, BhavRow> {
            val csv =
                try {
                    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                        var entry = zip.nextEntry
                        while (entry != null && entry.isDirectory) {
                            entry = zip.nextEntry
                        }
                        if (entry == null) {
                            null
                        } else {
                            if (entry.size > maxUncompressedBytes) {
                                throw ZipBombException(
                                    "Bhavcopy uncompressed size exceeded $maxUncompressedBytes bytes for $date",
                                )
                            }
                            readZipEntryBounded(zip, maxUncompressedBytes, date).toString(Charsets.UTF_8)
                        }
                    }
                } catch (e: ZipBombException) {
                    throw e
                } catch (e: IOException) {
                    throw IOException("Invalid or empty bhavcopy archive for $date", e)
                } ?: throw IOException("Invalid or empty bhavcopy archive for $date")
            return parseBhavcopy(csv).ifEmpty {
                throw IOException("Invalid or empty bhavcopy archive for $date")
            }
        }

        private fun readZipEntryBounded(
            zip: ZipInputStream,
            maxUncompressedBytes: Long,
            date: LocalDate,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(ZIP_CHUNK_SIZE)
            var total = 0L
            while (true) {
                val n = zip.read(buf)
                if (n < 0) break
                total += n
                if (total > maxUncompressedBytes) {
                    throw ZipBombException("Bhavcopy uncompressed size exceeded $maxUncompressedBytes bytes for $date")
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        /**
         * Parses an index-close CSV for [date], throwing [IOException] when empty or unparseable
         * (for example an HTTP 200 HTML challenge page or changed column layout).
         */
        internal fun indexClosesFromCsv(
            csv: String,
            date: LocalDate,
        ): List<IndexRow> =
            parseIndexCloses(csv).ifEmpty {
                throw IOException("Invalid or empty index closes for $date")
            }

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
