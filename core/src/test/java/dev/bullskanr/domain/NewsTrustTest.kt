package dev.bullskanr.domain

import dev.bullskanr.domain.news.NewsTrust
import dev.bullskanr.domain.news.SourceTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** SEC-04: a story's own text can't buy more trust than its source has. */
class NewsTrustTest {
    private val now = 1_764_320_000_000L

    @Test fun `credibility is capped by the source tier`() {
        assertEquals(0.95, NewsTrust.cappedCredibility(0.95, SourceTier.of("NSE filing · Outcome", isFiling = true)))
        assertEquals(0.95, NewsTrust.cappedCredibility(0.95, SourceTier.of("RBI")))
        assertEquals(0.9, NewsTrust.cappedCredibility(0.95, SourceTier.of("Reuters")))
        assertEquals(0.6, NewsTrust.cappedCredibility(0.95, SourceTier.of("Unknown Wire")))
        assertEquals(0.4, NewsTrust.cappedCredibility(0.95, SourceTier.of("Telegram channel")))
        assertEquals(0.2, NewsTrust.cappedCredibility(0.2, SourceTier.of("Telegram channel")))
    }

    @Test fun `major outlets count alone, unknown and low-tier ones need a second outlet`() {
        fun counts(
            source: String,
            coverage: Int = 1,
            isFiling: Boolean = false,
        ) = NewsTrust.counts(isFiling, SourceTier.of(source, isFiling), coverage)
        assertTrue(counts("NSE filing · Outcome", isFiling = true))
        assertTrue(counts("RBI"))
        assertTrue(counts("Google News · Reuters"))
        assertTrue(counts("Google News · The Hindu"))
        assertTrue(counts("Google News · CNN"))
        assertFalse(counts("Google News · Some Local Site"))
        assertFalse(counts("Google News · MarketsMojo"))
        assertTrue(counts("Google News · Some Local Site", coverage = 2))
        assertTrue(counts("Google News · MarketsMojo", coverage = 2))
    }

    @Test fun `an injected story can't set the news score on its own`() {
        // The model believed text claiming to be an official filing; the story's real source caps it.
        val credibility = NewsTrust.cappedCredibility(0.95, SourceTier.of("Unknown Wire"))
        val score = NewsScorer.score(listOf(TaggedNews(now, -1.0, 1.0, credibility, "Fake SEBI ban", "Unknown Wire")), now)
        assertEquals(-0.6, score.score, 1e-9)
    }
}
