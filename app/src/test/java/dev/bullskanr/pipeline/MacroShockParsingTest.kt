package dev.bullskanr.pipeline

import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.MacroStoryFields
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.data.db.StorySummary
import dev.bullskanr.domain.macro.MacroFactor
import dev.bullskanr.domain.macro.Persistence
import dev.bullskanr.domain.news.SourceTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MacroShockParsingTest {
    private val ts = 1_700_000_000_000L

    private fun entity(
        factorsJson: String?,
        credibility: Double? = 0.9,
        indiaRelevance: Double? = 0.75,
        persistence: String? = Persistence.LASTING.name,
    ) = StoryEntity(
        id = "s1",
        symbol = MACRO_SYMBOL,
        kind = ItemKind.MACRO,
        title = "Crude oil rises on OPEC cuts",
        body = "",
        url = "",
        source = "Google News · Business Standard",
        sourceTier = 0.8,
        firstSeen = ts,
        lastSeen = ts,
        sources = "Google News · Business Standard",
        tokens = "",
        credibility = credibility,
        factorsJson = factorsJson,
        persistence = persistence,
        indiaRelevance = indiaRelevance,
    )

    private fun summary(
        factorsJson: String?,
        credibility: Double? = null,
        indiaRelevance: Double? = null,
        persistence: String? = null,
    ) = StorySummary(
        id = "s2",
        symbol = MACRO_SYMBOL,
        kind = ItemKind.MACRO,
        title = "PLI extension for domestic pharma",
        url = "",
        source = "Livemint",
        sourceTier = SourceTier.of("Livemint"),
        firstSeen = ts,
        lastSeen = ts,
        coverage = 2,
        sentiment = null,
        materiality = null,
        eventType = null,
        credibility = credibility,
        factorsJson = factorsJson,
        persistence = persistence,
        indiaRelevance = indiaRelevance,
        taggedAt = ts,
        taggedBy = "llm",
        tagError = null,
    )

    @Test fun `parses valid factors from StoryEntity and defaults from StorySummary`() {
        val validJson =
            """[{"factor":"crude_oil","direction":1.0,"magnitude":0.8},{"factor":"sector_policy","direction":0.6,"magnitude":0.7,"sectors":["PHARMA","CHEMICALS"]}]"""

        val entityStory: MacroStoryFields = entity(validJson)
        val fromEntity = ScoringService.parseMacroShocks(entityStory)
        assertEquals(2, fromEntity.size)
        assertEquals(MacroFactor.CRUDE_OIL, fromEntity[0].factor)
        assertEquals(1.0, fromEntity[0].direction)
        assertEquals(0.8, fromEntity[0].magnitude)
        assertEquals(0.9, fromEntity[0].credibility)
        assertEquals(0.75, fromEntity[0].indiaRelevance)
        assertEquals(Persistence.LASTING, fromEntity[0].persistence)
        assertEquals("Business Standard", fromEntity[0].source)
        assertEquals(ts, fromEntity[0].publishedAt)
        assertEquals(listOf("PHARMA", "CHEMICALS"), fromEntity[1].sectors)

        val summaryStory: MacroStoryFields = summary(validJson)
        val fromSummary = ScoringService.parseMacroShocks(summaryStory)
        assertEquals(2, fromSummary.size)
        assertEquals(0.5, fromSummary[0].credibility)
        assertEquals(0.0, fromSummary[0].indiaRelevance)
        assertEquals(Persistence.TRANSIENT, fromSummary[0].persistence)
        assertEquals("Livemint", fromSummary[0].source)
    }

    @Test fun `handles null, invalid, and partial JSON entries gracefully`() {
        assertTrue(ScoringService.parseMacroShocks(entity(null)).isEmpty())
        assertTrue(ScoringService.parseMacroShocks(summary(null)).isEmpty())
        assertTrue(ScoringService.parseMacroShocks(entity("not valid json")).isEmpty())
        assertTrue(ScoringService.parseMacroShocks(summary("""{"not":"an array"}""")).isEmpty())

        val mixed =
            """[{"factor":"unknown_factor","direction":1.0,"magnitude":0.5},{"factor":"inr_strength","direction":-0.4},{"factor":"fii_flows","direction":0.5,"magnitude":0.6}]"""
        val shocks = ScoringService.parseMacroShocks(summary(mixed))
        assertEquals(1, shocks.size)
        assertEquals(MacroFactor.FII_FLOWS, shocks.single().factor)
    }

    @Test fun `SCORE-04 a market story decays from when it was first seen`() {
        val story = entity("""[{"factor":"crude_oil","direction":1.0,"magnitude":0.8}]""").copy(firstSeen = ts - 2 * 86_400_000L)
        assertEquals(ts - 2 * 86_400_000L, ScoringService.parseMacroShocks(story).single().publishedAt)
    }
}
