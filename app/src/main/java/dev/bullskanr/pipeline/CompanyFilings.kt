package dev.bullskanr.pipeline

import androidx.room.withTransaction
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.FetchedFilingEntity
import dev.bullskanr.data.db.FinancialEntity
import dev.bullskanr.data.db.InsiderTradeEntity
import dev.bullskanr.data.db.OwnershipEntity
import dev.bullskanr.data.sources.nse.NseClient
import dev.bullskanr.data.sources.nse.d
import dev.bullskanr.data.sources.nse.s
import dev.bullskanr.domain.Dates
import dev.bullskanr.domain.SafeUrls
import dev.bullskanr.domain.XbrlParser
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

/** Persistence boundary for [CompanyFilings], enabling pure-JVM unit testing without Room. */
internal interface FilingsStore {
    suspend fun upsertInsiders(rows: List<InsiderTradeEntity>)

    /** Inserts new quarters and refreshes only `promoterPct` on existing rows so pledges stay intact. */
    suspend fun upsertShareholdingPreservingPledges(rows: List<OwnershipEntity>)

    suspend fun upsertPledge(
        symbol: String,
        date: String,
        pledge: Double,
        promoterPctFallback: Double?,
    )

    suspend fun isFilingFetched(
        url: String,
        retryFailedBefore: Long,
    ): Boolean

    suspend fun markFilingFetched(row: FetchedFilingEntity)

    /** Atomically writes parsed [financial] first and its fetched marker second in one transaction. */
    suspend fun saveFinancialAndMarkFetched(
        financial: FinancialEntity,
        fetched: FetchedFilingEntity,
    )
}

/** Public NSE data boundary for [CompanyFilings], enabling fake responses and fault injection in tests. */
internal interface NseFilingsSource {
    suspend fun insiderTrades(symbol: String): List<JsonObject>

    suspend fun shareholding(symbol: String): List<JsonObject>

    suspend fun pledge(symbol: String): List<JsonObject>

    suspend fun integratedFinancials(symbol: String): List<JsonObject>

    suspend fun legacyResults(symbol: String): List<JsonObject>

    suspend fun fetchText(url: String): String
}

/** Logging sink for [CompanyFilings] so unit tests do not touch `android.util.Log` via [RunLog.note]. */
internal interface FilingsLog {
    fun note(msg: String)

    fun warning(msg: String)
}

private class RoomFilingsStore(
    private val db: AppDatabase,
) : FilingsStore {
    override suspend fun upsertInsiders(rows: List<InsiderTradeEntity>) = db.insider().upsertAll(rows)

    override suspend fun upsertShareholdingPreservingPledges(rows: List<OwnershipEntity>) {
        if (rows.isEmpty()) return
        db.withTransaction {
            db.ownership().insertIgnore(rows)
            for (row in rows) {
                db.ownership().updatePromoterPct(row.symbol, row.date, row.promoterPct)
            }
        }
    }

    override suspend fun upsertPledge(
        symbol: String,
        date: String,
        pledge: Double,
        promoterPctFallback: Double?,
    ) {
        db.withTransaction {
            if (db.ownership().setPledge(symbol, date, pledge) == 0) {
                db.ownership().upsertAll(listOf(OwnershipEntity(symbol, date, promoterPctFallback, pledge)))
            }
        }
    }

    override suspend fun isFilingFetched(
        url: String,
        retryFailedBefore: Long,
    ): Boolean = db.financials().isFetched(url, retryFailedBefore)

    override suspend fun markFilingFetched(row: FetchedFilingEntity) = db.financials().markFetched(row)

    override suspend fun saveFinancialAndMarkFetched(
        financial: FinancialEntity,
        fetched: FetchedFilingEntity,
    ) {
        db.withTransaction {
            db.financials().upsert(financial)
            db.financials().markFetched(fetched)
        }
    }
}

private class NseClientFilingsSource(
    private val nse: NseClient,
) : NseFilingsSource {
    override suspend fun insiderTrades(symbol: String) = nse.insiderTrades(symbol)

    override suspend fun shareholding(symbol: String) = nse.shareholding(symbol)

    override suspend fun pledge(symbol: String) = nse.pledge(symbol)

    override suspend fun integratedFinancials(symbol: String) = nse.integratedFinancials(symbol)

    override suspend fun legacyResults(symbol: String) = nse.legacyResults(symbol)

    override suspend fun fetchText(url: String) = nse.fetchText(url)
}

