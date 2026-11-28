package dev.bullskanr.domain

import dev.bullskanr.domain.news.StoryClusterer
import dev.bullskanr.domain.news.TagPriority
import dev.bullskanr.domain.news.WatchWords
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Batch 6: which headlines are one story, and which are breaking news. */
class StoryRulesTest {
    private fun same(
        a: String,
        b: String,
        company: List<String>,
    ): Boolean {
        val exclude = StoryClusterer.companyTokens(company)
        return StoryClusterer.similar(StoryClusterer.tokens(a, exclude), StoryClusterer.tokens(b, exclude))
    }

    @Test fun `SCORE-03 stop words are dropped after stemming too`() {
        assertFalse(
            same("Tata Motors shares jump 12% intraday", "Tata Motors shares jump 12% on block deal", listOf("Tata Motors", "TATAMOTORS")),
        )
        assertFalse("say" in StoryClusterer.tokens("Infosys says demand is steady"))
        assertFalse("update" in StoryClusterer.tokens("Infosys updates guidance"))
    }

    @Test fun `SCORE-03 a results preview is not the results`() {
        assertFalse(
            same("Infosys Q2 results preview: profit seen rising", "Infosys Q2 results: profit rises 20%", listOf("Infosys", "INFY")),
        )
        // Two reports of the same results still cluster.
        assertTrue(
            same(
                "Infosys Q2 results: profit rises 20% on deal wins",
                "Infosys Q2 profit rises 20%, results beat on deal wins",
                listOf("Infosys", "INFY"),
            ),
        )
    }

    @Test fun `SCORE-03 one stemmer for singular and plural`() {
        assertEquals(StoryClusterer.stem("price"), StoryClusterer.stem("prices"))
        assertEquals("tax", StoryClusterer.stem("taxes"))
        assertEquals("match", StoryClusterer.stem("matches"))
    }

    @Test fun `SCORE-03 a story naming the event is told apart from price chatter`() {
        assertTrue(TagPriority.namesEvent("Tata Motors Q2 profit rises 20%"))
        assertFalse(TagPriority.namesEvent("Tata Motors shares jump 12% intraday"))
    }

    @Test fun `SCORE-10 breaking-news words match whole words only`() {
        listOf(
            "HDFC Bank Q2 net profit rises",
            "Company to issue warrants to promoters",
            "Coupon rate on new bonds set at 7.2%",
            "Loan sanctioned for the Mumbai project",
            "Strikers win the final",
        ).forEach { assertFalse(WatchWords.matches(it), it) }
        listOf(
            "US sanctions on Russian oil tighten",
            "Government bans sugar exports",
            "Army coup in neighbouring country",
            "War escalates in the Gulf",
            "Lender defaults on bond payment",
        ).forEach { assertTrue(WatchWords.matches(it), it) }
        assertEquals(1.0, TagPriority.eventBoost("HDFC Bank opens new branches"), "'ban' no longer boosts every bank headline")
    }
}
