package dev.bullskanr.data.sources.news

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.TimeUnit

data class RssItem(
    val title: String,
    val link: String,
    val source: String,
    val published: String,
    val description: String,
)

/** Google News RSS search, India edition. Public feed, no key. */
class GoogleNewsRss(
    private val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build(),
) {
    suspend fun search(
        query: String,
        limit: Int = 20,
    ): List<RssItem> =
        withContext(Dispatchers.IO) {
            val url =
                "https://news.google.com/rss/search"
                    .toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("q", "$query when:14d")
                    .addQueryParameter("hl", "en-IN")
                    .addQueryParameter("gl", "IN")
                    .addQueryParameter("ceid", "IN:en")
                    .build()
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Android) BullSkanr/0.1")
                    .build()
            client.newCall(request).execute().use { resp ->
                check(resp.isSuccessful) { "Google News HTTP ${resp.code}" }
                parse(resp.body.string()).take(limit)
            }
        }

    internal fun parse(xml: String): List<RssItem> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(xml.reader())
        val items = mutableListOf<RssItem>()
        var inItem = false
        val fields = HashMap<String, String>()
        var tag: String? = null
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    tag = parser.name
                    if (tag == "item") {
                        inItem = true
                        fields.clear()
                    }
                }

                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    if (inItem && tag != null) {
                        fields[tag] = (fields[tag] ?: "") + parser.text
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (parser.name == "item") {
                        inItem = false
                        val source = fields["source"].orEmpty().trim()
                        // Google News titles end with " - Source"; strip it.
                        val title = fields["title"].orEmpty().trim().removeSuffix(" - $source")
                        items +=
                            RssItem(
                                title = title,
                                link = fields["link"].orEmpty().trim(),
                                source = source.ifEmpty { "Google News" },
                                published = fields["pubDate"].orEmpty().trim(),
                                description = stripHtml(fields["description"].orEmpty()),
                            )
                    }
                    tag = null
                }
            }
        }
        return items
    }

    private fun stripHtml(s: String) =
        s
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
