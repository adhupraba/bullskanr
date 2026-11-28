package dev.bullskanr.ui.detail

import dev.bullskanr.data.StockRow
import dev.bullskanr.data.db.FinancialEntity
import dev.bullskanr.data.db.InsiderTradeEntity
import dev.bullskanr.data.db.OwnershipEntity
import dev.bullskanr.data.db.SignalEntity
import dev.bullskanr.data.db.StockEntity
import dev.bullskanr.domain.engine.ScoringConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StockDetailUiTest {
    @Test fun `buildFinancialTableUi prefers consolidated and computes YoY`() {
        val fin =
            listOf(
                FinancialEntity("TCS", "2026-09-30", true, "2026-07-01", 600e7, 120e7, 30.0, "u1", null),
                FinancialEntity("TCS", "2025-09-30", true, "2025-07-01", 500e7, 100e7, 25.0, "u2", null),
                FinancialEntity("TCS", "2026-09-30", false, "2026-07-01", 400e7, 80e7, 20.0, "u3", null),
            )
        val table = buildFinancialTableUi(fin)
        assertTrue(table.isConsolidated)
        assertEquals(2, table.rows.size)
        assertEquals("+20%", table.rows.first().yoy)
        assertEquals("20.0%", table.rows.first().margin)
    }

    @Test fun `buildOwnershipUi computes promoter delta and filters recent trades`() {
        val now = 1_700_000_000_000L
        val own =
            listOf(
                OwnershipEntity("TCS", "2026-09-30", 72.5, 1.0),
                OwnershipEntity("TCS", "2025-09-30", 71.0, 1.5),
            )
        val trades =
            listOf(
                InsiderTradeEntity("1", "TCS", now - 10 * 86_400_000L, "Promoter A", "Promoter", "Market", "Eq", 5_000_000.0, 0.0, null),
                InsiderTradeEntity("2", "TCS", now - 400 * 86_400_000L, "Old Trade", "Director", "Market", "Eq", 1_000_000.0, 0.0, null),
            )
        val ui = buildOwnershipUi(own, trades, now)
        assertTrue(ui.hasData)
        assertEquals("72.50%", ui.promoterPctText)
        assertEquals("+1.50 points since Sep 2025", ui.deltaText)
        assertEquals(1.0, ui.pledgedPct)
        assertEquals(1, ui.recentTrades.size)
        assertEquals("Promoter A", ui.recentTrades.single().person)
    }

    @Test fun `buildVerdictUi parses reasons and orders drivers`() {
        val stock = StockEntity("TCS", "Tata Consultancy Services", "INE467B01029")
        val reasons =
            """{"fundamentals":["Q2: profit +20% YoY"],"contrib":{"fundamentals":0.3,"news":0.1},"evidence":{"fundamentals":1.0,"news":1.0},"notes":["Steady margin"]}"""
        val sig =
            SignalEntity(
                id = 5,
                symbol = "TCS",
                createdAt = 1_700_000_000_000L,
                action = "BUY",
                outlook = "BULLISH",
                score = 0.45,
                confidence = 0.8,
                fundScore = 0.6,
                newsScore = 0.2,
                insiderScore = 0.0,
                ownershipScore = 0.0,
                reasonsJson = reasons,
                price = 3900.0,
            )
        val ui = assertNotNull(buildVerdictUi(StockRow(stock, null, null, sig), listOf(sig), ScoringConfig.loadDefault()))
        assertEquals("Buy", ui.label)
        assertEquals("80%", ui.confidencePct)
        assertEquals(sig.createdAt, ui.createdAt)
        assertEquals(listOf("Steady margin"), ui.notes)
        assertTrue(ui.why.isNotEmpty())
        assertEquals("fundamentals", ui.drivers.first().key)
    }
}
