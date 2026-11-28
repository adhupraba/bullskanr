package dev.bullskanr.pipeline

import dev.bullskanr.data.db.FetchedFilingEntity
import dev.bullskanr.data.db.FinancialEntity
import dev.bullskanr.data.db.InsiderTradeEntity
import dev.bullskanr.data.db.OwnershipEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompanyFilingsTest {
    private class RecordingFilingsLog : FilingsLog {
        val notes = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        override fun note(msg: String) {
            notes += msg
        }

        override fun warning(msg: String) {
            warnings += msg
        }
    }

    private class FakeFilingsStore : FilingsStore {
        val insiders = mutableListOf<InsiderTradeEntity>()
        val ownership = linkedMapOf<Pair<String, String>, OwnershipEntity>()
        val financials = linkedMapOf<Triple<String, String, Boolean>, FinancialEntity>()
        val fetchedFilings = linkedMapOf<String, FetchedFilingEntity>()
        val txLog = mutableListOf<String>()

        override suspend fun upsertInsiders(rows: List<InsiderTradeEntity>) {
            insiders += rows
        }

        override suspend fun upsertShareholdingPreservingPledges(rows: List<OwnershipEntity>) {
            if (rows.isEmpty()) return
            txLog += "beginTx:ownership"
            // Mirrors insertIgnore + updatePromoterPct: existing rows keep pledgedPctOfPromoter intact.
            for (row in rows) {
                val key = row.symbol to row.date
                val existing = ownership[key]
                if (existing == null) {
                    ownership[key] = row
                } else {
                    ownership[key] = existing.copy(promoterPct = row.promoterPct)
                }
            }
            txLog += "commitTx:ownership"
        }

        override suspend fun upsertPledge(
            symbol: String,
            date: String,
            pledge: Double,
            promoterPctFallback: Double?,
        ) {
            val key = symbol to date
            val existing = ownership[key]
            ownership[key] =
                existing?.copy(pledgedPctOfPromoter = pledge)
                    ?: OwnershipEntity(symbol, date, promoterPctFallback, pledge)
        }

        override suspend fun isFilingFetched(
            url: String,
            retryFailedBefore: Long,
        ): Boolean {
            val row = fetchedFilings[url] ?: return false
            return row.ok || row.fetchedAt > retryFailedBefore
        }

        override suspend fun markFilingFetched(row: FetchedFilingEntity) {
            fetchedFilings[row.url] = row
        }

        override suspend fun saveFinancialAndMarkFetched(
            financial: FinancialEntity,
            fetched: FetchedFilingEntity,
        ) {
            txLog += "beginTx:financial"
            financials[Triple(financial.symbol, financial.periodEnd, financial.consolidated)] = financial
            txLog += "upsertFinancial:${financial.periodEnd}"
            fetchedFilings[fetched.url] = fetched
            txLog += "markFetched:${fetched.url}:ok=${fetched.ok}"
            txLog += "commitTx:financial"
        }
    }

    private class FakeNseFilingsSource : NseFilingsSource {
        var shareholdingRows: (String) -> List<JsonObject> = { emptyList() }
        var pledgeRows: (String) -> List<JsonObject> = { emptyList() }
        var integratedRows: (String) -> List<JsonObject> = { emptyList() }
        var legacyRows: (String) -> List<JsonObject> = { emptyList() }
        var fetchTextImpl: (String) -> String = { error("Unexpected fetchText($it)") }
        val fetchedUrls = mutableListOf<String>()

        override suspend fun insiderTrades(symbol: String): List<JsonObject> = emptyList()

        override suspend fun shareholding(symbol: String): List<JsonObject> = shareholdingRows(symbol)

        override suspend fun pledge(symbol: String): List<JsonObject> = pledgeRows(symbol)

        override suspend fun integratedFinancials(symbol: String): List<JsonObject> = integratedRows(symbol)

        override suspend fun legacyResults(symbol: String): List<JsonObject> = legacyRows(symbol)

        override suspend fun fetchText(url: String): String {
            fetchedUrls += url
            return fetchTextImpl(url)
        }
    }

    private fun integratedRow(
        url: String,
        quarterEnd: String = "30-SEP-2026",
        consolidated: String = "Consolidated",
        broadcast: String = "15-OCT-2026 16:30:00",
    ): JsonObject =
        buildJsonObject {
            put("xbrl", url)
            put("qe_Date", quarterEnd)
            put("consolidated", consolidated)
            put("broadcast_Date", broadcast)
        }

    private val validXbrl =
        """
        <xbrli:xbrl>
          <xbrli:context id="q">
            <xbrli:period>
              <xbrli:startDate>2026-07-01</xbrli:startDate>
              <xbrli:endDate>2026-09-30</xbrli:endDate>
            </xbrli:period>
          </xbrli:context>
          <in-bse-fin:RevenueFromOperations contextRef="q">492440000000</in-bse-fin:RevenueFromOperations>
          <in-bse-fin:ProfitLossForPeriod contextRef="q">78380000000</in-bse-fin:ProfitLossForPeriod>
          <in-bse-fin:BasicEarningsLossPerShare contextRef="q">19.32</in-bse-fin:BasicEarningsLossPerShare>
        </xbrli:xbrl>
        """.trimIndent()

    @Test
    fun `IOException during XBRL download does not mark URL fetched and retries on next run`() =
        runBlocking {
            val url = "https://nsearchives.nseindia.com/corporate/xbrl/INFY_Q2.xml"
            val store = FakeFilingsStore()
            val nse =
                FakeNseFilingsSource().apply {
                    integratedRows = { listOf(integratedRow(url)) }
                    fetchTextImpl = { throw IOException("connection reset") }
                }
            val log = RecordingFilingsLog()
            var now = 1_700_000_000_000L
            val filings = CompanyFilings(store, nse, log) { now }

            val firstAdded = filings.refreshResults("INFY")
            assertEquals(0, firstAdded)
            assertTrue(store.fetchedFilings.isEmpty(), "Network failure must not mark URL as fetched")
            assertTrue(store.financials.isEmpty())
            assertEquals(1, log.warnings.size)

            // Subsequent run immediately retries the failed download and succeeds.
            now += 60_000L
            nse.fetchTextImpl = { validXbrl }
            val secondAdded = filings.refreshResults("INFY")
            assertEquals(1, secondAdded)
            assertEquals(2, nse.fetchedUrls.size)
            assertEquals(true, store.fetchedFilings[url]?.ok)
            assertEquals(1, store.financials.size)
        }

    @Test
    fun `unparseable XBRL body marks URL ok=false, skips during cooldown, and retries after cooldown`() =
        runBlocking {
            val url = "https://nsearchives.nseindia.com/corporate/xbrl/INFY_BROKEN.xml"
            val store = FakeFilingsStore()
            val nse =
                FakeNseFilingsSource().apply {
                    integratedRows = { listOf(integratedRow(url)) }
                    fetchTextImpl = { "<html>not valid xbrl</html>" }
                }
            val log = RecordingFilingsLog()
            val t0 = 1_700_000_000_000L
            var now = t0
            val filings = CompanyFilings(store, nse, log) { now }

            assertEquals(0, filings.refreshResults("INFY"))
            val failedMarker = assertNotNull(store.fetchedFilings[url])
            assertFalse(failedMarker.ok)
            assertEquals(t0, failedMarker.fetchedAt)
            assertTrue(store.financials.isEmpty())
            assertTrue(log.notes.any { it.contains("INFY: could not parse INFY_BROKEN.xml") })

            // Within 7-day cooldown: does not re-download.
            now = t0 + 86_400_000L
            assertEquals(0, filings.refreshResults("INFY"))
            assertEquals(1, nse.fetchedUrls.size)

            // Past 7-day cooldown: retries and succeeds if upstream XML is repaired.
            now = t0 + CompanyFilings.FAILED_RETRY_COOLDOWN_MS
            nse.fetchTextImpl = { validXbrl }
            assertEquals(1, filings.refreshResults("INFY"))
            assertEquals(2, nse.fetchedUrls.size)
            assertEquals(true, store.fetchedFilings[url]?.ok)
            assertEquals(1, store.financials.size)
        }

    @Test
    fun `valid XBRL writes financial row first and ok=true marker after inside one transaction`() =
        runBlocking {
            val url = "https://nsearchives.nseindia.com/corporate/xbrl/INFY_VALID.xml"
            val store = FakeFilingsStore()
            val nse =
                FakeNseFilingsSource().apply {
                    integratedRows = { listOf(integratedRow(url)) }
                    fetchTextImpl = { validXbrl }
                }
            val log = RecordingFilingsLog()
            val now = 1_700_000_000_000L
            val filings = CompanyFilings(store, nse, log) { now }

            assertEquals(1, filings.refreshResults("INFY"))

            val financial = assertNotNull(store.financials[Triple("INFY", "2026-09-30", true)])
            assertEquals("2026-07-01", financial.periodStart)
            assertEquals(492_440_000_000.0, financial.revenue)
            assertEquals(78_380_000_000.0, financial.profit)
            assertEquals(19.32, financial.eps)
            assertEquals(url, financial.sourceUrl)

            val fetched = assertNotNull(store.fetchedFilings[url])
            assertTrue(fetched.ok)
            assertEquals(now, fetched.fetchedAt)

            assertEquals(
                listOf(
                    "beginTx:financial",
                    "upsertFinancial:2026-09-30",
                    "markFetched:$url:ok=true",
                    "commitTx:financial",
                ),
                store.txLog,
            )

            // Already ok=true is never fetched again.
            assertEquals(0, filings.refreshResults("INFY"))
            assertEquals(1, nse.fetchedUrls.size)
        }

    @Test
    fun `untrusted XBRL URLs are ignored and CancellationException is rethrown without marking fetched`() =
        runBlocking {
            val untrustedUrl = "https://evil.example.com/INFY.xml"
            val trustedUrl = "https://nsearchives.nseindia.com/corporate/xbrl/INFY_CANCEL.xml"
            val store = FakeFilingsStore()
            val nse =
                FakeNseFilingsSource().apply {
                    integratedRows = {
                        listOf(
                            integratedRow(untrustedUrl, quarterEnd = "30-JUN-2026"),
                            integratedRow(trustedUrl, quarterEnd = "30-SEP-2026"),
                        )
                    }
                    fetchTextImpl = { throw CancellationException("cancelled during download") }
                }
            val filings = CompanyFilings(store, nse, RecordingFilingsLog())

            assertFailsWith<CancellationException> {
                filings.refreshResults("INFY")
            }
            assertEquals(listOf(trustedUrl), nse.fetchedUrls)
            assertTrue(store.fetchedFilings.isEmpty())
        }

    @Test
    fun `shareholding refresh preserves existing pledge when pledge fetch throws IOException`() =
        runBlocking {
            val store = FakeFilingsStore()
            store.ownership["INFY" to "2026-09-30"] =
                OwnershipEntity(
                    symbol = "INFY",
                    date = "2026-09-30",
                    promoterPct = 50.0,
                    pledgedPctOfPromoter = 55.0,
                )

            val nse =
                FakeNseFilingsSource().apply {
                    shareholdingRows = {
                        listOf(
                            buildJsonObject {
                                put("date", "30-SEP-2026")
                                put("pr_and_prgrp", "52.4")
                            },
                            buildJsonObject {
                                put("date", "30-JUN-2026")
                                put("pr_and_prgrp", "51.1")
                            },
                        )
                    }
                    pledgeRows = { throw IOException("pledge endpoint unavailable") }
                }
            val log = RecordingFilingsLog()
            val filings = CompanyFilings(store, nse, log)

            filings.refreshOwnership("INFY")

            val sep = assertNotNull(store.ownership["INFY" to "2026-09-30"])
            assertEquals(52.4, sep.promoterPct)
            assertEquals(55.0, sep.pledgedPctOfPromoter)

            val jun = assertNotNull(store.ownership["INFY" to "2026-06-30"])
            assertEquals(51.1, jun.promoterPct)
            assertNull(jun.pledgedPctOfPromoter)
            assertEquals(1, log.warnings.size)
        }

    @Test
    fun `CancellationException from pledge endpoint is rethrown and preserves stored shareholding`() =
        runBlocking {
            val store = FakeFilingsStore()
            store.ownership["INFY" to "2026-09-30"] = OwnershipEntity("INFY", "2026-09-30", 50.0, 55.0)
            val nse =
                FakeNseFilingsSource().apply {
                    shareholdingRows = {
                        listOf(
                            buildJsonObject {
                                put("date", "30-SEP-2026")
                                put("pr_and_prgrp", "51.0")
                            },
                        )
                    }
                    pledgeRows = { throw CancellationException("worker stopped") }
                }
            val filings = CompanyFilings(store, nse, RecordingFilingsLog())

            assertFailsWith<CancellationException> {
                filings.refreshOwnership("INFY")
            }
            val sep = assertNotNull(store.ownership["INFY" to "2026-09-30"])
            assertEquals(51.0, sep.promoterPct)
            assertEquals(55.0, sep.pledgedPctOfPromoter)
        }

    @Test
    fun `pledge success updates existing quarter and inserts fallback row for missing quarter`() =
        runBlocking {
            val store = FakeFilingsStore()
            val nse =
                FakeNseFilingsSource().apply {
                    shareholdingRows = {
                        listOf(
                            buildJsonObject {
                                put("date", "30-SEP-2026")
                                put("pr_and_prgrp", "52.0")
                            },
                        )
                    }
                    pledgeRows = {
                        listOf(
                            buildJsonObject {
                                put("shp", "30-SEP-2026")
                                put("percPromoterShares", "12.5")
                            },
                            buildJsonObject {
                                put("shp", "30-JUN-2026")
                                put("percPromoterShares", "10.0")
                                put("percPromoterHolding", "51.5")
                            },
                        )
                    }
                }
            val filings = CompanyFilings(store, nse, RecordingFilingsLog())

            filings.refreshOwnership("INFY")

            assertEquals(OwnershipEntity("INFY", "2026-09-30", 52.0, 12.5), store.ownership["INFY" to "2026-09-30"])
            assertEquals(OwnershipEntity("INFY", "2026-06-30", 51.5, 10.0), store.ownership["INFY" to "2026-06-30"])
        }

    @Test
    fun `accepts nseindia in XBRL URLs, falls back to creation_Date, warns only on non-placeholder untrusted URLs`() =
        runBlocking {
            val olderUrl = "https://nsearchives.nseindia.in/corporate/xbrl/NHPC_Q2_V1.xml"
            val revisedUrl = "https://nsearchives.nseindia.in/corporate/xbrl/NHPC_Q2_V2.xml"
            val placeholderUrl = "https://nsearchives.nseindia.in/corporate/xbrl/-"
            val untrustedUrl = "https://other.example.com/corporate/xbrl/NHPC_Q1.xml"
            val store = FakeFilingsStore()
            val nse =
                FakeNseFilingsSource().apply {
                    integratedRows = {
                        listOf(
                            integratedRow(olderUrl, quarterEnd = "30-SEP-2026", broadcast = "04-NOV-2026 10:00:00"),
                            buildJsonObject {
                                put("xbrl", revisedUrl)
                                put("qe_Date", "30-SEP-2026")
                                put("consolidated", "Consolidated")
                                put("creation_Date", "05-Nov-2026 20:35:45")
                            },
                            integratedRow(untrustedUrl, quarterEnd = "30-JUN-2026"),
                        )
                    }
                    legacyRows = {
                        listOf(
                            buildJsonObject {
                                put("xbrl", placeholderUrl)
                                put("toDate", "31-Dec-2024")
                                put("consolidated", "Consolidated")
                                put("broadCastDate", "07-Feb-2025 20:48:24")
                            },
                        )
                    }
                    fetchTextImpl = { validXbrl }
                }
            val log = RecordingFilingsLog()
            val filings = CompanyFilings(store, nse, log) { 1_700_000_000_000L }

            assertEquals(1, filings.refreshResults("NHPC"))
            assertEquals(listOf(revisedUrl), nse.fetchedUrls)
            val financial = assertNotNull(store.financials[Triple("NHPC", "2026-09-30", true)])
            assertEquals(revisedUrl, financial.sourceUrl)
            assertNotNull(financial.filedAt)
            // Untrusted non-placeholder URL warns once; NSE's "/-" placeholder does not warn.
            assertEquals(1, log.warnings.size)
            assertTrue(untrustedUrl in log.warnings.single())
            assertFalse(placeholderUrl in log.warnings.single())
        }
}