/** Per-company NSE data besides news: insider trades, promoter holding and pledges, and quarterly results (XBRL). */
class CompanyFilings internal constructor(
    private val store: FilingsStore,
    private val nse: NseFilingsSource,
    private val log: FilingsLog,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    constructor(
        db: AppDatabase,
        nse: NseClient,
        log: RunLog,
    ) : this(
        store = RoomFilingsStore(db),
        nse = NseClientFilingsSource(nse),
        log =
            object : FilingsLog {
                override fun note(msg: String) = log.note(msg)

                override fun warning(msg: String) = log.warning(msg)
            },
    )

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
        store.upsertInsiders(out)
    }

    private suspend fun storeOwnership(symbol: String) {
        val shp =
            nse
                .shareholding(symbol)
                .mapNotNull { r ->
                    val date = Dates.parseDate(r.s("date")) ?: return@mapNotNull null
                    OwnershipEntity(symbol, date.toString(), r.d("pr_and_prgrp"), null)
                }.sortedByDescending { it.date }
                .take(OWNERSHIP_QUARTERS)
        store.upsertShareholdingPreservingPledges(shp)
        val pledges =
            try {
                nse.pledge(symbol)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warning("$symbol pledge data: ${e.message}")
                null
            }
        pledges?.forEach { r ->
            val date = Dates.parseDate(r.s("shp")) ?: return@forEach
            val pledge = r.d("percPromoterShares") ?: return@forEach
            store.upsertPledge(symbol, date.toString(), pledge, r.d("percPromoterHolding"))
        }
    }

    private data class Filing(
        val url: String,
        val periodEnd: LocalDate,
        val consolidated: Boolean,
        val filedAt: Long?,
    )

    private fun parseFilings(
        rows: List<JsonObject>,
        periodKey: String,
        rejectedUrls: MutableSet<String>,
        vararg filedAtKeys: String,
    ): List<Filing> =
        rows.mapNotNull { r ->
            val url = r.s("xbrl")?.trim().orEmpty()
            if (url.isEmpty() || url == "-" || url.endsWith("/-")) return@mapNotNull null
            if (!SafeUrls.isTrustedNseXbrlUrl(url)) {
                rejectedUrls += url
                return@mapNotNull null
            }
            val end = Dates.parseDate(r.s(periodKey)) ?: return@mapNotNull null
            val filedAt = filedAtKeys.firstNotNullOfOrNull { key -> Dates.parseDateTime(r.s(key)) }
            Filing(url, end, r.s("consolidated").equals("Consolidated", true), filedAt)
        }

    /** Downloads XBRL for the latest quarters not successfully seen before. Returns number of new quarters stored. */
    private suspend fun storeFinancials(symbol: String): Int {
        val rejectedUrls = linkedSetOf<String>()
        val integratedRows =
            try {
                nse.integratedFinancials(symbol)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warning("$symbol integrated results: ${e.message}")
                emptyList()
            }
        val legacyRows =
            try {
                nse.legacyResults(symbol)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        val integrated = parseFilings(integratedRows, "qe_Date", rejectedUrls, "broadcast_Date", "creation_Date")
        val legacy = parseFilings(legacyRows, "toDate", rejectedUrls, "broadCastDate")
        if (rejectedUrls.isNotEmpty()) {
            log.warning("$symbol skipped ${rejectedUrls.size} untrusted XBRL URL(s), e.g. ${rejectedUrls.first()}")
        }
        val all = integrated + legacy
        val basis = if (all.any { it.consolidated }) all.filter { it.consolidated } else all
        // One filing per quarter (latest filed wins: revisions), newest quarters.
        val wanted =
            basis
                .groupBy { it.periodEnd }
                .values
                .mapNotNull { fs -> fs.maxByOrNull { it.filedAt ?: 0L } }
                .sortedByDescending { it.periodEnd }
                .take(FINANCIAL_QUARTERS)
        var added = 0
        for (f in wanted) {
            if (store.isFilingFetched(f.url, nowMs() - FAILED_RETRY_COOLDOWN_MS)) continue
            require(SafeUrls.isTrustedNseXbrlUrl(f.url)) { "Untrusted XBRL URL" }
            val xml =
                try {
                    nse.fetchText(f.url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warning("$symbol results download failed: ${e.message}")
                    continue
                }
            val facts =
                try {
                    XbrlParser.parse(xml)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            if (facts == null) {
                store.markFilingFetched(FetchedFilingEntity(f.url, nowMs(), ok = false))
                log.note("  $symbol: could not parse ${SafeUrls.stripQuery(f.url).substringAfterLast('/')}")
                continue
            }
            val financial =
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
                )
            store.saveFinancialAndMarkFetched(
                financial = financial,
                fetched = FetchedFilingEntity(f.url, nowMs(), ok = true),
            )
            added++
        }
        return added
    }

    companion object {
        private const val OWNERSHIP_QUARTERS = 8
        private const val FINANCIAL_QUARTERS = 6

        /** Cooldown before retrying an XBRL URL that downloaded cleanly but failed to parse. */
        const val FAILED_RETRY_COOLDOWN_MS = 7L * 86_400_000L
    }
}
