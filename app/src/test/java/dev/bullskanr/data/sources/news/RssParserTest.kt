package dev.bullskanr.data.sources.news

import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RssParserTest {
    @Test fun `parses ISO-8859-1 encoded bytes without corrupting accented characters`() {
        val xml =
            """
            <?xml version="1.0" encoding="ISO-8859-1"?>
            <rss version="2.0">
              <channel>
                <title>Markets</title>
                <item>
                  <title>Café &amp; Résumé deal worth £50m</title>
                  <link>https://example.com/cafe</link>
                  <description>Rupee steady vs euro; naïve forecast revised.</description>
                  <pubDate>Fri, 28 Nov 2026 09:30:00 +0530</pubDate>
                </item>
              </channel>
            </rss>
            """.trimIndent()
        val isoBytes = xml.toByteArray(Charset.forName("ISO-8859-1"))

        val news = Rss.parse(isoBytes, "TestFeed")
        assertEquals(1, news.size)
        assertEquals("Café & Résumé deal worth £50m", news[0].title)
        assertEquals("Rupee steady vs euro; naïve forecast revised.", news[0].body)
        assertEquals("https://example.com/cafe", news[0].url)

        val google = GoogleNewsRss().parse(isoBytes)
        assertEquals(1, google.size)
        assertEquals("Café & Résumé deal worth £50m", google[0].title)
    }

    @Test fun `resolves undeclared HTML entities outside CDATA while preserving XML entities`() {
        val xml =
            """
            <rss version="2.0">
              <channel>
                <item>
                  <title>Infosys&nbsp;Q3&ndash;Q4 &mdash; &ldquo;Strong&rdquo;&hellip; &lsquo;Beat&rsquo; &amp; 1 &lt; 2 &copy; &reg; &trade;</title>
                  <link>https://example.com/infy</link>
                  <description><![CDATA[<p>Margin&nbsp;at 21% &ndash; guidance raised</p>]]></description>
                  <source>Mint</source>
                </item>
              </channel>
            </rss>
            """.trimIndent()

        val items = Rss.parse(xml.toByteArray(Charsets.UTF_8), "Google News")
        assertEquals(1, items.size)
        assertEquals("Infosys Q3–Q4 — “Strong”… ‘Beat’ & 1 < 2 © ® ™", items[0].title)
        assertEquals("Margin at 21% – guidance raised", items[0].body)
        assertEquals("Google News · Mint", items[0].source)
    }

    @Test fun `isolates malformed items so valid items before and after still parse`() {
        val xml =
            """
            <rss version="2.0">
              <channel>
                <item>
                  <title>First valid story</title>
                  <link>https://example.com/1</link>
                  <description>Clean first</description>
                </item>
                <item>
                  <title>Malformed <unclosed> &unknown_entity_xyz; story</title>
                  <link>https://example.com/bad</link>
                </item>
                <item>
                  <title>Truncated without closing tag
                <item>
                  <title>Second valid story</title>
                  <link>https://example.com/2</link>
                  <description><![CDATA[<p>Nested <b>html</b> here</p>]]></description>
                </item>
              </channel>
            </rss>
            """.trimIndent()

        val items = Rss.parse(xml, "Outlet")
        assertEquals(listOf("First valid story", "Second valid story"), items.map { it.title })
        assertEquals("https://example.com/1", items[0].url)
        assertEquals("https://example.com/2", items[1].url)
        assertEquals("Nested html here", items[1].body)

        val google = GoogleNewsRss().parse(xml)
        assertEquals(listOf("First valid story", "Second valid story"), google.map { it.title })
    }

    @Test fun `parses Atom entries and skips malformed entries`() {
        val atom =
            """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <title>RBI policy update &mdash; repo unchanged</title>
                <link rel="self" href="https://rbi.org.in/self"/>
                <link rel="alternate" href="https://rbi.org.in/pr/1"/>
                <summary>Liquidity stance remains neutral&nbsp;today.</summary>
                <updated>2026-11-28T10:00:00Z</updated>
              </entry>
              <entry>
                <title>Broken <tag> entry</title>
              </entry>
              <entry>
                <title>Second Atom entry</title>
                <link href="https://rbi.org.in/pr/2"/>
                <summary>Second summary</summary>
              </entry>
            </feed>
            """.trimIndent()

        val entries = Rss.parse(atom, "RBI press release")
        assertEquals(2, entries.size)
        assertEquals("RBI policy update — repo unchanged", entries[0].title)
        assertEquals("https://rbi.org.in/pr/1", entries[0].url)
        assertEquals("Liquidity stance remains neutral today.", entries[0].body)
        assertTrue((entries[0].publishedAt ?: 0L) > 0L)
        assertEquals("Second Atom entry", entries[1].title)
        assertEquals("https://rbi.org.in/pr/2", entries[1].url)
    }
}
