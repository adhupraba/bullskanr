package dev.bullskanr.tools

import java.io.ByteArrayInputStream
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TreeMap
import java.util.zip.ZipInputStream
import kotlin.math.abs

/** Split/bonus-adjusted closes per symbol, plus index closes. */
class PriceTable(
    val closes: Map<String, TreeMap<LocalDate, Double>>,
    val indices: Map<String, TreeMap<LocalDate, Double>>,
) {
    val tradingDays: List<LocalDate> =
        closes.values
            .flatMap { it.keys }
            .toSortedSet()
            .toList()

    fun close(
        symbol: String,
        d: LocalDate,
    ) = closes[symbol]?.get(d)
}

/**
 * Daily closes from NSE's bhavcopy archives and index closes, cached in data/cache, back-adjusted for splits and
 * bonuses. Split out of [History] (MISC-01).
 */
internal class PriceLoader(
    private val cache: File,
    private val log: (String) -> Unit,
) {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val mon = DateTimeFormatter.ofPattern("MMM", Locale.US)

    /**
     * A day old enough that a missing file means no trading. A newer one may simply not be published yet, so its 404
     * is not cached: otherwise the missing day stays missing for ever and reads as a split later (TOOLS-03).
     */
    private fun isFinal(d: LocalDate) = d.isBefore(LocalDate.now(ist).minusDays(RECENT_DAYS))

    private fun weekdays(
        from: LocalDate,
        to: LocalDate,
    ) = generateSequence(from) { it.plusDays(1) }
        .takeWhile { !it.isAfter(to) }
        .filter { it.dayOfWeek != DayOfWeek.SATURDAY && it.dayOfWeek != DayOfWeek.SUNDAY }
        .toList()

    private fun unzip(b: ByteArray): String =
        ZipInputStream(ByteArrayInputStream(b)).use { z ->
            z.nextEntry
            z.readBytes().toString(Charsets.UTF_8)
        }

    /** symbol → (close, prevClose) for EQ series on day d, from either bhavcopy format. */
    private fun bhav(d: LocalDate): Map<String, Pair<Double, Double?>>? {
        val udiff = !d.isBefore(LocalDate.of(2024, 7, 8))
        if (udiff) {
            val b =
                Net.cached(
                    File(cache, "bhav/new/$d.zip"),
                    "https://nsearchives.nseindia.com/content/cm/BhavCopy_NSE_CM_0_0_0_%04d%02d%02d_F_0000.csv.zip".format(
                        d.year,
                        d.monthValue,
                        d.dayOfMonth,
                    ),
                    finalMissing = isFinal(d),
                )
            if (b != null) {
                val lines = unzip(b).lines()
                val h = lines.first().split(',')
                val iS = h.indexOf("TckrSymb")
                val iSer = h.indexOf("SctySrs")
                val iC = h.indexOf("ClsPric")
                val iP = h.indexOf("PrvsClsgPric")
                return lines
                    .drop(1)
                    .mapNotNull { l ->
                        val c = l.split(',')
                        if (c.size > iC &&
                            c[iSer] == "EQ"
                        ) {
                            c[iS] to (c[iC].toDouble() to c[iP].toDoubleOrNull())
                        } else {
                            null
                        }
                    }.toMap()
            }
        }
        val m = d.format(mon).uppercase()
        val b =
            Net.cached(
                File(cache, "bhav/old/$d.zip"),
                "https://nsearchives.nseindia.com/content/historical/EQUITIES/${d.year}/$m/cm%02d$m${d.year}bhav.csv.zip".format(
                    d.dayOfMonth,
                ),
                finalMissing = isFinal(d),
            )
                ?: return null
        val lines = unzip(b).lines()
        val h = lines.first().split(',').map { it.trim() }
        val iS = h.indexOf("SYMBOL")
        val iSer = h.indexOf("SERIES")
        val iC = h.indexOf("CLOSE")
        val iP = h.indexOf("PREVCLOSE")
        return lines
            .drop(1)
            .mapNotNull { l ->
                val c = l.split(',')
                if (c.size > iP &&
                    c[iSer].trim() == "EQ"
                ) {
                    c[iS].trim() to (c[iC].toDouble() to c[iP].toDoubleOrNull())
                } else {
                    null
                }
            }.toMap()
    }

    private fun indexDay(d: LocalDate): Map<String, Double>? {
        val b =
            Net.cached(
                File(cache, "indices/$d.csv"),
                "https://nsearchives.nseindia.com/content/indices/ind_close_all_%02d%02d%04d.csv".format(
                    d.dayOfMonth,
                    d.monthValue,
                    d.year,
                ),
                finalMissing = isFinal(d),
            )
                ?: return null
        return b
            .toString(Charsets.UTF_8)
            .lineSequence()
            .drop(1)
            .mapNotNull { l ->
                val c = l.split(',')
                if (c.size < 6) null else c[5].trim().toDoubleOrNull()?.let { c[0].trim().uppercase() to it }
            }.toMap()
    }

    fun load(
        symbols: Set<String>,
        from: LocalDate,
        to: LocalDate,
    ): PriceTable {
        val raw = HashMap<String, TreeMap<LocalDate, Pair<Double, Double?>>>()
        // Weekdays with no file, confirmed (old enough that NSE has published everything): market holidays.
        val holidays = HashSet<LocalDate>()
        val idx = HashMap<String, TreeMap<LocalDate, Double>>()
        val days = weekdays(from, to)
        days.forEachIndexed { i, d ->
            if (i % 50 == 0) log("prices ${i + 1}/${days.size} ($d)")
            // A recent day's file may not be out yet, or the archive may be unreachable: skip it this time.
            val day = runCatching { bhav(d) }.getOrElse { if (isFinal(d)) throw it else null }
            if (day == null && isFinal(d)) holidays += d
            day?.forEach { (s, v) -> if (s in symbols) raw.getOrPut(s) { TreeMap() }[d] = v }
            runCatching { indexDay(d) }.getOrElse { if (isFinal(d)) throw it else null }?.forEach { (n, v) ->
                if (n in
                    setOf("NIFTY 50", "INDIA VIX", "NIFTY 200")
                ) {
                    idx.getOrPut(n) { TreeMap() }[d] = v
                }
            }
        }
        // Back-adjust for splits/bonuses: NSE's previous close on an ex-date is already adjusted.
        val adjusted =
            raw.mapValues { (_, series) ->
                val entries = series.entries.toList()
                val factors = splitFactors(entries.map { it.key to it.value }, holidays)
                val out = TreeMap<LocalDate, Double>()
                var cum = 1.0
                for (k in entries.indices.reversed()) {
                    out[entries[k].key] = entries[k].value.first * cum
                    cum *= factors[k]
                }
                out
            }
        return PriceTable(adjusted, idx)
    }

    internal companion object {
        const val RECENT_DAYS = 7L

        /** A one-day drop of NSE's adjusted previous close below ours by more than this is a split or bonus. */
        private const val SPLIT_MIN_MOVE = 0.03
        private const val SPLIT_MIN_RATIO = 0.05

        /**
         * Back-adjustment factor per day of [series] (date → close, NSE's previous close). NSE's previous close on an
         * ex-date is already adjusted, so a lower one than our last close marks a split. That only holds when our last
         * close is the stock's own previous trading day: with a trading day missing in between (no file, or the stock
         * didn't trade), the ratio is that day's move, so it is skipped (TOOLS-03).
         */
        fun splitFactors(
            series: List<Pair<LocalDate, Pair<Double, Double?>>>,
            holidays: Set<LocalDate>,
        ): DoubleArray {
            val factors = DoubleArray(series.size) { 1.0 }
            for (k in 1 until series.size) {
                val prevClose = series[k].second.second ?: continue
                if (!consecutive(series[k - 1].first, series[k].first, holidays)) continue
                val f = prevClose / series[k - 1].second.first
                if (abs(f - 1) > SPLIT_MIN_MOVE && f > SPLIT_MIN_RATIO && f < 1.0) factors[k] = f
            }
            return factors
        }

        /** True when every weekday strictly between [a] and [b] is a known holiday: [b] is the next session after [a]. */
        fun consecutive(
            a: LocalDate,
            b: LocalDate,
            holidays: Set<LocalDate>,
        ): Boolean =
            generateSequence(a.plusDays(1)) { it.plusDays(1) }
                .takeWhile { it.isBefore(b) }
                .filter { it.dayOfWeek != DayOfWeek.SATURDAY && it.dayOfWeek != DayOfWeek.SUNDAY }
                .all { it in holidays }
    }
}
