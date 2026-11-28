package dev.bullskanr.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One quarter's headline numbers from an NSE/SEBI financial-results XBRL filing. Amounts in ₹. */
data class QuarterFacts(
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val consolidated: Boolean?,
    val revenue: Double?,
    val profit: Double?,
    val eps: Double?,
)

/**
 * Minimal XBRL instance parser for Ind-AS results filed on NSE (both the pre-2025 results
 * and the 2025+ "Integrated Filing - Financials" XML). Regex-based so it runs on the JVM in tests.
 *
 * Picks the context whose period is ~one quarter and ends on the latest end date, so it works
 * whether the filer names contexts "OneD" (NSE utility) or something else.
 */
object XbrlParser {
    private val contextRe =
        Regex(
            """<(?:[\w-]+:)?context\b[^>]*\bid="([^"]+)"[^>]*>(.*?)</(?:[\w-]+:)?context>""",
            RegexOption.DOT_MATCHES_ALL,
        )
    private val startRe = Regex("""<(?:[\w-]+:)?startDate>\s*([0-9-]+)\s*<""")
    private val endRe = Regex("""<(?:[\w-]+:)?endDate>\s*([0-9-]+)\s*<""")
    private val segmentRe = Regex("""<(?:[\w-]+:)?(?:segment|scenario)\b""")
    private val factRe = Regex("""<([\w-]+):(\w+)\b([^>]*?)>([^<]*)</\1:\2>""")
    private val ctxAttrRe = Regex("""\bcontextRef="([^"]+)"""")

    // First match wins. Banks/NBFCs use different line items.
    private val revenueTags =
        listOf(
            "RevenueFromOperations",
            "TotalRevenueFromOperations",
            "InterestEarned",
            "TotalIncome",
            "Income",
        )
    private val profitTags =
        listOf(
            "ProfitLossForPeriod",
            "ProfitLossForThePeriod",
            "NetProfitLossForThePeriod",
            "ProfitLossForPeriodFromContinuingOperations",
            "ProfitLossFromOrdinaryActivitiesAfterTax",
        )
    private val epsTags =
        listOf(
            "BasicEarningsLossPerShareFromContinuingAndDiscontinuedOperations",
            "BasicEarningsLossPerShareFromContinuingOperations",
            "BasicEarningsPerShareAfterExtraordinaryItems",
            "BasicEarningsLossPerShare",
        )

    private data class Ctx(
        val id: String,
        val start: LocalDate,
        val end: LocalDate,
        val dimensional: Boolean,
    )

    fun parse(xml: String): QuarterFacts? {
        val contexts =
            contextRe
                .findAll(xml)
                .mapNotNull { m ->
                    val body = m.groupValues[2]
                    val start =
                        startRe
                            .find(body)
                            ?.groupValues
                            ?.get(1)
                            ?.let(::date) ?: return@mapNotNull null
                    val end =
                        endRe
                            .find(body)
                            ?.groupValues
                            ?.get(1)
                            ?.let(::date) ?: return@mapNotNull null
                    Ctx(m.groupValues[1], start, end, segmentRe.containsMatchIn(body))
                }.toList()
        val quarterCtx =
            contexts
                .filter { !it.dimensional && ChronoUnit.DAYS.between(it.start, it.end) in 80..100 }
                .maxByOrNull { it.end } ?: return null

        // name -> value, only for the quarter context
        val facts = HashMap<String, String>()
        var nature: String? = null
        for (m in factRe.findAll(xml)) {
            val name = m.groupValues[2]
            val ctx = ctxAttrRe.find(m.groupValues[3])?.groupValues?.get(1) ?: continue
            val value = m.groupValues[4].trim()
            if (name == "NatureOfReportStandaloneConsolidated" && nature == null) nature = value
            if (ctx == quarterCtx.id && value.isNotEmpty()) facts.putIfAbsent(name, value)
        }

        fun first(tags: List<String>) = tags.firstNotNullOfOrNull { facts[it]?.toDoubleOrNull() }
        return QuarterFacts(
            periodStart = quarterCtx.start,
            periodEnd = quarterCtx.end,
            consolidated = nature?.let { it.equals("Consolidated", ignoreCase = true) },
            revenue = first(revenueTags),
            profit = first(profitTags),
            eps = first(epsTags),
        )
    }

    private fun date(s: String) = runCatching { LocalDate.parse(s.trim()) }.getOrNull()
}
