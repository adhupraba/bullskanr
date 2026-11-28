package dev.bullskanr.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** SCORE-09: a company's name inside another name, generic names, and a leading "The". */
class CompanyMatcherTest {
    @Test fun `a name inside a longer known name is someone else`() {
        val boi = CompanyMatcher("BANKINDIA", "Bank of India")
        assertTrue(boi.matches("Bank of India Q2 profit rises 30%"))
        assertFalse(boi.matches("Reserve Bank of India keeps repo rate unchanged"))
        assertFalse(boi.matches("State Bank of India shares hit record"))
        assertTrue(boi.matches("State Bank of India and Bank of India lead PSU rally"))
        val indianBank = CompanyMatcher("INDIANB", "Indian Bank")
        assertFalse(indianBank.matches("South Indian Bank Q2 results"))
        assertTrue(indianBank.matches("Indian Bank posts record profit"))
    }

    @Test fun `other tracked companies' names count as longer names`() {
        val power =
            CompanyMatcher("TATAPOWER", "The Tata Power Company Limited", otherNames = listOf("Tata Power Renewable Energy Limited"))
        assertTrue(power.matches("Tata Power Q2 profit up 12%"))
        assertFalse(power.matches("Tata Power Renewable Energy files for IPO"))
    }

    @Test fun `a generic name needs the ticker or the full name`() {
        val ongc = CompanyMatcher("ONGC", "Oil And Natural Gas Corporation Limited")
        assertFalse(ongc.matches("Oil and natural gas prices rise on supply fears"))
        assertTrue(ongc.matches("ONGC Q2 profit beats estimates"))
        assertTrue(ongc.matches("Oil and Natural Gas Corporation raises output"))
        assertEquals("ONGC", CompanyMatcher.searchQuery("Oil And Natural Gas Corporation Limited", "ONGC"))
        assertEquals("Infosys", CompanyMatcher.searchQuery("Infosys Limited", "INFY"))
        // "Coal India" is a company name, not commodity talk.
        assertTrue(CompanyMatcher("COALINDIA", "Coal India Limited").matches("Coal India output rises 5%"))
    }

    @Test fun `a leading The is dropped`() {
        assertEquals("Federal Bank", CompanyMatcher.shortName("The Federal Bank Limited"))
        assertEquals("Indian Hotels", CompanyMatcher.shortName("The Indian Hotels Company Limited"))
        assertTrue(CompanyMatcher("FEDERALBNK", "The Federal Bank Limited").matches("Federal Bank shares rally after Q2"))
    }

    @Test fun `acronyms match case-sensitively, avoid foreign tickers, and scope search queries`() {
        val rec = CompanyMatcher("RECLTD", "REC Limited")
        assertTrue(rec.matches("REC Q2 profit jumps 15%"))
        assertTrue(rec.matches("REC Limited completes power transmission SPV sale"))
        assertTrue(rec.matches("Govt mulls PFC-REC merger"))
        assertTrue(rec.matches("REC.NS shares climb 3%"))
        assertFalse(rec.matches("Rec Centre reopens in Mumbai"))
        assertFalse(rec.matches("Parks and Rec star speaks out"))
        assertFalse(rec.matches("INEC Rivers REC addresses voters"))
        assertFalse(rec.matches("REC TD beats rival club 2-1"))
        assertFalse(rec.matches("REC Silicon reports quarterly loss"))
        assertFalse(rec.matches("Recordati (REC.MI) stock price target"))
        assertFalse(rec.matches("Offshore Wind Secures 20-Year REC Agreements"))
        assertEquals("REC Limited", CompanyMatcher.searchQuery("REC Limited", "RECLTD"))
        assertEquals("NHPC Limited", CompanyMatcher.searchQuery("NHPC Limited", "NHPC"))
        assertEquals(
            "\"REC\" (\"REC Ltd\" OR \"REC Limited\" OR \"RECLTD\" OR \"share price\" OR stock OR shares OR NSE OR BSE)",
            CompanyMatcher.googleNewsQuery("REC Limited", "RECLTD"),
        )
        // BSE's scoped Google query omits "BSE" from the OR clauses so it doesn't match every Sensex/BSE article.
        assertEquals(
            "\"BSE\" (\"BSE Ltd\" OR \"BSE Limited\" OR \"share price\" OR stock OR shares OR NSE)",
            CompanyMatcher.googleNewsQuery("BSE Limited", "BSE"),
        )
        // NHPC retains case sensitivity in matching and gets a finance-scoped Google query.
        val nhpc = CompanyMatcher("NHPC", "NHPC Limited")
        assertTrue(nhpc.matches("NHPC wins hydro contract"))
        assertFalse(nhpc.matches("nhpc acronym in lower case"))
        assertEquals(
            "\"NHPC\" (\"NHPC Ltd\" OR \"NHPC Limited\" OR \"share price\" OR stock OR shares OR NSE OR BSE)",
            CompanyMatcher.googleNewsQuery("NHPC Limited", "NHPC"),
        )
    }

