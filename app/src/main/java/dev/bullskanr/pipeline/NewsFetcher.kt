package dev.bullskanr.pipeline

import dev.bullskanr.data.SecretStore
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.StockDao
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

/** What a fetch added. [nowCountingIds]: stories already read that a second outlet now carries, so they count from now on. */
data class Fetched(
    val newItems: Int,
    val newFilingStories: Int,
    val newStoryIds: List<String>,
    val nowCountingIds: List<String> = emptyList(),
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
    private val secrets: SecretStore,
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
        /** False for a single new stock: skips the market-wide searches, which the next full run does anyway. */
        includeMarket: Boolean = true,
    ): Fetched =
        coroutineScope {
            var newItems = 0
            var filingStories = 0
            val created = mutableListOf<String>()
            val nowCounting = mutableListOf<String>()

            val (marketauxKey, newsDataKey) =
                withContext(Dispatchers.IO) {
                    val mkLostBefore = secrets.wasLost(SecretStore.KEY_MARKETAUX)
                    val ndLostBefore = secrets.wasLost(SecretStore.KEY_NEWSDATA)
                    val mk = secrets.get(SecretStore.KEY_MARKETAUX)?.trim().orEmpty()
                    val nd = secrets.get(SecretStore.KEY_NEWSDATA)?.trim().orEmpty()
                    if (!mkLostBefore && secrets.wasLost(SecretStore.KEY_MARKETAUX)) {
                        log.warning("Marketaux API key couldn't be unlocked on this phone and was cleared")
                    }
                    if (!ndLostBefore && secrets.wasLost(SecretStore.KEY_NEWSDATA)) {
                        log.warning("NewsData.io API key couldn't be unlocked on this phone and was cleared")
                    }
                    mk to nd
                }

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
            val companyNews =
                stocks.associate { s ->
                    s.symbol to async { gate.withPermit { searchCompany(s, marketauxKey, newsDataKey) } }
                }
            val macroSearches =
                (if (includeMarket) MacroNews.queries else emptyList()).map { q ->
                    async { gate.withPermit { log.attempt("Macro news '$q'") { MacroNews.search(q) }.orEmpty() } }
                }
            val rbi =
                async {
                    if (!includeMarket) return@async emptyList()
                    gate.withPermit {
                        log.attempt("RBI press releases") { MacroNews.rbi().filter { MacroNews.looksMacro(it.title) } }.orEmpty()
                    }
                }

            for ((i, stock) in stocks.withIndex()) {
                val sym = stock.symbol
                progress("[${i + 1}/${stocks.size}] $sym: news${if (includeFilings) " & filings" else ""}")
                // Other tracked names count as longer names: "Bank of India" inside "State Bank of India" is SBI's news.
                val others = stocks.filter { it.symbol != sym }.map { it.name }
                val matcher = CompanyMatcher(sym, stock.name, stock.aliases.split(','), others)
                val query = CompanyMatcher.searchQuery(stock.name, sym)
                val exclude = StoryClusterer.companyTokens(listOf(stock.name, query, sym) + stock.aliases.split(','))
                val names: (String) -> Boolean = { matcher.matches(it) }

                if (includeFilings) {
                    log.attempt("$sym filings") {
                        val rows = nse.announcements(sym, today.minusDays(30), today)
                        updateSector(stock, rows, db.stocks(), log::note)
                        val r = store.ingest(sym, ItemKind.ANNOUNCEMENT, rows.mapNotNull(::announcementEntry), exclude, { true }, now)
                        newItems += r.newItems
                        filingStories += r.newStoryIds.size
                        created += r.newStoryIds
                    }
                }
                // Search results are checked like outlet headlines: a search for a name also returns news that only
                // mentions the words (SCORE-09).
                val news =
                    (companyNews.getValue(sym).await() + outlet).filter {
                        matcher.matches(it.title + " " + it.body.take(MATCH_BODY_CHARS))
                    }
                val r = store.ingest(sym, ItemKind.NEWS, news.mapNotNull { toEntry(it, now) }, exclude, names, now)
                newItems += r.newItems
                created += r.newStoryIds
                nowCounting += r.nowCountingIds
            }

            progress(if (includeMarket) "Market & geopolitical news" else "Saving news")
            val macro =
                if (includeMarket) {
                    outlet.filter {
                        MacroNews.looksMacro(
                            it.title,
                        )
                    } + macroSearches.awaitAll().flatten() + rbi.await()
                } else {
                    emptyList()
                }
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
            nowCounting += m.nowCountingIds
            log.note("News: $newItems new items → ${created.size} new stories (${m.newStoryIds.size} market-wide, $filingStories filings)")
            if (nowCounting.isNotEmpty()) log.note("Now carried by a second outlet: ${nowCounting.size} stories")
            Fetched(newItems, filingStories, created, nowCounting)
        }

    /** Google News plus the optional keyed APIs for one company, in that order. */
    private suspend fun searchCompany(
        stock: StockEntity,
        marketauxKey: String,
        newsDataKey: String,
    ): List<RawNews> {
        val sym = stock.symbol
        val query = CompanyMatcher.searchQuery(stock.name, sym)
        val googleQuery = CompanyMatcher.googleNewsQuery(stock.name, sym)
        val news = mutableListOf<RawNews>()
        log.attempt("$sym Google News") { news += GoogleNews.searchQuery(googleQuery) }
        if (marketauxKey.isNotBlank()) {
            log.attempt("$sym Marketaux") {
                news += KeyedNewsApis.marketaux(marketauxKey, query)
            }
        }
        if (newsDataKey.isNotBlank()) {
            log.attempt("$sym NewsData") {
                news += KeyedNewsApis.newsData(newsDataKey, query)
            }
        }
        return news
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

    companion object {
        private const val DAY_MS = 86_400_000L

        /** Concurrent web searches; enough to overlap network waits without hammering Google News. */
        private const val PARALLEL_SEARCHES = 4

        /** How much of an item's text the company matcher reads besides the title. */
        private const val MATCH_BODY_CHARS = 300

        /** Drops items with blank titles, unparseable dates, or dates older than [maxAgeDays]. */
        internal fun toEntry(
            n: RawNews,
            now: Long,
            maxAgeDays: Int = 30,
        ): RawEntry? {
            val published = n.publishedAt ?: return null
            if (now - published > maxAgeDays * DAY_MS || n.title.isBlank()) return null
            return RawEntry(n.title, n.body, n.url, n.source, published)
        }

        /**
         * Learns [stock]'s NSE industry from [rows] (when unknown) and maps it to a macro-exposure bucket
         * via targeted updates on [stocks], never overwriting user edits or resurrecting deleted rows.
         */
        internal suspend fun updateSector(
            stock: StockEntity,
            rows: List<JsonObject>,
            stocks: StockDao,
            onUpdate: (String) -> Unit = {},
        ) {
            if (stock.industry.isNotBlank()) {
                // Stocks bucketed before the mapping learned their industry: re-map, but never override a chosen sector.
                val bucket = Sectors.bucket(stock.industry)
                if (!stock.sectorUserChosen && stock.sector == "OTHER" && bucket != "OTHER") {
                    stocks.updateAutoSectorIfOther(stock.symbol, bucket)
                    onUpdate("  ${stock.symbol}: sector ${stock.industry} → $bucket")
                }
                return
            }
            val industry = rows.firstNotNullOfOrNull { it.s("smIndustry") } ?: return
            val bucket = Sectors.bucket(industry)
            stocks.updateIndustryAndSectorIfUnknown(stock.symbol, industry, bucket)
            onUpdate("  ${stock.symbol}: sector $industry → $bucket")
        }
    }
}
