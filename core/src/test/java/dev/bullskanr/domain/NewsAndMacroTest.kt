@file:Suppress("ktlint:standard:max-line-length") // provider JSON fixtures read best on one line

package dev.bullskanr.domain

import dev.bullskanr.domain.engine.Horizon
import dev.bullskanr.domain.macro.MacroFactor
import dev.bullskanr.domain.macro.MacroScorer
import dev.bullskanr.domain.macro.MacroShock
import dev.bullskanr.domain.macro.Persistence
import dev.bullskanr.domain.macro.RegimeInputs
import dev.bullskanr.domain.macro.RegimeScorer
import dev.bullskanr.domain.news.SourceTier
import dev.bullskanr.domain.news.StoryClusterer
import dev.bullskanr.domain.news.TagPriority
import dev.bullskanr.domain.news.WatchWords
import dev.bullskanr.ml.tagger.MacroParse
import dev.bullskanr.ml.tagger.MacroParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NewsAndMacroTest {
    private val config = TestConfig.load()
    private val now = 1_795_700_000_000L
    private val hour = 3_600_000L

    // ── config ──
    @Test fun `shipped config is valid`() {
        for (h in Horizon.entries) {
            val w = config.profile(h).weights
            assertEquals(1.0, w.fundamentals + w.news + w.insider + w.ownership + w.macro + w.regime, 1e-9, "weights $h")
        }
        config.exposures.keys.forEach { assertTrue(it in Sectors.buckets, "unknown sector $it") }
        (config.exposures.values.flatMap { it.keys } + config.defaultExposure.keys).forEach {
            assertTrue(MacroFactor.fromWire(it) != null, "unknown factor $it")
        }
    }

    // ── clustering ──
    private val infy = StoryClusterer.companyTokens(listOf("Infosys Limited", "Infosys", "INFY"))

    private fun t(s: String) = StoryClusterer.tokens(s, infy)

    @Test fun `same story from different outlets clusters`() {
        val a = t("Infosys becomes the first organisation worldwide to reach CMMI AI Maturity Level 5")
        val b = t("Infosys Becomes World's First Company to Achieve CMMI AI Maturity Level 5; Shares Rise 2.77%")
        val c = t("Infosys first to reach CMMI AI Maturity Level 5")
        assertTrue(StoryClusterer.similar(a, b))
        assertTrue(StoryClusterer.similar(a, c))
    }

    @Test fun `different stories about the same company stay separate`() {
        assertFalse(
            StoryClusterer.similar(
                t("Infosys Q2 profit rises 6% YoY, beats estimates"),
                t("Infosys H-1B approvals jump eightfold in North Texas"),
            ),
        )
        assertFalse(
            StoryClusterer.similar(t("Infosys rallies Wednesday, outperforms market"), t("Infosys CFO resigns citing personal reasons")),
        )
    }

    // ── priority / tiers ──
    @Test fun `filings first, real events before price narration, recency matters`() {
        fun p(
            title: String,
            tier: Double = 0.8,
            ageH: Long = 2,
            filing: Boolean = false,
        ) = TagPriority.priority(title, tier, 1, now - ageH * hour, now, namesCompany = true, isFiling = filing, isMacro = false)
        assertTrue(p("Board meeting outcome", 1.0, filing = true) > p("Infosys Q2 profit beats estimates"))
        assertTrue(p("Infosys Q2 profit beats estimates", ageH = 96) > p("Infosys shares rise 2.4% today, outperforms market", ageH = 1))
        assertTrue(p("Infosys wins $1.5 bn order", ageH = 2) > p("Infosys wins $1.5 bn order", ageH = 120))
    }

    @Test fun `source tiers`() {
        assertEquals(1.0, SourceTier.of("NSE filing · Updates", isFiling = true))
        assertEquals(0.8, SourceTier.of("Google News · Business Standard"))
        assertEquals(0.3, SourceTier.of("Google News · MarketsMojo"))
        assertEquals(0.5, SourceTier.of("Google News · Some Local Site"))
    }

    @Test fun `well-known outlets are major however the feed spells them`() {
        val major =
            listOf(
                "Google News · Reuters",
                "Google News · The Economic Times",
                "Google News · ETMarkets.com",
                "Google News · ETAuto.com",
                "Google News · ET Now",
                "Google News · Mint",
                "Google News · Moneycontrol.com",
                "Google News · CNBCTV18",
                "CNBC-TV18",
                "Google News · NDTV Profit",
                "Google News · Hindustan Times",
                "Google News · The Hindu",
                "BusinessLine",
                "Google News · The Indian Express",
                "Google News · India Today",
                "Google News · Deccan Herald",
                "Google News · ThePrint",
                "Google News · Firstpost",
                "Google News · News18",
                "Google News · Zee Business",
                "Google News · Press Trust of India",
                "Google News · ANI News",
                "Google News · Bloomberg.com",
                "Google News · Financial Times",
                "Google News · The Wall Street Journal",
                "Google News · Barron's",
                "Google News · CNN",
                "Google News · BBC",
                "Google News · Al Jazeera",
                "Google News · The Guardian",
                "Google News · Associated Press",
                "Google News · Nikkei Asia",
                "Google News · South China Morning Post",
                "NewsData · economictimes_indiatimes",
                "NewsData · livemint",
                "NewsData · business-standard",
                "NewsData · thehindubusinessline",
            )
        major.forEach { assertEquals(SourceTier.MAJOR, SourceTier.of(it), it) }
        assertEquals(SourceTier.OFFICIAL, SourceTier.of("Google News · Press Information Bureau"))
        assertEquals(SourceTier.OFFICIAL, SourceTier.of("Google News · SEBI"))
        // Whole words only: "PTI" isn't in "Optimize", "Mint" isn't in "Mintlify", "CNN" isn't in "CNNews Daily".
        assertEquals(SourceTier.UNKNOWN, SourceTier.of("Google News · Optimize IAS"))
        assertEquals(SourceTier.UNKNOWN, SourceTier.of("Google News · Mintlify Digest"))
        assertEquals(SourceTier.UNKNOWN, SourceTier.of("Google News · CNNews Daily"))
        // Automated stock pages and aggregators stay low even when they carry a known brand.
        assertEquals(SourceTier.LOW, SourceTier.of("Google News · Yahoo Finance"))
        assertEquals(SourceTier.LOW, SourceTier.of("Google News · MarketWatch"))
    }

    @Test fun `watch words catch geopolitics but not options posts`() {
        assertTrue(WatchWords.matches("US imposes 50% tariff on Indian goods"))
        assertTrue(WatchWords.matches("Missile attack on Gulf shipping lanes, crude spikes"))
        assertFalse(WatchWords.matches("Rs 1,200 calls on Infosys see heavy activity at strike"))
    }

    // ── sectors ──
    @Test fun `NSE industries map to exposure buckets`() {
        assertEquals("IT", Sectors.bucket("Computers - Software"))
        assertEquals("REFINING_OMC", Sectors.bucket("Refineries"))
        assertEquals("BANK", Sectors.bucket("Banks"))
        assertEquals("NBFC", Sectors.bucket("Housing Finance"))
        assertEquals("PAINTS_CHEM", Sectors.bucket("Paints/Varnishes"))
        assertEquals("OTHER", Sectors.bucket(""))
    }

    // ── macro ──
    private fun shock(
        f: MacroFactor,
        dir: Double,
        ageH: Long = 6,
        mag: Double = 0.8,
        p: Persistence = Persistence.TRANSIENT,
        sectors: List<String> = emptyList(),
    ) = MacroShock(now - ageH * hour, f, dir, mag, 0.9, 1.0, p, sectors, "test", "Reuters")

    private fun macro(
        sector: String,
        shocks: List<MacroShock>,
    ) = MacroScorer.score(sector, shocks, config::exposure, now, 3.0, 20.0)

    @Test fun `oil spike hurts refiners and airlines, helps upstream`() {
        val oil = listOf(shock(MacroFactor.CRUDE_OIL, 1.0))
        assertTrue(macro("AIRLINES_TRAVEL", oil).score < -0.5)
        assertTrue(macro("REFINING_OMC", oil).score < 0)
        assertTrue(macro("OIL_GAS_UPSTREAM", oil).score > 0.4)
    }

    @Test fun `visa tightening hurts IT, weak rupee helps IT`() {
        assertTrue(macro("IT", listOf(shock(MacroFactor.US_VISA_RESTRICTION, 1.0))).score < -0.3)
        assertTrue(macro("IT", listOf(shock(MacroFactor.INR_STRENGTH, -1.0))).score > 0.3)
    }

    @Test fun `transient shocks fade fast, lasting ones persist`() {
        val fresh = macro("IT", listOf(shock(MacroFactor.US_VISA_RESTRICTION, 1.0, ageH = 2)))
        val oldTransient = macro("IT", listOf(shock(MacroFactor.US_VISA_RESTRICTION, 1.0, ageH = 240)))
        val oldLasting = macro("IT", listOf(shock(MacroFactor.US_VISA_RESTRICTION, 1.0, ageH = 240, p = Persistence.LASTING)))
        assertTrue(kotlin.math.abs(oldTransient.score) < kotlin.math.abs(fresh.score) / 5)
        assertTrue(kotlin.math.abs(oldLasting.score) > kotlin.math.abs(oldTransient.score) * 5)
    }

    @Test fun `the same move reported many times counts once`() {
        val one = macro("NBFC", listOf(shock(MacroFactor.RATES_INDIA, 1.0)))
        val five = macro("NBFC", List(5) { shock(MacroFactor.RATES_INDIA, 1.0) })
        assertEquals(one.score, five.score, 1e-12)
        assertTrue(five.reasons.first().contains("5 stories"), five.reasons.toString())
    }

    @Test fun `one story per force scores exactly as before`() {
        val decay = kotlin.math.exp(-kotlin.math.ln(2.0) * (6.0 / 24) / 3.0)
        val c = config.exposure("NBFC", "rates_india") * 1.0 * 0.8 * 0.9 * 1.0 * decay
        assertEquals(kotlin.math.tanh(c * 1.5), macro("NBFC", listOf(shock(MacroFactor.RATES_INDIA, 1.0))).score, 1e-12)
    }

    @Test fun `different forces add up`() {
        val rates = shock(MacroFactor.RATES_INDIA, 1.0)
        val riskOff = shock(MacroFactor.GLOBAL_RISK_OFF, 1.0)
        val both = macro("NBFC", listOf(rates, riskOff)).score
        assertTrue(both < macro("NBFC", listOf(rates)).score)
        assertTrue(both < macro("NBFC", listOf(riskOff)).score)
    }

    @Test fun `opposite reports about the same force offset each other`() {
        val up = shock(MacroFactor.CRUDE_OIL, 1.0)
        val down = shock(MacroFactor.CRUDE_OIL, -1.0)
        assertEquals(0.0, macro("AIRLINES_TRAVEL", listOf(up, down)).score, 1e-9)
    }

    @Test fun `a busy news day does not pin every sector at the limit, so the sector matters`() {
        val day =
            List(8) { shock(MacroFactor.RATES_INDIA, 1.0) } +
                List(8) { shock(MacroFactor.GLOBAL_RISK_OFF, 1.0) } +
                List(6) { shock(MacroFactor.FII_FLOWS, 1.0) }
        val nbfc = macro("NBFC", day).score
        val other = macro("OTHER", day).score
        assertTrue(kotlin.math.abs(nbfc) < 0.9 && kotlin.math.abs(other) < 0.9, "nbfc=$nbfc other=$other")
        assertTrue(nbfc < other - 0.1, "rate-sensitive lenders should be hit harder: nbfc=$nbfc other=$other")
    }

    @Test fun `sector policy only hits the named sectors`() {
        val pli = listOf(shock(MacroFactor.SECTOR_POLICY, 1.0, sectors = listOf("CAPITAL_GOODS")))
        assertTrue(macro("CAPITAL_GOODS", pli).score > 0.3)
        assertTrue(
            macro("CAPITAL_GOODS", pli).reasons.first().startsWith("▲ sector policy: "),
            macro("CAPITAL_GOODS", pli).reasons.toString(),
        )
        assertEquals(0.0, macro("BANK", pli).score)
    }

    @Test fun `fear regime is negative, calm rising market positive`() {
        assertTrue(
            RegimeScorer
                .score(
                    RegimeInputs(vix = 26.0, vixChange5d = 0.4, nifty20dReturn = -0.06, niftyDrawdown = 0.12, fiiNet5dCrore = -18_000.0),
                ).score <
                -0.6,
        )
        assertTrue(
            RegimeScorer
                .score(
                    RegimeInputs(vix = 12.5, vixChange5d = -0.1, nifty20dReturn = 0.04, niftyDrawdown = 0.01, fiiNet5dCrore = 9_000.0),
                ).score >
                0.4,
        )
        assertEquals(0.0, RegimeScorer.score(RegimeInputs()).evidence)
    }

    @Test fun `macro parser handles runtime junk and drops unknown factors`() {
        val raw = """{"{"factors":[{"factor":"crude_oil","direction":0.9,"magnitude":0.7},{"factor":"moon","direction":1,"magnitude":1}],"persistence":"transient","credibility":0.9,"india_relevance":0.8}}"""
        val tag = assertIs<MacroParse.Ok>(MacroParser.parse(raw)).tag
        assertEquals(1, tag.factors.size)
        assertEquals(MacroFactor.CRUDE_OIL, tag.factors[0].factor)
        assertEquals(Persistence.TRANSIENT, tag.persistence)
        assertIs<MacroParse.Failed>(MacroParser.parse("""{"factors":[]}"""))
    }
}
