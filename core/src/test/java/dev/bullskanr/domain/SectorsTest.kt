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
}
