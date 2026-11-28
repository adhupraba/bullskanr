package dev.bullskanr.ui.detail

import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.StorySummary
import dev.bullskanr.domain.news.SourceTier
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NewsSelectionTest {
    private val zone = ZoneOffset.ofHoursMinutes(5, 30)
    private val now = LocalDateTime.of(2026, 11, 27, 22, 0).toInstant(zone).toEpochMilli()
    private val hour = 3_600_000L

    private fun story(
        id: String,
        hoursAgo: Long,
        sentiment: Double? = 0.0,
        materiality: Double? = 0.1,
        taggedBy: String? = "llm",
        kind: String = ItemKind.NEWS,
        source: String = "Economic Times",
        coverage: Int = 1,
    ) = StorySummary(
        id = id,
        symbol = "ICICIBANK",
        kind = kind,
        title = id,
        url = "",
        source = source,
        sourceTier = SourceTier.of(source, isFiling = kind == ItemKind.ANNOUNCEMENT),
        firstSeen = now - hoursAgo * hour,
        lastSeen = now - hoursAgo * hour,
        coverage = coverage,
        sentiment = sentiment,
        materiality = materiality,
        eventType = null,
        credibility = 0.8,
        factorsJson = null,
        persistence = null,
        indiaRelevance = null,
        taggedAt = if (taggedBy == null) null else now,
        taggedBy = taggedBy,
        tagError = null,
    )

    private val stories =
        listOf(
            story("neutral-today", hoursAgo = 2),
            story("good-yesterday", hoursAgo = 24, sentiment = 0.6, materiality = 0.7),
            story("bad-old", hoursAgo = 24 * 10, sentiment = -0.8, materiality = 0.9),
            story("waiting", hoursAgo = 1, sentiment = null, materiality = null, taggedBy = null),
            story("routine", hoursAgo = 3, taggedBy = "rule", kind = ItemKind.ANNOUNCEMENT),
            story("filing", hoursAgo = 5, sentiment = -0.3, materiality = 0.5, kind = ItemKind.ANNOUNCEMENT),
        )

    @Test fun `filters split stories and All leaves out routine filings`() {
        val counts = NewsSelection.page(stories, NewsFilter.ALL, NewsSort.LATEST, now, zone).counts
        assertEquals(5, counts[NewsFilter.ALL])
        assertEquals(1, counts[NewsFilter.POSITIVE])
        assertEquals(2, counts[NewsFilter.NEGATIVE])
        assertEquals(1, counts[NewsFilter.FILINGS])
        assertEquals(1, counts[NewsFilter.WAITING])
        assertEquals(1, counts[NewsFilter.ROUTINE])
    }

    @Test fun `latest groups by day, newest first`() {
        val page = NewsSelection.page(stories, NewsFilter.ALL, NewsSort.LATEST, now, zone)
        assertEquals(listOf("Today", "Yesterday", "Tue, 17 Nov"), page.groups.map { it.title })
        assertEquals(
            listOf("waiting", "neutral-today", "filing"),
            page.groups
                .first()
                .stories
                .map { it.id },
        )
    }

    @Test fun `impact sort is one list, biggest effect first, unread last`() {
        val page = NewsSelection.page(stories, NewsFilter.ALL, NewsSort.IMPACT, now, zone)
        assertEquals(1, page.groups.size)
        val ids =
            page.groups
                .single()
                .stories
                .map { it.id }
        assertEquals(listOf("bad-old", "good-yesterday", "filing"), ids.take(3))
        assertEquals("waiting", ids.last())
    }

    @Test fun `highlights are this week's biggest stories, else the latest read ones`() {
        assertEquals(listOf("good-yesterday", "filing"), NewsSelection.highlights(stories, now).map { it.id })
        val quietWeek = listOf(story("old-a", hoursAgo = 24 * 9), story("old-b", hoursAgo = 24 * 8))
        assertEquals(listOf("old-b", "old-a"), NewsSelection.highlights(quietWeek, now).map { it.id })
        assertTrue(NewsSelection.highlights(listOf(stories[3]), now).isEmpty())
    }

    @Test fun `highlights keep one story of the other tone when the top ones all agree`() {
        val good = (1..5).map { story("good-$it", hoursAgo = it.toLong(), sentiment = 0.9, materiality = 0.9 - it * 0.05) }
        val bad = story("bad", hoursAgo = 3, sentiment = -0.5, materiality = 0.4)
        val ids = NewsSelection.highlights(good + bad, now).map { it.id }
        assertEquals(listOf("good-1", "good-2", "good-3", "bad"), ids)
        // Mixed tones already: no swap.
        val mixed = good.take(3) + story("bad-big", hoursAgo = 2, sentiment = -0.9, materiality = 0.9)
        assertEquals(4, NewsSelection.highlights(mixed, now).size)
        assertTrue(NewsSelection.highlights(mixed, now).any { it.id == "bad-big" })
    }

    @Test fun `chart marks only clear, high-impact stories, the strongest per day`() {
        val events =
            NewsSelection.chartEvents(
                listOf(
                    story("big-good", hoursAgo = 24, sentiment = 0.6, materiality = 0.7),
                    story("bigger-bad-same-day", hoursAgo = 25, sentiment = -0.9, materiality = 0.9),
                    story("small", hoursAgo = 2, sentiment = 0.9, materiality = 0.3),
                    story("neutral-big", hoursAgo = 3, sentiment = 0.1, materiality = 0.9),
                ),
                zone,
            )
        assertEquals(1, events.size)
        assertEquals("bigger-bad-same-day", events.single().title)
        assertEquals(false, events.single().positive)
    }

    @Test fun `toRowUi maps tone, outlet and clamped alpha`() {
        val pos =
            NewsSelection.toRowUi(
                story("pos", hoursAgo = 2, sentiment = 0.6, materiality = 0.7).copy(source = "Google · Livemint"),
            )
        assertTrue(pos.read)
        assertEquals(StoryTone.POSITIVE, pos.tone)
        assertEquals("Livemint", pos.outlet)
        assertEquals(0.35f + 0.65f * 0.7f, pos.toneAlpha, 1e-5f)

        val neg =
            NewsSelection.toRowUi(
                story("neg", hoursAgo = 3, sentiment = -0.4, materiality = 1.5, kind = ItemKind.ANNOUNCEMENT),
            )
        assertTrue(neg.read)
        assertEquals(StoryTone.NEGATIVE, neg.tone)
        assertEquals("NSE filing", neg.outlet)
        assertEquals(1f, neg.toneAlpha, 1e-5f)

        val neutral = NewsSelection.toRowUi(story("neu", hoursAgo = 4, sentiment = 0.2, materiality = 0.0))
        assertTrue(neutral.read)
        assertEquals(StoryTone.NEUTRAL, neutral.tone)
        assertEquals(0.35f, neutral.toneAlpha, 1e-5f)

        val unread =
            NewsSelection.toRowUi(
                story("unread", hoursAgo = 1, sentiment = 0.9, materiality = null, taggedBy = null),
            )
        assertFalse(unread.read)
        assertEquals(StoryTone.NEUTRAL, unread.tone)
        assertEquals(0.35f, unread.toneAlpha, 1e-5f)
    }

    @Test fun `highlightsUi returns formatted rows for highlighted stories`() {
        val ui = NewsSelection.highlightsUi(stories, now)
        assertEquals(listOf("good-yesterday", "filing"), ui.map { it.id })
        assertEquals(listOf(StoryTone.POSITIVE, StoryTone.NEGATIVE), ui.map { it.tone })
        assertEquals(listOf("Economic Times", "NSE filing"), ui.map { it.outlet })
    }

    @Test fun `a story only one lesser-known outlet carries has no impact until another reports it`() {
        val lone = story("lone", 1, sentiment = -0.9, materiality = 0.9, source = "Google News · Some Local Site")
        val confirmed = story("confirmed", 2, sentiment = -0.9, materiality = 0.9, source = "Google News · Some Local Site", coverage = 2)
        val major = story("major", 3, sentiment = -0.9, materiality = 0.9, source = "Google News · Reuters")
        assertEquals(0.0, NewsSelection.impact(lone))
        assertTrue(NewsSelection.impact(confirmed) > 0)
        assertTrue(NewsSelection.impact(major) > 0)
        assertEquals(listOf("confirmed", "major"), NewsSelection.highlights(listOf(lone, confirmed, major), now).map { it.id }.sorted())
        assertEquals("Only one lesser-known outlet so far; counts once another reports it", storyTag(lone))
    }

    @Test fun `waiting filter includes unread stories up to 30 days old and excludes older ones`() {
        val day20 = story("unread-20d", hoursAgo = 24L * 20, sentiment = null, materiality = null, taggedBy = null)
        val day29Retry =
            story("unread-29d", hoursAgo = 24L * 29, sentiment = null, materiality = null, taggedBy = null)
                .copy(tagError = "timeout")
        val day35 = story("unread-35d", hoursAgo = 24L * 35, sentiment = null, materiality = null, taggedBy = null)

        val page = NewsSelection.page(listOf(day20, day29Retry, day35), NewsFilter.WAITING, NewsSort.LATEST, now, zone)
        assertEquals(3, page.counts[NewsFilter.ALL])
        assertEquals(2, page.counts[NewsFilter.WAITING])
        val waitingRows = page.groups.flatMap { it.stories }
        assertEquals(listOf("unread-20d", "unread-29d"), waitingRows.map { it.id })
        assertEquals("Not read yet", waitingRows[0].tag)
        assertEquals("Couldn't be read yet, will retry", waitingRows[1].tag)

        val oldRow = NewsSelection.toRowUi(day35, now)
        assertEquals("Older than 30 days, not read", oldRow.tag)
    }
}
