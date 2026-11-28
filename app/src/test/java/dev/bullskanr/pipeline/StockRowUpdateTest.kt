package dev.bullskanr.pipeline

import dev.bullskanr.data.db.StockDao
import dev.bullskanr.data.db.StockEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StockRowUpdateTest {
    private class FakeStockDao(
        initial: List<StockEntity>,
    ) : StockDao {
        private val table = linkedMapOf<String, StockEntity>().apply { initial.forEach { put(it.symbol, it) } }
        private val state = MutableStateFlow(table.toMap())

        private fun sync() {
            state.value = table.toMap()
        }

        override fun observeAll(): Flow<List<StockEntity>> = state.map { it.values.sortedBy(StockEntity::symbol) }

        override suspend fun all(): List<StockEntity> = table.values.sortedBy(StockEntity::symbol)

        override suspend fun get(symbol: String): StockEntity? = table[symbol]

        override fun observe(symbol: String): Flow<StockEntity?> = state.map { it[symbol] }

        override suspend fun upsert(stock: StockEntity) {
            table[stock.symbol] = stock
            sync()
        }

        override suspend fun updateHorizon(
            symbol: String,
            horizon: String,
        ) {
            table[symbol]?.let {
                table[symbol] = it.copy(horizon = horizon)
                sync()
            }
        }

        override suspend fun setUserSector(
            symbol: String,
            sector: String,
        ) {
            table[symbol]?.let {
                table[symbol] = it.copy(sector = sector, sectorUserChosen = true)
                sync()
            }
        }

        override suspend fun updateAliases(
            symbol: String,
            aliases: String,
        ) {
            table[symbol]?.let {
                table[symbol] = it.copy(aliases = aliases)
                sync()
            }
        }

        override suspend fun updateIndustryAndSectorIfUnknown(
            symbol: String,
            industry: String,
            sector: String,
        ) {
            val cur = table[symbol] ?: return
            if (cur.industry != "") return
            val nextSector = if (!cur.sectorUserChosen && cur.sector == "OTHER") sector else cur.sector
            table[symbol] = cur.copy(industry = industry, sector = nextSector)
            sync()
        }

        override suspend fun updateAutoSectorIfOther(
            symbol: String,
            sector: String,
        ) {
            val cur = table[symbol] ?: return
            if (!cur.sectorUserChosen && cur.sector == "OTHER") {
                table[symbol] = cur.copy(sector = sector)
                sync()
            }
        }

        override suspend fun delete(symbol: String) {
            table.remove(symbol)
            sync()
        }
    }

    private fun filingRows(industry: String): List<JsonObject> = listOf(buildJsonObject { put("smIndustry", industry) })

    @Test fun `stock removed mid-run is not resurrected by updateSector`() =
        runBlocking {
            val initialUnknown = StockEntity("INFY", "Infosys Limited", "INE009A01021")
            val initialKnown = StockEntity("TCS", "Tata Consultancy Services", "INE467B01029", industry = "Computers - Software")
            val dao = FakeStockDao(listOf(initialUnknown, initialKnown))

            // User deletes both stocks while the pipeline is running with stale snapshots.
            dao.delete("INFY")
            dao.delete("TCS")

            NewsFetcher.updateSector(initialUnknown, filingRows("Computers - Software"), dao)
            NewsFetcher.updateSector(initialKnown, emptyList(), dao)

            assertNull(dao.get("INFY"))
            assertNull(dao.get("TCS"))
            assertTrue(dao.all().isEmpty())
        }

    @Test fun `user edits to horizon or aliases mid-run are preserved by updateSector`() =
        runBlocking {
            val infySnapshot = StockEntity("INFY", "Infosys Limited", "INE009A01021")
            val tcsSnapshot = StockEntity("TCS", "Tata Consultancy Services", "INE467B01029", industry = "Computers - Software")
            val dao = FakeStockDao(listOf(infySnapshot, tcsSnapshot))

            // User edits horizon and aliases concurrently during fetch.
            dao.updateHorizon("INFY", "SWING")
            dao.updateAliases("INFY", "Infy, Infosys BPM")
            dao.updateHorizon("TCS", "SWING")
            dao.updateAliases("TCS", "TCSL")

            NewsFetcher.updateSector(infySnapshot, filingRows("Computers - Software"), dao)
            NewsFetcher.updateSector(tcsSnapshot, emptyList(), dao)

            val infy = dao.get("INFY")!!
            assertEquals("SWING", infy.horizon)
            assertEquals("Infy, Infosys BPM", infy.aliases)
            assertEquals("Computers - Software", infy.industry)
            assertEquals("IT", infy.sector)

            val tcs = dao.get("TCS")!!
            assertEquals("SWING", tcs.horizon)
            assertEquals("TCSL", tcs.aliases)
            assertEquals("IT", tcs.sector)
        }

    @Test fun `user explicitly choosing OTHER is never overridden by pipeline`() =
        runBlocking {
            // Case 1: user set OTHER before run started (industry already known, and unknown).
            val preChosenKnown =
                StockEntity(
                    symbol = "TCS",
                    name = "Tata Consultancy Services",
                    isin = "INE467B01029",
                    industry = "Computers - Software",
                    sector = "OTHER",
                    sectorUserChosen = true,
                )
            // Case 2: stock started unchosen, user picked OTHER mid-run before filings finished.
            val infySnapshot = StockEntity("INFY", "Infosys Limited", "INE009A01021")
            val hdfcSnapshot = StockEntity("HDFCBANK", "HDFC Bank Limited", "INE040A01034", industry = "Banks")

            val dao = FakeStockDao(listOf(preChosenKnown, infySnapshot, hdfcSnapshot))
            dao.setUserSector("INFY", "OTHER")
            dao.setUserSector("HDFCBANK", "OTHER")

            NewsFetcher.updateSector(preChosenKnown, emptyList(), dao)
            NewsFetcher.updateSector(infySnapshot, filingRows("Computers - Software"), dao)
            NewsFetcher.updateSector(hdfcSnapshot, emptyList(), dao)

            val tcs = dao.get("TCS")!!
            assertEquals("OTHER", tcs.sector)
            assertTrue(tcs.sectorUserChosen)

            val infy = dao.get("INFY")!!
            assertEquals("Computers - Software", infy.industry)
            assertEquals("OTHER", infy.sector)
            assertTrue(infy.sectorUserChosen)

            val hdfc = dao.get("HDFCBANK")!!
            assertEquals("OTHER", hdfc.sector)
            assertTrue(hdfc.sectorUserChosen)
        }

    @Test fun `auto-mapping updates OTHER to detected sector when not user-chosen`() =
        runBlocking {
            val stock = StockEntity("HDFCBANK", "HDFC Bank Limited", "INE040A01034")
            val dao = FakeStockDao(listOf(stock))

            NewsFetcher.updateSector(stock, filingRows("Banks"), dao)

            val updated = dao.get("HDFCBANK")!!
            assertEquals("Banks", updated.industry)
            assertEquals("BANK", updated.sector)
            assertFalse(updated.sectorUserChosen)
        }
}
