package dev.bullskanr.ui.detail

import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.StorySummary
import dev.bullskanr.data.db.countsInAnalysis
import dev.bullskanr.domain.Dates
import dev.bullskanr.pipeline.StoryStore
import dev.bullskanr.pipeline.TaggingService
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/** Which stories the news page shows. "All" leaves out routine filings, which have their own filter. */
enum class NewsFilter(
    val label: String,
) {
    ALL("All"),
    POSITIVE("Positive"),
    NEGATIVE("Negative"),
    FILINGS("Filings"),
    WAITING("Not read yet"),
    ROUTINE("Routine filings"),
}

enum class NewsSort(
    val label: String,
) {
    LATEST("Latest first"),
    IMPACT("Biggest impact first"),
}

/** Sentiment direction for a story row, derived from its score relative to [NewsSelection.TONE_THRESHOLD]. */
enum class StoryTone {
    POSITIVE,
    NEGATIVE,
    NEUTRAL,
}

/** Pre-formatted story row so scrolling [StockNewsScreen] does no string splitting or tag building. */
data class NewsRowUi(
    val story: StorySummary,
    val outlet: String,
    val tag: String?,
    val read: Boolean,
    val tone: StoryTone,
    val toneAlpha: Float,
) {
    val id: String get() = story.id
}

/** A run of stories under one heading ("Today", "Yesterday", …); [title] is null when the list isn't grouped. */
data class NewsGroup(
    val title: String?,
    val stories: List<NewsRowUi>,
)

/** The news page for the current filter and sort, plus how many stories each filter would show. */
data class NewsPage(
    val groups: List<NewsGroup> = emptyList(),
    val counts: Map<NewsFilter, Int> = emptyMap(),
) {
    val isEmpty: Boolean get() = groups.all { it.stories.isEmpty() }
}

/** A high-impact story placed on the price chart: its day, its direction and its headline. */
data class ChartEvent(
    val date: LocalDate,
    val positive: Boolean,
    val title: String,
)

/** Pure selection logic for a stock's news: no I/O, so it is unit-tested directly. */
object NewsSelection {
    /** Sentiment at or beyond this is shown as positive or negative; inside it the story is neutral. */
    const val TONE_THRESHOLD = 0.2
    const val HIGHLIGHT_COUNT = 4

    /** How long unread stories remain queued for the model before leaving the "Not read yet" waiting list. */
    const val WAITING_WINDOW_MS = TaggingService.STOCK_WINDOW_MS
    const val WAITING_WINDOW_DAYS = TaggingService.WINDOW_DAYS

    /** Materiality from which a story is marked on the price chart ("high impact"). */
    private const val CHART_MATERIALITY = 0.5
    private const val HIGHLIGHT_WINDOW_MS = 7 * 86_400_000L
    private const val MIN_TONE_ALPHA = 0.35f
    private const val TONE_ALPHA_SPAN = 0.65f
    private val dayFormat = DateTimeFormatter.ofPattern("EEE, d MMM")

    /** Read stories first, biggest effect first, newest first among equals. */
    private val byImpact =
        compareBy<StorySummary> { !isRead(it) }.thenByDescending { impact(it) }.thenByDescending { it.lastSeen }

    /** Read by the model (not a routine filing, not a fallback). */
    fun isRead(s: StorySummary) = s.taggedBy == "llm"

    /**
     * How much a story moves the score: tone × materiality × credibility. 0 when not read, or when only one unknown
     * outlet carries it so far (the score leaves it out, so key news and the chart do too).
     */
    fun impact(s: StorySummary): Double =
        if (!isRead(s) || !s.countsInAnalysis()) 0.0 else abs((s.sentiment ?: 0.0) * (s.materiality ?: 0.0)) * (s.credibility ?: 0.5)

    /** True while an unread story is still inside [WAITING_WINDOW_MS] and will be picked up by the model. */
    fun isWaiting(
        s: StorySummary,
        now: Long,
    ): Boolean = s.taggedAt == null && now - s.lastSeen <= WAITING_WINDOW_MS

    fun matches(
        s: StorySummary,
        filter: NewsFilter,
        now: Long = s.lastSeen,
    ): Boolean =
        when (filter) {
            NewsFilter.ALL -> s.taggedBy != "rule"
            NewsFilter.POSITIVE -> isRead(s) && (s.sentiment ?: 0.0) > TONE_THRESHOLD
            NewsFilter.NEGATIVE -> isRead(s) && (s.sentiment ?: 0.0) < -TONE_THRESHOLD
            NewsFilter.FILINGS -> s.kind == ItemKind.ANNOUNCEMENT && s.taggedBy != "rule"
            NewsFilter.WAITING -> isWaiting(s, now)
            NewsFilter.ROUTINE -> s.taggedBy == "rule"
        }

