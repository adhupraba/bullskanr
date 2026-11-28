package dev.bullskanr.pipeline

import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.FetchedFilingEntity
import dev.bullskanr.data.db.FinancialEntity
import dev.bullskanr.data.db.InsiderTradeEntity
import dev.bullskanr.data.db.OwnershipEntity
import dev.bullskanr.data.sources.nse.NseClient
import dev.bullskanr.data.sources.nse.d
import dev.bullskanr.data.sources.nse.s
import dev.bullskanr.domain.Dates
import dev.bullskanr.domain.XbrlParser
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

/** Per-company NSE data besides news: insider trades, promoter holding and pledges, and quarterly results (XBRL). */
class CompanyFilings(
    private val db: AppDatabase,
    private val nse: NseClient,
    private val log: RunLog,
) {
    /** SEBI insider-trading disclosures (buys and sells by promoters, directors, employees). */
    suspend fun refreshInsiderTrades(symbol: String) = storeInsider(symbol, nse.insiderTrades(symbol))

    /** Promoter holding for the last 8 quarters, plus pledged shares. */
    suspend fun refreshOwnership(symbol: String) = storeOwnership(symbol)

    /** Quarterly results; returns how many new quarters were stored. */
    suspend fun refreshResults(symbol: String): Int = storeFinancials(symbol)

    private suspend fun storeInsider(
        symbol: String,
        rows: List<JsonObject>,
    ) {
        val out =
            rows.mapNotNull { r ->
                val date = Dates.parseDateTime(r.s("acqtoDt")) ?: Dates.parseDateTime(r.s("date")) ?: return@mapNotNull null
                var buy = r.d("buyValue") ?: 0.0
                var sell = r.d("sellValue") ?: 0.0
                if (buy == 0.0 && sell == 0.0) {
                    val v = r.d("secVal") ?: 0.0
                    when (r.s("tdpTransactionType")?.lowercase()) {
                        "buy" -> buy = v
                        "sell" -> sell = v
                    }
                    // Disposals reported without a transaction type: infer from holdings before/after.
                    if (buy == 0.0 && sell == 0.0) {
                        val before = r.d("befAcqSharesNo")
                        val after = r.d("afterAcqSharesNo")
                        if (before != null && after != null) {
                            if (after > before) {
                                buy = v
                            } else if (after < before) {
                                sell = v
                            }
                        }
                    }
                }
                InsiderTradeEntity(
                    id = r.s("pid") ?: "${r.s("did")}|${r.s("acqName")}|$date",
                    symbol = symbol,
                    date = date,
                    person = r.s("acqName").orEmpty(),
                    category = r.s("personCategory").orEmpty(),
                    mode = r.s("acqMode").orEmpty(),
                    securityType = r.s("secType").orEmpty(),
                    buyValue = buy,
                    sellValue = sell,
                    xbrlUrl = r.s("xbrl"),
                )
            }
        db.insider().upsertAll(out)
    }

    private suspend fun storeOwnership(symbol: String) {
        val shp =
            nse
                .shareholding(symbol)
                .mapNotNull { r ->
                    val date = Dates.parseDate(r.s("date")) ?: return@mapNotNull null
                    OwnershipEntity(symbol, date.toString(), r.d("pr_and_prgrp"), null)
                }.sortedByDescending { it.date }
                .take(8)
        db.ownership().upsertAll(shp)
        runCatching { nse.pledge(symbol) }.getOrNull()?.forEach { r ->
            val date = Dates.parseDate(r.s("shp")) ?: return@forEach
            val pledge = r.d("percPromoterShares") ?: return@forEach
            if (db.ownership().setPledge(symbol, date.toString(), pledge) == 0) {
                db.ownership().upsertAll(listOf(OwnershipEntity(symbol, date.toString(), r.d("percPromoterHolding"), pledge)))
            }
        }
    }

    private data class Filing(
        val url: String,
        val periodEnd: LocalDate,
        val consolidated: Boolean,
        val filedAt: Long?,
    )

    /** Downloads XBRL for the latest ~6 quarters not seen before. Returns number of new quarters stored. */
    private suspend fun storeFinancials(symbol: String): Int {
        val integrated =
            runCatching { nse.integratedFinancials(symbol) }
                .getOrElse {
                    log.warning("$symbol integrated results: ${it.message}")
                    emptyList()
                }.mapNotNull { r ->
                    val url = r.s("xbrl")?.takeIf { it.endsWith(".xml") } ?: return@mapNotNull null
                    val end = Dates.parseDate(r.s("qe_Date")) ?: return@mapNotNull null
                    Filing(url, end, r.s("consolidated").equals("Consolidated", true), Dates.parseDateTime(r.s("broadcast_Date")))
                }
        val legacy =
            runCatching { nse.legacyResults(symbol) }
                .getOrElse { emptyList() }
                .mapNotNull { r ->
                    val url = r.s("xbrl")?.takeIf { it.endsWith(".xml") } ?: return@mapNotNull null
                    val end = Dates.parseDate(r.s("toDate")) ?: return@mapNotNull null
                    Filing(url, end, r.s("consolidated").equals("Consolidated", true), Dates.parseDateTime(r.s("broadCastDate")))
                }
        val all = integrated + legacy
        val basis = if (all.any { it.consolidated }) all.filter { it.consolidated } else all
        // One filing per quarter (latest filed wins: revisions), newest 6 quarters.
        val wanted =
            basis
                .groupBy { it.periodEnd }
                .values
                .map { fs -> fs.maxByOrNull { it.filedAt ?: 0L }!! }
                .sortedByDescending { it.periodEnd }
                .take(6)
        var added = 0
        for (f in wanted) {
            if (db.financials().isFetched(f.url)) continue
            val facts = runCatching { XbrlParser.parse(nse.fetchText(f.url)) }.getOrNull()
            db.financials().markFetched(FetchedFilingEntity(f.url, System.currentTimeMillis(), facts != null))
            if (facts == null) {
                log.note("  $symbol: could not parse ${f.url.substringAfterLast('/')}")
                continue
            }
            db.financials().upsert(
                FinancialEntity(
                    symbol = symbol,
                    periodEnd = facts.periodEnd.toString(),
                    consolidated = f.consolidated,
                    periodStart = facts.periodStart.toString(),
                    revenue = facts.revenue,
                    profit = facts.profit,
                    eps = facts.eps,
                    sourceUrl = f.url,
                    filedAt = f.filedAt,
                ),
            )
            added++
        }
        return added
    }
}
