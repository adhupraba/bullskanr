package dev.bullskanr.data.sources.news

import dev.bullskanr.data.net.Http
import dev.bullskanr.ml.engine.awaitResponse
import dev.bullskanr.ml.engine.readBytesBounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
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
    private val client: OkHttpClient = defaultClient,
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
            client.newCall(request).awaitResponse().use { resp ->
                check(resp.isSuccessful) { "Google News HTTP ${resp.code}" }
                val bytes = readBytesBounded(resp.body, MAX_FEED_BYTES)
                parse(bytes).take(limit)
            }
        }

    internal fun parse(xml: String): List<RssItem> = toRssItems(RssXml.parseItems(xml))

    internal fun parse(bytes: ByteArray): List<RssItem> = toRssItems(RssXml.parseItems(bytes))

    private fun toRssItems(parsed: List<ParsedFeedItem>): List<RssItem> =
        parsed.map { item ->
            val fields = item.fields
            val source = fields["source"].orEmpty().trim()
            // Google News titles end with " - Source"; strip it.
            val title = RssXml.cleanHtml(fields["title"].orEmpty()).removeSuffix(" - $source").trim()
            RssItem(
                title = title,
                link = fields["link"]?.trim()?.ifEmpty { null } ?: item.linkHref.orEmpty(),
                source = source.ifEmpty { "Google News" },
                published = fields["pubDate"].orEmpty().trim(),
                description = RssXml.cleanHtml(fields["description"].orEmpty()),
            )
        }

    companion object {
        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val READ_TIMEOUT_SECONDS = 20L
        private const val CALL_TIMEOUT_SECONDS = 45L
        private const val MAX_FEED_BYTES = 5L * 1024 * 1024

        private val defaultClient: OkHttpClient =
            Http.client
                .newBuilder()
                .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
    }
}