    /** Formats a [StorySummary] into a [NewsRowUi] with its outlet name, tag, tone, and bar alpha. */
    fun toRowUi(
        s: StorySummary,
        now: Long = s.lastSeen,
    ): NewsRowUi {
        val read = isRead(s)
        val tone = if (!read) StoryTone.NEUTRAL else tone(s)
        val toneAlpha = (MIN_TONE_ALPHA + TONE_ALPHA_SPAN * (s.materiality ?: 0.0).toFloat()).coerceIn(MIN_TONE_ALPHA, 1f)
        return NewsRowUi(
            story = s,
            outlet = if (s.kind == ItemKind.ANNOUNCEMENT) "NSE filing" else StoryStore.outletName(s.source),
            tag = storyTag(s, now),
            read = read,
            tone = tone,
            toneAlpha = toneAlpha,
        )
    }

    /** Stories for the page: newest first under day headings, or by impact as one list. */
    fun page(
        stories: List<StorySummary>,
        filter: NewsFilter,
        sort: NewsSort,
        now: Long,
        zone: ZoneId = Dates.IST,
    ): NewsPage {
        val counts = NewsFilter.entries.associateWith { f -> stories.count { matches(it, f, now) } }
        val shown = stories.filter { matches(it, filter, now) }
        val groups =
            when (sort) {
                NewsSort.LATEST -> {
                    shown
                        .sortedByDescending { it.lastSeen }
                        .groupBy { dayLabel(it.lastSeen, now, zone) }
                        .map { (day, list) -> NewsGroup(day, list.map { toRowUi(it, now) }) }
                }

                NewsSort.IMPACT -> {
                    listOf(
                        NewsGroup(null, shown.sortedWith(byImpact).map { toRowUi(it, now) }),
                    )
                }
            }
        return NewsPage(groups.filter { it.stories.isNotEmpty() }, counts)
    }

    /**
     * The few stories worth seeing first: the biggest-impact stories read in the last week (or the latest read ones
     * when the week was quiet). If they all point the same way, the strongest story the other way takes the last
     * place, so bad news is never hidden behind good news (or the reverse).
     */
    fun highlights(
        stories: List<StorySummary>,
        now: Long,
    ): List<StorySummary> {
        val read = stories.filter { isRead(it) && it.countsInAnalysis() }
        val recent = read.filter { now - it.lastSeen <= HIGHLIGHT_WINDOW_MS && impact(it) > 0 }.sortedByDescending(::impact)
        val top = recent.take(HIGHLIGHT_COUNT)
        if (top.isEmpty()) return read.sortedByDescending { it.lastSeen }.take(HIGHLIGHT_COUNT)
        val tones = top.map(::tone).toSet()
        val opposite = recent.drop(HIGHLIGHT_COUNT).firstOrNull { tone(it) != StoryTone.NEUTRAL && tone(it) !in tones }
        return if (tones.size == 1 && tones.single() != StoryTone.NEUTRAL && opposite != null) top.dropLast(1) + opposite else top
    }

    /** Returns [highlights] mapped to [NewsRowUi] rows for display in [KeyNewsCard]. */
    fun highlightsUi(
        stories: List<StorySummary>,
        now: Long,
    ): List<NewsRowUi> = highlights(stories, now).map { toRowUi(it, now) }

    /** Tone bucket from [StorySummary.sentiment] relative to [TONE_THRESHOLD]. */
    private fun tone(s: StorySummary): StoryTone {
        val sentiment = s.sentiment ?: 0.0
        return when {
            sentiment > TONE_THRESHOLD -> StoryTone.POSITIVE
            sentiment < -TONE_THRESHOLD -> StoryTone.NEGATIVE
            else -> StoryTone.NEUTRAL
        }
    }

    /** Stories big enough to mark on the price chart (clear tone, high materiality), the strongest one per day. */
    fun chartEvents(
        stories: List<StorySummary>,
        zone: ZoneId = Dates.IST,
    ): List<ChartEvent> =
        stories
            .filter { impact(it) > 0 && (it.materiality ?: 0.0) >= CHART_MATERIALITY && abs(it.sentiment ?: 0.0) > TONE_THRESHOLD }
            .groupBy { Instant.ofEpochMilli(it.firstSeen).atZone(zone).toLocalDate() }
            .map { (day, list) ->
                val top = list.maxBy(::impact)
                ChartEvent(day, (top.sentiment ?: 0.0) > 0, top.title)
            }.sortedBy { it.date }

    /** "Today", "Yesterday", else "Mon, 24 Nov", in the exchange's time zone. */
    fun dayLabel(
        ms: Long,
        now: Long,
        zone: ZoneId = Dates.IST,
    ): String {
        val day = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when (day) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> day.format(dayFormat)
        }
    }
}
