package dev.bullskanr.ui.stocks

import dev.bullskanr.data.StockRow
import dev.bullskanr.data.db.HoldingEntity
import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.SignalEntity
import dev.bullskanr.data.db.StockEntity
import dev.bullskanr.data.db.StorySummary
import dev.bullskanr.domain.news.SourceTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StocksViewModelTest {
    private val baseTime = 1_732_720_000_000L

    private fun macroStory(
        id: String,
        title: String,
        factorsJson: String?,
        lastSeen: Long = baseTime,
        source: String = "Reuters",
        coverage: Int = 1,
    ) = StorySummary(
        id = id,
        symbol = MACRO_SYMBOL,
        kind = ItemKind.MACRO,
        title = title,
        url = "",
        source = source,
        sourceTier = SourceTier.of(source),
        firstSeen = lastSeen,
        lastSeen = lastSeen,
        coverage = coverage,
        sentiment = null,
        materiality = null,
        eventType = null,
        credibility = 0.8,
        factorsJson = factorsJson,
        persistence = "TRANSIENT",
        indiaRelevance = 0.7,
        taggedAt = lastSeen,
        taggedBy = "llm",
        tagError = null,
    )

    @Test fun `marketEvents leaves out a story only one lesser-known outlet carries`() {
        val factors = """[{"factor":"crude_oil","direction":1,"magnitude":0.6,"sectors":[]}]"""
        val single = macroStory("u1", "Oil to hit 150", factors, source = "Google News · Some Oil Blog")
        val confirmed = macroStory("u2", "Oil to hit 150", factors, source = "Google News · Some Oil Blog", coverage = 2)
        assertEquals(listOf("u2"), StocksViewModel.marketEvents(listOf(single, confirmed)).map { it.id })
    }

    @Test fun `marketEvents formats factor directions and preserves lastSeen`() {
        val stories =
            listOf(
                macroStory(
                    id = "m1",
                    title = "Brent jumps as rupee eases",
                    factorsJson =
                        """[{"factor":"crude_oil","direction":0.8,"magnitude":0.7},{"factor":"inr_strength","direction":-0.5,"magnitude":0.6}]""",
                    lastSeen = baseTime - 3_600_000L,
                ),
                macroStory(
                    id = "m2",
                    title = "RBI holds policy rate",
                    factorsJson = """[{"factor":"rates_india","direction":0.2,"magnitude":0.4}]""",
                    lastSeen = baseTime - 7_200_000L,
                ),
            )
        val events = StocksViewModel.marketEvents(stories)
        assertEquals(
            listOf(
                MacroEventUi(
                    id = "m1",
                    title = "Brent jumps as rupee eases",
                    shocksText = "crude oil up, rupee strength down",
                    lastSeen = baseTime - 3_600_000L,
                ),
                MacroEventUi(
                    id = "m2",
                    title = "RBI holds policy rate",
                    shocksText = "Indian interest rates up",
                    lastSeen = baseTime - 7_200_000L,
                ),
            ),
            events,
        )
    }

    @Test fun `marketEvents filters out empty, null and unparseable factor payloads`() {
        val stories =
            listOf(
                macroStory("null-json", "No factors", factorsJson = null),
                macroStory("empty-array", "Empty array", factorsJson = "[]"),
                macroStory("bad-json", "Malformed", factorsJson = "{not json"),
                macroStory("unknown-factor", "Unknown factor", factorsJson = """[{"factor":"unknown","direction":1.0,"magnitude":0.5}]"""),
                macroStory("missing-fields", "Missing numbers", factorsJson = """[{"factor":"crude_oil"}]"""),
                macroStory("valid", "FII inflows surge", factorsJson = """[{"factor":"fii_flows","direction":0.9,"magnitude":0.8}]"""),
            )
        val events = StocksViewModel.marketEvents(stories)
        assertEquals(1, events.size)
        assertEquals("valid", events.single().id)
        assertEquals("foreign investor inflows up", events.single().shocksText)
        assertTrue(events.single().lastSeen == baseTime)
    }

    private fun row(
        symbol: String,
        held: Boolean,
        action: String,
        score: Double,
    ) = StockRow(
        StockEntity(symbol, symbol, ""),
        if (held) HoldingEntity(symbol, 1.0, 100.0, null) else null,
        null,
        SignalEntity(
            symbol = symbol,
            createdAt = 1,
            action = action,
            outlook = "NEUTRAL",
            score = score,
            confidence = 0.5,
            fundScore = 0.0,
            newsScore = 0.0,
            insiderScore = 0.0,
            ownershipScore = 0.0,
            reasonsJson = "{}",
            price = null,
        ),
    )

    @Test fun `UI-01 holdings and watchlist come from one emission and never share a stock`() {
        val rows =
            listOf(row("A", true, "HOLD", 0.1), row("B", false, "BUY", 0.5), row("C", true, "SELL", -0.6), row("D", false, "WATCH", 0.0))
        val lists = StocksViewModel.split(rows)
        assertEquals(listOf("C", "A"), lists.held.map { it.stock.symbol }) // most urgent first
        assertEquals(listOf("B", "D"), lists.watch.map { it.stock.symbol })
        assertTrue(
            lists.held
                .map { it.stock.symbol }
                .intersect(lists.watch.map { it.stock.symbol }.toSet())
                .isEmpty(),
        )
    }

    @Test fun `UI-07 a failed or stopped run is called out, a finished one is not`() {
        assertEquals(null, StocksViewModel.runProblem("OK · 7 stocks · 13 new stories"))
        assertEquals(null, StocksViewModel.runProblem("RUNNING"))
        assertEquals(null, StocksViewModel.runProblem(null))
        assertTrue(StocksViewModel.runProblem("FAILED: no network")!!.contains("failed"))
        assertTrue(StocksViewModel.runProblem("CANCELLED")!!.contains("stopped"))
        assertTrue(StocksViewModel.runProblem("Interrupted (the app was updated or closed)")!!.contains("didn't finish"))
    }
}
