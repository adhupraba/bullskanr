package dev.bullskanr.domain

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class XbrlParserTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource("xbrl/$name")!!.readText()

    @Test fun `parses 2026 integrated filing (Infosys Q2 FY27 consolidated)`() {
        val q = assertNotNull(XbrlParser.parse(res("infy_q2fy27_integrated.xml")))
        assertEquals(LocalDate.of(2026, 7, 1), q.periodStart)
        assertEquals(LocalDate.of(2026, 9, 30), q.periodEnd)
        assertEquals(true, q.consolidated)
        assertEquals(492_440_000_000.0, q.revenue)
        assertEquals(78_380_000_000.0, q.profit)
        assertEquals(19.32, q.eps)
    }

    @Test fun `parses pre-2025 results filing (Infosys Q3 FY25)`() {
        val q = assertNotNull(XbrlParser.parse(res("infy_q3fy25_legacy.xml")))
        assertEquals(LocalDate.of(2024, 12, 31), q.periodEnd)
        assertEquals(417_640_000_000.0, q.revenue)
        assertEquals(68_220_000_000.0, q.profit)
        assertEquals(16.43, q.eps)
    }

    @Test fun `picks the quarter context even with custom ids and attribute order`() {
        val xml =
            """
            <xbrli:xbrl>
              <xbrli:context id="ytd"><xbrli:period><xbrli:startDate>2026-04-01</xbrli:startDate><xbrli:endDate>2026-09-30</xbrli:endDate></xbrli:period></xbrli:context>
              <xbrli:context id="q"><xbrli:period><xbrli:startDate>2026-07-01</xbrli:startDate><xbrli:endDate>2026-09-30</xbrli:endDate></xbrli:period></xbrli:context>
              <xbrli:context id="qseg"><xbrli:entity><xbrli:segment>x</xbrli:segment></xbrli:entity><xbrli:period><xbrli:startDate>2026-07-01</xbrli:startDate><xbrli:endDate>2026-09-30</xbrli:endDate></xbrli:period></xbrli:context>
              <in-bse-fin:RevenueFromOperations unitRef="INR" contextRef="ytd" decimals="-5">200</in-bse-fin:RevenueFromOperations>
              <in-bse-fin:RevenueFromOperations decimals="-5" contextRef="q" unitRef="INR">100</in-bse-fin:RevenueFromOperations>
              <in-bse-fin:InterestEarned contextRef="q">999</in-bse-fin:InterestEarned>
              <in-bse-fin:ProfitLossForPeriod contextRef="q">-5</in-bse-fin:ProfitLossForPeriod>
            </xbrli:xbrl>
            """.trimIndent()
        val q = assertNotNull(XbrlParser.parse(xml))
        assertEquals(100.0, q.revenue) // RevenueFromOperations preferred, quarter context chosen
        assertEquals(-5.0, q.profit)
        assertNull(q.eps)
        assertNull(q.consolidated)
    }

    @Test fun `parses 2026 banking and NBFC integrated filings`() {
        val bankXml =
            """
            <xbrli:xbrl>
              <xbrli:context id="OneD"><xbrli:period><xbrli:startDate>2026-07-01</xbrli:startDate><xbrli:endDate>2026-09-30</xbrli:endDate></xbrli:period></xbrli:context>
              <in-capmkt:NatureOfReportStandaloneConsolidated contextRef="OneD">Consolidated</in-capmkt:NatureOfReportStandaloneConsolidated>
              <in-capmkt:InterestEarned contextRef="OneD">559919100000</in-capmkt:InterestEarned>
              <in-capmkt:Income contextRef="OneD">881611800000</in-capmkt:Income>
              <in-capmkt:ProfitLossForThePeriod contextRef="OneD">173118700000</in-capmkt:ProfitLossForThePeriod>
              <in-capmkt:BasicEarningsPerShareAfterExtraordinaryItems contextRef="OneD">22.76</in-capmkt:BasicEarningsPerShareAfterExtraordinaryItems>
            </xbrli:xbrl>
            """.trimIndent()
        val bank = assertNotNull(XbrlParser.parse(bankXml))
        assertEquals(true, bank.consolidated)
        assertEquals(559_919_100_000.0, bank.revenue)
        assertEquals(173_118_700_000.0, bank.profit)
        assertEquals(22.76, bank.eps)

        val nbfcXml =
            """
            <xbrli:xbrl>
              <xbrli:context id="OneD"><xbrli:period><xbrli:startDate>2026-07-01</xbrli:startDate><xbrli:endDate>2026-09-30</xbrli:endDate></xbrli:period></xbrli:context>
              <in-capmkt:RevenueFromOperations contextRef="OneD">93418100000</in-capmkt:RevenueFromOperations>
              <in-capmkt:ProfitLossForPeriod contextRef="OneD">18318800000</in-capmkt:ProfitLossForPeriod>
              <in-capmkt:BasicEarningsLossPerShareFromContinuingAndDiscontinuedOperations contextRef="OneD">3.91</in-capmkt:BasicEarningsLossPerShareFromContinuingAndDiscontinuedOperations>
            </xbrli:xbrl>
            """.trimIndent()
        val nbfc = assertNotNull(XbrlParser.parse(nbfcXml))
        assertEquals(93_418_100_000.0, nbfc.revenue)
        assertEquals(18_318_800_000.0, nbfc.profit)
        assertEquals(3.91, nbfc.eps)
    }

    @Test fun `returns null without a quarterly context`() {
        assertNull(XbrlParser.parse("<xbrl></xbrl>"))
    }
}
