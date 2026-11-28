package dev.bullskanr.pipeline

import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.domain.macro.MacroFactor
import dev.bullskanr.domain.macro.Persistence
import dev.bullskanr.domain.news.SourceTier
import dev.bullskanr.ml.tagger.EventType
import dev.bullskanr.ml.tagger.FactorMove
import dev.bullskanr.ml.tagger.MacroParse
import dev.bullskanr.ml.tagger.MacroTag
import dev.bullskanr.ml.tagger.NewsTag
import dev.bullskanr.ml.tagger.TagParse
import kotlin.test.Test
import kotlin.test.assertEquals

/** SEC-04: the stored credibility is the model's, capped by where the story came from. */
class StoryTagUpdatesTest {
    private fun story(
        source: String,
        symbol: String = "TCS",
        kind: String = ItemKind.NEWS,
    ) = StoryEntity(
        id = "s-$source",
        symbol = symbol,
        kind = kind,
        title = "Headline",
        body = "",
        url = "https://example.com/1",
        source = source,
        sourceTier = SourceTier.of(source, isFiling = kind == ItemKind.ANNOUNCEMENT),
        firstSeen = 1L,
        lastSeen = 1L,
        sources = source,
        tokens = "headline",
    )

    private val believed = TagParse.Ok(NewsTag(-1.0, 1.0, EventType.REGULATORY_ACTION, 0.95, ""))

    @Test fun `company story credibility is capped by its source`() {
        assertEquals(0.6, StoryTagUpdates.applyStock(story("Unknown Wire"), believed, "", "m").credibility)
        assertEquals(0.9, StoryTagUpdates.applyStock(story("Reuters"), believed, "", "m").credibility)
        assertEquals(
            0.95,
            StoryTagUpdates.applyStock(story("NSE filing · Outcome", kind = ItemKind.ANNOUNCEMENT), believed, "", "m").credibility,
        )
    }

    @Test fun `market story credibility is capped by its source`() {
        val tag = MacroTag(listOf(FactorMove(MacroFactor.CRUDE_OIL, 1.0, 0.9, emptyList())), Persistence.LASTING, 0.95, 0.9)
        val stored = StoryTagUpdates.applyMacro(story("Unknown Wire", MACRO_SYMBOL, ItemKind.MACRO), MacroParse.Ok(tag), "", "m")
        assertEquals(0.6, stored.credibility)
    }
}
