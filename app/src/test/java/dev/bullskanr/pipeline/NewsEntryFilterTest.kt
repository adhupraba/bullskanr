package dev.bullskanr.pipeline

import dev.bullskanr.data.sources.news.RawNews
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class NewsEntryFilterTest {
    private val now = 1_764_320_000_000L

    @Test fun `toEntry drops items with unparseable publishedAt instead of falling back to now`() {
        val item = RawNews(title = "Infosys wins deal", body = "Details", url = "https://example.com", source = "ET", publishedAt = null)
        assertNull(NewsFetcher.toEntry(item, now))
    }

    @Test fun `toEntry drops stale or blank items and keeps recent dated items`() {
        val recent =
            RawNews(
                title = "Infosys Q2 results",
                body = "Profit up",
                url = "https://example.com/1",
                source = "ET",
                publishedAt = now - 2 * 86_400_000L,
            )
        val entry = assertNotNull(NewsFetcher.toEntry(recent, now))
        assertEquals(recent.publishedAt, entry.publishedAt)

        val stale = recent.copy(publishedAt = now - 31 * 86_400_000L)
        assertNull(NewsFetcher.toEntry(stale, now))

        val blankTitle = recent.copy(title = "   ")
        assertNull(NewsFetcher.toEntry(blankTitle, now))
    }
}
