package dev.bullskanr.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SafeUrlsTest {
    // ── stripQuery ──

    @Test fun `stripQuery removes Marketaux and NewsData api key query params`() {
        val marketaux = "https://api.marketaux.com/v1/news/all?search=TCS&api_token=secret"
        assertEquals("https://api.marketaux.com/v1/news/all", SafeUrls.stripQuery(marketaux))

        val newsData = "https://newsdata.io/api/1/latest?apikey=pub_secret&country=in"
        assertEquals("https://newsdata.io/api/1/latest", SafeUrls.stripQuery(newsData))
    }

    @Test fun `stripQuery removes fragment, userinfo, and preserves port and path`() {
        assertEquals(
            "https://api.example.com:8443/v1/feed",
            SafeUrls.stripQuery("https://user:topsecret@api.example.com:8443/v1/feed?token=abc#section"),
        )
        assertEquals(
            "https://example.com/path",
            SafeUrls.stripQuery("https://secret_user@example.com/path"),
        )
        assertEquals(
            "https://example.com",
            SafeUrls.stripQuery("https://example.com?apikey=secret#frag"),
        )
        assertEquals(
            "http://[::1]:8080/status",
            SafeUrls.stripQuery("http://user:pass@[::1]:8080/status?key=secret"),
        )
    }

    @Test fun `stripQuery safely handles malformed and blank strings without leaking secrets`() {
        assertEquals("", SafeUrls.stripQuery(""))
        assertEquals("", SafeUrls.stripQuery("   "))
        assertEquals(
            "https://example.com/bad path",
            SafeUrls.stripQuery("https://user:secret@example.com/bad path?apikey=pub_secret#frag"),
        )
        assertEquals(
            "not a valid url",
            SafeUrls.stripQuery("not a valid url?api_token=secret#frag"),
        )
        assertEquals(
            "https://example.com/a",
            SafeUrls.stripQuery("https://example.com/a#frag?apikey=secret"),
        )
        assertEquals(
            "https://evil.com\\@good.com/path",
            SafeUrls.stripQuery("https://user:secret@evil.com\\@good.com/path?apikey=secret"),
        )
    }

    // ── isHttpUrl / sanitizeHttpUrl ──

    @Test fun `isHttpUrl and sanitizeHttpUrl accept http and https case-insensitively`() {
        val urls =
            listOf(
                "https://economictimes.indiatimes.com/markets/stocks/news/story.cms?from=mdr",
                "http://example.com/news",
                "HTTPS://Example.COM/article/1",
                "Http://localhost:8080/test",
                "  https://www.livemint.com/companies/test.html  ",
            )
        urls.forEach { u ->
            assertTrue(SafeUrls.isHttpUrl(u), "Expected http/https URL to pass: $u")
            assertEquals(u.trim(), SafeUrls.sanitizeHttpUrl(u))
        }
    }

    @Test fun `isHttpUrl and sanitizeHttpUrl reject non-http schemes, missing host, and blanks`() {
        val rejected =
            listOf(
                "",
                "   ",
                "upi://pay?pa=attacker@okaxis&am=5000",
                "tel:+911234567890",
                "intent://scan/#Intent;scheme=https;end",
                "market://details?id=com.evil.app",
                "javascript:alert(1)",
                "file:///etc/passwd",
                "content://media/external/images/1",
                "data:text/html,<script>alert(1)</script>",
                "example.com/news",
                "//example.com/news",
                "http://",
                "https://",
                "http:///nohost",
                "https://example.com/\nfoo",
            )
        rejected.forEach { u ->
            assertFalse(SafeUrls.isHttpUrl(u), "Expected rejection for: $u")
            assertEquals("", SafeUrls.sanitizeHttpUrl(u), "Expected empty sanitization for: $u")
        }
    }

    // ── isTrustedNseXbrlUrl ──

    @Test fun `isTrustedNseXbrlUrl accepts valid NSE HTTPS XBRL URLs`() {
        val valid =
            listOf(
                "https://nsearchives.nseindia.com/corporate/xbrl/INDAS_12345_WEB.xml",
                "https://nsearchives.nseindia.in/corporate/xbrl/INTEGRATED_FILING_INDAS_1753178_WEB.xml",
                "https://www.nseindia.com/content/xbrl/filing.xml",
                "https://www.nseindia.in/content/xbrl/filing.xml",
                "https://nseindia.com/corporate/xbrl/report.XML",
                "https://nseindia.in/corporate/xbrl/report.XML",
                "HTTPS://NSEARCHIVES.NSEINDIA.COM/corporate/xbrl/Report.Xml",
                "HTTPS://NSEARCHIVES.NSEINDIA.IN/corporate/xbrl/Report.Xml",
                "https://nsearchives.nseindia.com/corporate/xbrl/report.xml?v=1",
                "https://nsearchives.nseindia.in/corporate/xbrl/report.xml?v=1",
            )
        valid.forEach { u ->
            assertTrue(SafeUrls.isTrustedNseXbrlUrl(u), "Expected trusted NSE XBRL URL: $u")
        }
    }

    @Test fun `isTrustedNseXbrlUrl rejects non-https, untrusted hosts, userinfo, and non-xml paths`() {
        val adversarial =
            listOf(
                "",
                "   ",
                "http://nsearchives.nseindia.com/corporate/xbrl/filing.xml",
                "http://nsearchives.nseindia.in/corporate/xbrl/filing.xml",
                "https://evilnseindia.com/corporate/xbrl/filing.xml",
                "https://evilnseindia.in/corporate/xbrl/filing.xml",
                "https://nsearchives.evilnseindia.com/corporate/xbrl/filing.xml",
                "https://nseindia.com.evil.com/corporate/xbrl/filing.xml",
                "https://nseindia.in.evil.com/corporate/xbrl/filing.xml",
                "https://nseindia.com./corporate/xbrl/filing.xml",
                "https://nseindia.in./corporate/xbrl/filing.xml",
                "https://nsearchives.nseindia.in/corporate/xbrl/-",
                "https://www.nseindia.com@evil.com/filing.xml",
                "https://evil.com@www.nseindia.com/filing.xml",
                "https://evil.com\\@www.nseindia.com/filing.xml",
                "https://nsearchives.nseindia.com/corporate/xbrl/filing.pdf",
                "https://nsearchives.nseindia.com/corporate/xbrl/filing.xml.html",
                "https://nsearchives.nseindia.com/corporate/xbrl/filing.xml/",
                "https://nsearchives.nseindia.com/corporate/xbrl/redirect?file=test.xml",
                "https://nsearchives.nseindia.com/corporate/xbrl/redirect#test.xml",
                "file://nseindia.com/filing.xml",
                "https://nsearchives.nseindia.com/corporate/xbrl/filing.xml\n",
            )
        adversarial.forEach { u ->
            assertFalse(SafeUrls.isTrustedNseXbrlUrl(u), "Expected adversarial URL to be rejected: $u")
        }
    }
}
