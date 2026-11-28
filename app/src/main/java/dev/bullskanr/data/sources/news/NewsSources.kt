package dev.bullskanr.data.sources.news

import android.util.Xml
import dev.bullskanr.data.net.Http
import dev.bullskanr.domain.Dates
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.xmlpull.v1.XmlPullParser
import java.net.URLEncoder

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
            runCatching { Rss.parse(Http.getString(f.url), f.name) }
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
        return Rss.parse(Http.getString("https://news.google.com/rss/search?q=$q&hl=en-IN&gl=IN&ceid=IN:en"), "Google News").take(PER_QUERY)
    }

    /** RBI press releases (policy decisions, regulatory actions). */
    suspend fun rbi(): List<RawNews> = Rss.parse(Http.getString("https://www.rbi.org.in/pressreleases_rss.xml"), "RBI press release")
}

object GoogleNews {
    /** Company-specific search, India edition, last 7 days. */
    suspend fun search(companyQuery: String): List<RawNews> {
        val q = URLEncoder.encode("\"$companyQuery\" when:7d", "UTF-8")
        val xml = Http.getString("https://news.google.com/rss/search?q=$q&hl=en-IN&gl=IN&ceid=IN:en")
        return Rss.parse(xml, "Google News")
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
                "https://newsdata.io/api/1/latest?apikey=${URLEncoder.encode(
                    apiKey,
                    "UTF-8",
                )}&q=$q&country=in&language=en&category=business",
            )
        val data = (json.parseToJsonElement(body) as? JsonObject)?.get("results") as? JsonArray ?: return emptyList()
        return data.filterIsInstance<JsonObject>().mapNotNull { o ->
            val title = o.str("title") ?: return@mapNotNull null
            RawNews(
                title,
                o.str("description").orEmpty(),
                o.str("link").orEmpty(),
                "NewsData · " + (o.str("source_name") ?: o.str("source_id") ?: "?"),
                Dates.parseDateTime(o.str("pubDate")) ?: Dates.parseRss(o.str("pubDate")),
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
    /** Parses RSS 2.0 (and Atom entries) into [RawNews]. */
    fun parse(
        xml: String,
        defaultSource: String,
    ): List<RawNews> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(xml.reader())
        val out = mutableListOf<RawNews>()
        var inItem = false
        var tag: String? = null
        var linkHref: String? = null
        val f = HashMap<String, StringBuilder>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    tag = parser.name
                    if (tag == "item" || tag == "entry") {
                        inItem = true
                        f.clear()
                        linkHref = null
                    }
                    if (inItem && tag == "link") parser.getAttributeValue(null, "href")?.let { linkHref = it }
                }

                XmlPullParser.TEXT -> {
                    if (inItem) tag?.let { t -> f.getOrPut(t) { StringBuilder() }.append(parser.text) }
                }

                XmlPullParser.END_TAG -> {
                    if (parser.name == "item" || parser.name == "entry") {
                        inItem = false
                        val source = f["source"]?.toString()?.trim().orEmpty()
                        var title = clean(f["title"]?.toString().orEmpty())
                        if (source.isNotEmpty()) title = title.removeSuffix(" - $source")
                        if (title.isNotBlank()) {
                            out +=
                                RawNews(
                                    title = title,
                                    body = clean(f["description"]?.toString() ?: f["summary"]?.toString() ?: ""),
                                    url =
                                        (f["link"]?.toString()?.trim()?.ifEmpty { null } ?: linkHref ?: f["guid"]?.toString()?.trim())
                                            .orEmpty(),
                                    source =
                                        if (defaultSource == "Google News" &&
                                            source.isNotEmpty()
                                        ) {
                                            "Google News · $source"
                                        } else {
                                            defaultSource
                                        },
                                    publishedAt =
                                        Dates.parseRss(f["pubDate"]?.toString() ?: f["published"]?.toString() ?: f["updated"]?.toString()),
                                )
                        }
                    }
                    tag = null
                }
            }
        }
        return out
    }

    private fun clean(s: String) =
        s
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("\\s+"), " ")
            .trim()
}
