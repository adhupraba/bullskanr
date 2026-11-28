package dev.bullskanr.data.sources.news

import dev.bullskanr.data.net.Http
import dev.bullskanr.domain.Dates
import dev.bullskanr.domain.runCatchingCancellable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.InputStream
import java.net.URLEncoder

private const val MAX_RSS_BYTES = Http.DEFAULT_MAX_STRING_BYTES

/** A news item from any source, before it is linked to a stock. */
data class RawNews(
    val title: String,
    val body: String,
    val url: String,
    val source: String,
    val publishedAt: Long?,
)

/** Major Indian business outlets with public RSS (verified Nov 2026). */
object OutletFeeds {
    data class Feed(
        val name: String,
        val url: String,
    )

    val all =
        listOf(
            Feed("Economic Times", "https://economictimes.indiatimes.com/markets/rssfeeds/1977021501.cms"),
            Feed("Economic Times", "https://economictimes.indiatimes.com/markets/stocks/news/rssfeeds/2146842.cms"),
            Feed("Economic Times", "https://economictimes.indiatimes.com/markets/stocks/earnings/rssfeeds/2143429.cms"),
            Feed("Mint", "https://www.livemint.com/rss/markets"),
            Feed("Mint", "https://www.livemint.com/rss/companies"),
            Feed("Business Standard", "https://www.business-standard.com/rss/markets-106.rss"),
            Feed("Business Standard", "https://www.business-standard.com/rss/companies-101.rss"),
            Feed("BusinessLine", "https://www.thehindubusinessline.com/markets/stock-markets/feeder/default.rss"),
            Feed("BusinessLine", "https://www.thehindubusinessline.com/companies/feeder/default.rss"),
            Feed("CNBC-TV18", "https://www.cnbctv18.com/commonfeeds/v1/cne/rss/market.xml"),
            Feed("Business Today", "https://www.businesstoday.in/rssfeeds/?id=225346"),
            // Moneycontrol RSS returns 403 to apps (tested from laptop and phone, Nov 2026).
        )

    /** Fetches every feed; failures are reported, not thrown. */
    suspend fun fetchAll(): Pair<List<RawNews>, List<String>> {
        val items = mutableListOf<RawNews>()
        val errors = mutableListOf<String>()
        for (f in all) {
            runCatchingCancellable { Rss.parse(Http.getBytes(f.url, maxBytes = MAX_RSS_BYTES), f.name) }
                .onSuccess { items += it }
                .onFailure { errors += "${f.name}: ${it.message?.take(60)}" }
        }
        return items to errors
    }
}

/** Market-wide / geopolitical news. */
object MacroNews {
    /** Google News (India edition) searches for forces that move Indian stocks. */
    val queries =
        listOf(
            "Sensex Nifty market",
            "RBI repo rate policy",
            "crude oil price",
            "rupee dollar",
            "US tariff India",
            "H-1B visa",
            "China economy demand",
            "war OR conflict OR missile attack",
            "sanctions India",
            "Union Budget OR GST council",
            "monsoon India IMD",
            "FII FPI selling OR buying India",
        )

    // Specific macro / geopolitical vocabulary only; generic words like "market", "policy" or "tax" match everything.
    private val macroWords =
        Regex(
            "\\b(rbi|repo rate|monetary policy|inflation|cpi|wpi|gdp|fiscal deficit|union budget|gst council|" +
                "tariffs?|trade deal|trade war|crude|brent|opec|rupee|forex reserves?|federal reserve|the fed|" +
                "rate cuts?|rate hikes?|bond yields?|recession|stimulus|imf|world bank|" +
                "war|missile|airstrikes?|drone attack|ceasefire|sanctions?|geopolitic\\w*|houthis?|strait of hormuz|" +
                "fii|fpi|foreign investors?|monsoon|el nino|sensex|nifty 50|dalal street)\\b",
            RegexOption.IGNORE_CASE,
        )

    /** Cheap pre-filter for outlet headlines that may carry macro information (the model decides the rest). */
    fun looksMacro(title: String): Boolean = macroWords.containsMatchIn(title)

    /** Google ranks by relevance; the top few per theme carry the signal, the long tail is repetition. */
    const val PER_QUERY = 8

    suspend fun search(query: String): List<RawNews> {
        val q = URLEncoder.encode("$query when:2d", "UTF-8")
        val bytes = Http.getBytes("https://news.google.com/rss/search?q=$q&hl=en-IN&gl=IN&ceid=IN:en", maxBytes = MAX_RSS_BYTES)
        return Rss.parse(bytes, "Google News").take(PER_QUERY)
    }

