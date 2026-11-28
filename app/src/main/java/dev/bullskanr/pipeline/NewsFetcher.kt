package dev.bullskanr.pipeline

import dev.bullskanr.data.Settings
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.StockEntity
import dev.bullskanr.data.sources.news.GoogleNews
import dev.bullskanr.data.sources.news.KeyedNewsApis
import dev.bullskanr.data.sources.news.MacroNews
import dev.bullskanr.data.sources.news.OutletFeeds
import dev.bullskanr.data.sources.news.RawNews
import dev.bullskanr.data.sources.nse.NseClient
import dev.bullskanr.data.sources.nse.s
import dev.bullskanr.domain.AnnouncementRules
import dev.bullskanr.domain.CompanyMatcher
import dev.bullskanr.domain.Dates
import dev.bullskanr.domain.Sectors
import dev.bullskanr.domain.news.StoryClusterer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

/** What a fetch added. */
data class Fetched(
    val newItems: Int,
    val newFilingStories: Int,
    val newStoryIds: List<String>,
) {
    companion object {
        val None = Fetched(0, 0, emptyList())
    }
}

/**
 * Company news (Google News, outlet feeds, optional keyed APIs, optionally NSE filings) and market-wide news,
 * clustered into stories. Web searches run in parallel (bounded); NSE requests stay one at a time because NSE paces clients.
 */
class NewsFetcher(
    private val db: AppDatabase,
    private val settings: Settings,
    private val nse: NseClient,
    private val log: RunLog,
) {
    private val store = StoryStore(db)

    suspend fun fetch(
        stocks: List<StockEntity>,
        now: Long,
        today: LocalDate,
        progress: suspend (String) -> Unit,
        includeFilings: Boolean,
    ): Fetched =
        coroutineScope {
            var newItems = 0
            var filingStories = 0
            val created = mutableListOf<String>()

            progress("News feeds")
            val outlet: List<RawNews> =
                log
                    .attempt("Outlet feeds") {
                        val (items, errs) = OutletFeeds.fetchAll()
                        errs.forEach { log.note("  feed: $it") }
                        items
                    }.orEmpty()

            // Start every web search now; they finish while NSE filings are fetched below.
            val gate = Semaphore(PARALLEL_SEARCHES)
            val companyNews = stocks.associate { s -> s.symbol to async { gate.withPermit { searchCompany(s) } } }
            val macroSearches =
                MacroNews.queries.map { q ->
                    async { gate.withPermit { log.attempt("Macro news '$q'") { MacroNews.search(q) }.orEmpty() } }
                }
            val rbi =
                async {
                    gate.withPermit {
                        log.attempt("RBI press releases") { MacroNews.rbi().filter { MacroNews.looksMacro(it.title) } }.orEmpty()
                    }
                }

            for ((i, stock) in stocks.withIndex()) {
                val sym = stock.symbol
                progress("[${i + 1}/${stocks.size}] $sym: news${if (includeFilings) " & filings" else ""}")
                val matcher = CompanyMatcher(sym, stock.name, stock.aliases.split(','))
                val query = CompanyMatcher.shortName(stock.name)
                val exclude = StoryClusterer.companyTokens(listOf(stock.name, query, sym) + stock.aliases.split(','))
                val names: (String) -> Boolean = { matcher.matches(it) }

                if (includeFilings) {
                    log.attempt("$sym filings") {
                        val rows = nse.announcements(sym, today.minusDays(30), today)
                        updateSector(stock, rows)
                        val r = store.ingest(sym, ItemKind.ANNOUNCEMENT, rows.mapNotNull(::announcementEntry), exclude, { true }, now)
                        newItems += r.newItems
                        filingStories += r.newStoryIds.size
                        created += r.newStoryIds
                    }
                }
                val news = companyNews.getValue(sym).await() + outlet.filter { matcher.matches(it.title + " " + it.body.take(300)) }
                val r = store.ingest(sym, ItemKind.NEWS, news.mapNotNull { toEntry(it, now) }, exclude, names, now)
                newItems += r.newItems
                created += r.newStoryIds
            }

            progress("Market & geopolitical news")
            val macro = outlet.filter { MacroNews.looksMacro(it.title) } + macroSearches.awaitAll().flatten() + rbi.await()
            val m =
                store.ingest(
                    MACRO_SYMBOL,
                    ItemKind.MACRO,
                    macro.mapNotNull { toEntry(it, now, maxAgeDays = 7) },
                    emptySet(),
                    { true },
                    now,
                )
            newItems += m.newItems
            created += m.newStoryIds
            log.note("News: $newItems new items → ${created.size} new stories (${m.newStoryIds.size} market-wide, $filingStories filings)")
            Fetched(newItems, filingStories, created)
        }

    /** Google News plus the optional keyed APIs for one company, in that order. */
    private suspend fun searchCompany(stock: StockEntity): List<RawNews> {
        val sym = stock.symbol
        val query = CompanyMatcher.shortName(stock.name)
        val news = mutableListOf<RawNews>()
        log.attempt("$sym Google News") { news += GoogleNews.search(query) }
        if (settings.marketauxKey.isNotBlank()) {
            log.attempt("$sym Marketaux") {
                news +=
                    KeyedNewsApis.marketaux(settings.marketauxKey, query)
            }
        }
        if (settings.newsDataKey.isNotBlank()) log.attempt("$sym NewsData") { news += KeyedNewsApis.newsData(settings.newsDataKey, query) }
        return news
    }

    private fun toEntry(
        n: RawNews,
        now: Long,
        maxAgeDays: Int = 30,
    ): RawEntry? {
        val published = n.publishedAt ?: now
        if (now - published > maxAgeDays * DAY_MS || n.title.isBlank()) return null
        return RawEntry(n.title, n.body, n.url, n.source, published)
    }

    private fun announcementEntry(r: JsonObject): RawEntry? {
        val desc = r.s("desc").orEmpty()
        val text = r.s("attchmntText").orEmpty()
        val title = text.ifBlank { desc }.take(400)
        if (title.isBlank()) return null
        val published = Dates.parseDateTime(r.s("sort_date")) ?: Dates.parseDateTime(r.s("an_dt")) ?: System.currentTimeMillis()
        return RawEntry(
            title,
            desc,
            r.s("attchmntFile").orEmpty(),
            "NSE filing · $desc",
            published,
            key = r.s("seq_id").orEmpty(),
            routine = AnnouncementRules.isRoutine(desc, text),
        )
    }

    /** Learns the stock's NSE industry from its filings (once) and maps it to a macro-exposure bucket. */
    private suspend fun updateSector(
        stock: StockEntity,
        rows: List<JsonObject>,
    ) {
        if (stock.industry.isNotBlank()) {
            // Stocks bucketed before the mapping learned their industry: re-map, but never override a chosen sector.
            val bucket = Sectors.bucket(stock.industry)
            if (stock.sector == "OTHER" && bucket != "OTHER") {
                db.stocks().upsert(stock.copy(sector = bucket))
                log.note("  ${stock.symbol}: sector ${stock.industry} → $bucket")
            }
            return
        }
        val industry = rows.firstNotNullOfOrNull { it.s("smIndustry") } ?: return
        db.stocks().upsert(stock.copy(industry = industry, sector = Sectors.bucket(industry)))
        log.note("  ${stock.symbol}: sector $industry → ${Sectors.bucket(industry)}")
    }

    private companion object {
        const val DAY_MS = 86_400_000L

        /** Concurrent web searches; enough to overlap network waits without hammering Google News. */
        const val PARALLEL_SEARCHES = 4
    }
}
