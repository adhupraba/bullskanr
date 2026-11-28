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
}