    @Test fun `ambiguous common words require corporate or market context and reject unrelated entities`() {
        val eternal = CompanyMatcher("ETERNAL", "Eternal Limited")
        val eternalCaps = CompanyMatcher("ETERNAL", "ETERNAL LIMITED")
        for (matcher in listOf(eternal, eternalCaps)) {
            assertTrue(matcher.matches("Eternal Ltd (ETERNAL-NS) Share Price Today"))
            assertTrue(matcher.matches("Eternal Limited posts Q2 profit"))
            assertTrue(matcher.matches("Eternal Private Limited board meets"))
            assertTrue(matcher.matches("Trade Spotlight: How should you trade Hero MotoCorp, Eternal, Belrise"))
            assertTrue(matcher.matches("BSE, Eternal, Titan among top gainers in 2026"))
            assertTrue(matcher.matches("ETERNAL rallies 4%"))
            assertFalse(matcher.matches("As Kashi Is Eternal, So Is BJP In Indian Politics"))
            assertFalse(matcher.matches("Ariana Grande Teases Eternal Sunshine Tour"))
            assertFalse(matcher.matches("The eternal market question for bond investors"))
            assertFalse(matcher.matches("The Eternal Market Question For Bond Investors"))
            assertFalse(matcher.matches("Eternal Beauty Holdings Limited Adjusted Profit Rises 13.8%"))
            assertFalse(matcher.matches("Eternal Beauty Private Limited launches serum"))
            assertFalse(matcher.matches("Eternal Beauty Pvt Ltd expands outlets"))
            assertFalse(matcher.matches("Eternal Health & Beauty Ltd Q2 results"))
            assertFalse(matcher.matches("Eternal Beauty Group files DRHP"))
            assertFalse(matcher.matches("Eternal Worldwide Limited Announces Founder of LINKINN"))
        }
        assertEquals("Eternal Limited", CompanyMatcher.searchQuery("Eternal Limited", "ETERNAL"))
        assertEquals("Eternal Limited", CompanyMatcher.searchQuery("ETERNAL LIMITED", "ETERNAL"))
        assertEquals("The Eternal Limited", CompanyMatcher.searchQuery("THE ETERNAL LIMITED", "ETERNAL"))
        // Ambiguous ticker equal to shortName isn't duplicated inside Google News OR clauses (Google is case-insensitive).
        assertEquals(
            "\"Eternal\" (\"Eternal Ltd\" OR \"Eternal Limited\" OR \"share price\" OR stock OR shares OR NSE OR BSE)",
            CompanyMatcher.googleNewsQuery("ETERNAL LIMITED", "ETERNAL"),
        )
    }

    @Test fun `multi-word all-caps corporate names still match title case headlines`() {
        val tataConsumer = CompanyMatcher("TATACONSUM", "TATA CONSUMER PRODUCTS LIMITED")
        assertTrue(tataConsumer.matches("Tata Consumer Products Q2 profit rises"))
    }
}
