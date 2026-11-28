package dev.bullskanr.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class SectorsTest {
    @Test fun `NSE industry names map to exposure buckets`() {
        assertEquals("NBFC", Sectors.bucket("Financial Institution"))
        assertEquals("NBFC", Sectors.bucket("Non Banking Financial Company (NBFC)"))
        assertEquals("NBFC", Sectors.bucket("Housing Finance Company"))
        assertEquals("BANK", Sectors.bucket("Private Sector Bank"))
        assertEquals("INSURANCE", Sectors.bucket("Life Insurance"))
        assertEquals("POWER_UTIL", Sectors.bucket("Power Generation"))
        assertEquals("IT", Sectors.bucket("Computers - Software & Consulting"))
        assertEquals("OTHER", Sectors.bucket("E-Retail/ E-Commerce"))
        assertEquals("OTHER", Sectors.bucket(null))
    }

    @Test fun `SCORE-11 words are matched whole, not inside longer words`() {
        assertEquals("OTHER", Sectors.bucket("Environmental Services")) // not "iron"
        assertEquals("AIRLINES_TRAVEL", Sectors.bucket("Hospitality")) // not "hospital"
        assertEquals("OTHER", Sectors.bucket("Industrial Automation")) // not "auto"
        assertEquals("PHARMA", Sectors.bucket("Hospital"))
        assertEquals("METALS", Sectors.bucket("Iron & Steel"))
        assertEquals("AUTO", Sectors.bucket("Auto Components & Equipments"))
        assertEquals("AUTO", Sectors.bucket("Automobiles - 2 & 3 Wheelers"))
        // City gas is a utility: a crude spike is its input cost.
        assertEquals("POWER_UTIL", Sectors.bucket("Gas Distribution"))
        assertEquals("POWER_UTIL", Sectors.bucket("LPG/CNG/PNG/LNG Supplier"))
        assertEquals("OIL_GAS_UPSTREAM", Sectors.bucket("Oil Exploration & Production"))
    }
}