    /** RBI press releases (policy decisions, regulatory actions). */
    suspend fun rbi(): List<RawNews> =
        Rss.parse(Http.getBytes("https://www.rbi.org.in/pressreleases_rss.xml", maxBytes = MAX_RSS_BYTES), "RBI press release")
}

object GoogleNews {
    /** Company-specific search, India edition, last 7 days. Accepts a query formatted by `CompanyMatcher.googleNewsQuery`. */
    suspend fun searchQuery(query: String): List<RawNews> {
        val q = URLEncoder.encode("$query when:7d", "UTF-8")
        val bytes = Http.getBytes("https://news.google.com/rss/search?q=$q&hl=en-IN&gl=IN&ceid=IN:en", maxBytes = MAX_RSS_BYTES)
        return Rss.parse(bytes, "Google News")
    }
}

/** Optional keyed APIs. Each stays off until the user enters a key in Settings. */
object KeyedNewsApis {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun marketaux(
        apiKey: String,
        companyQuery: String,
    ): List<RawNews> {
        val q = URLEncoder.encode("\"$companyQuery\"", "UTF-8")
        val body =
            Http.getString(
                "https://api.marketaux.com/v1/news/all?search=$q&countries=in&language=en&limit=10&api_token=${URLEncoder.encode(
                    apiKey,
                    "UTF-8",
                )}",
            )
        val data = (json.parseToJsonElement(body) as? JsonObject)?.get("data") as? JsonArray ?: return emptyList()
        return data.filterIsInstance<JsonObject>().mapNotNull { o ->
            val title = o.str("title") ?: return@mapNotNull null
            RawNews(
                title,
                o.str("description") ?: o.str("snippet").orEmpty(),
                o.str("url").orEmpty(),
                "Marketaux · " + (o.str("source") ?: "?"),
                Dates.parseRss(o.str("published_at")),
            )
        }
    }

    suspend fun newsData(
        apiKey: String,
        companyQuery: String,
    ): List<RawNews> {
        val q = URLEncoder.encode("\"$companyQuery\"", "UTF-8")
        val body =
            Http.getString(
                "https://newsdata.io/api/1/latest?q=$q&country=in&language=en&category=business",
                mapOf("X-ACCESS-KEY" to apiKey.trim()),
            )
        val data = (json.parseToJsonElement(body) as? JsonObject)?.get("results") as? JsonArray ?: return emptyList()
        return data.filterIsInstance<JsonObject>().mapNotNull { o ->
            val title = o.str("title") ?: return@mapNotNull null
            RawNews(
                title,
                o.str("description").orEmpty(),
                o.str("link").orEmpty(),
                "NewsData · " + (o.str("source_name") ?: o.str("source_id") ?: "?"),
                Dates.parseUtcDateTime(o.str("pubDate")) ?: Dates.parseRss(o.str("pubDate")),
            )
        }
    }

    private fun JsonObject.str(k: String) =
        (this[k] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.ifEmpty { null }
}

object Rss {
    /** Parses RSS 2.0 (and Atom entries) from raw [bytes], honoring declared XML encodings. */
    fun parse(
        bytes: ByteArray,
        defaultSource: String,
    ): List<RawNews> = toRawNews(RssXml.parseItems(bytes), defaultSource)

    /** Parses RSS 2.0 (and Atom entries) from an [InputStream], honoring declared XML encodings. */
    fun parse(
        input: InputStream,
        defaultSource: String,
    ): List<RawNews> = parse(input.readBytes(), defaultSource)

    /** Parses RSS 2.0 (and Atom entries) into [RawNews]. */
    fun parse(
        xml: String,
        defaultSource: String,
    ): List<RawNews> = toRawNews(RssXml.parseItems(xml), defaultSource)

    private fun toRawNews(
        items: List<ParsedFeedItem>,
        defaultSource: String,
    ): List<RawNews> =
        items.mapNotNull { item ->
            val f = item.fields
            val source = f["source"]?.trim().orEmpty()
            var title = RssXml.cleanHtml(f["title"].orEmpty())
            if (source.isNotEmpty()) title = title.removeSuffix(" - $source").trim()
            if (title.isBlank()) return@mapNotNull null
            RawNews(
                title = title,
                body = RssXml.cleanHtml(f["description"] ?: f["summary"] ?: f["content"] ?: ""),
                url = (f["link"]?.trim()?.ifEmpty { null } ?: item.linkHref ?: f["guid"]?.trim()).orEmpty(),
                source =
                    if (defaultSource == "Google News" && source.isNotEmpty()) {
                        "Google News · $source"
                    } else {
                        defaultSource
                    },
                publishedAt = Dates.parseRss(f["pubDate"] ?: f["published"] ?: f["updated"]),
            )
        }
}
