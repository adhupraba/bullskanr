package dev.bullskanr.domain.news

/**
 * How much a story's source is trusted, from its outlet name ("Google News · Business Standard", "NewsData · livemint",
 * "Reuters"). Official sources and major, well-known outlets are trusted on their own; any other outlet needs a second
 * one to carry the story before it counts ([NewsTrust.counts]). Major and official names match whole words, so "PTI"
 * doesn't match "Optimize" and "Mint" doesn't match "Mintlify".
 */
object SourceTier {
    /** Declared first: [official] and [major] are normalised with it while the object initialises. */
    private val nonWord = Regex("[^a-z0-9]+")

    /** Regulators and government sources. */
    private val official =
        listOf(
            "rbi",
            "reserve bank of india",
            "sebi",
            "securities and exchange board of india",
            "press information bureau",
            "pib",
            "ministry of finance",
        ).map(::words)

    /** Major, well-known outlets: Indian business and national press, wires, and global news and finance outlets. */
    private val major =
        listOf(
            // Indian business press (incl. the Economic Times' trade sites and common domain spellings).
            "economic times",
            "economictimes",
            "indiatimes",
            "et markets",
            "etmarkets",
            "et now",
            "etnow",
            "et prime",
            "etprime",
            "etauto",
            "etenergyworld",
            "ettelecom",
            "etbfsi",
            "etretail",
            "ethealthworld",
            "etinfra",
            "etcfo",
            "etrealty",
            "ettech",
            "mint",
            "livemint",
            "business standard",
            "businessline",
            "hindu businessline",
            "thehindubusinessline",
            "financial express",
            "financialexpress",
            "moneycontrol",
            "cnbc",
            "cnbctv18",
            "ndtv",
            "ndtvprofit",
            "bqprime",
            "bloombergquint",
            "business today",
            "businesstoday",
            "zee business",
            "zeebiz",
            "businessworld",
            "business world",
            "forbes india",
            "fortune india",
            "business insider",
            "outlook business",
            "outlook money",
            "moneylife",
            "inc42",
            "yourstory",
            "entrackr",
            "the ken",
            "vccircle",
            "the morning context",
            // Indian national press and broadcasters.
            "the hindu",
            "thehindu",
            "times of india",
            "timesofindia",
            "toi",
            "hindustan times",
            "hindustantimes",
            "indian express",
            "indianexpress",
            "new indian express",
            "newindianexpress",
            "india today",
            "indiatoday",
            "deccan herald",
            "deccanherald",
            "deccan chronicle",
            "the tribune",
            "tribune india",
            "tribuneindia",
            "the telegraph",
            "telegraph india",
            "telegraphindia",
            "the statesman",
            "news18",
            "firstpost",
            "theprint",
            "the print",
            "scroll",
            "the wire",
            "the quint",
            "thequint",
            "the federal",
            "times now",
            "timesnow",
            "wion",
            "aaj tak",
            "india tv",
            "zee news",
            "abp news",
            "abp live",
            "republic world",
            "dd news",
            "all india radio",
            "newsonair",
            "mid day",
            "free press journal",
            "dainik bhaskar",
            "dainik jagran",
            "amar ujala",
            "navbharat times",
            "lokmat",
            "manorama",
            "onmanorama",
            "mathrubhumi",
            "eenadu",
            "anandabazar",
            // News agencies.
            "reuters",
            "bloomberg",
            "press trust",
            "press trust of india",
            "pti",
            "ani",
            "ani news",
            "ians",
            "uni",
            "associated press",
            "ap news",
            "apnews",
            "afp",
            "agence france presse",
            "dow jones",
            "kyodo",
            "yonhap",
            // Global finance and business press.
            "financial times",
            "ft com",
            "wall street journal",
            "wsj",
            "barron s",
            "barrons",
            "the economist",
            "economist",
            "nikkei",
            "fortune",
            "forbes",
            "fox business",
            "axios",
            "politico",
            "s p global",
            "platts",
            "argus media",
            // Global general news.
            "cnn",
            "bbc",
            "the guardian",
            "guardian",
            "new york times",
            "nytimes",
            "washington post",
            "npr",
            "abc news",
            "cbs news",
            "nbc news",
            "sky news",
            "usa today",
            "los angeles times",
            "the independent",
            "al jazeera",
            "aljazeera",
            "dw",
            "deutsche welle",
            "france 24",
            "france24",
            "south china morning post",
            "scmp",
            "straits times",
            "channel newsasia",
            "cna",
            "japan times",
            "caixin",
            "korea herald",
            "gulf news",
            "khaleej times",
            "arab news",
            "the national",
            "dawn",
        ).map(::words)

    /**
     * Aggregators, broker and stock-tip sites, automated stock-move pages, social media. Matched as plain substrings
     * and checked before [major], so "Yahoo Finance" or "MarketWatch" stock pages stay low however they are spelled.
     */
    private val low =
        listOf(
            "marketsmojo",
            "kalkine",
            "tradingkey",
            "scanx",
            "stock titan",
            "sahi",
            "niftytrader",
            "investing.com",
            "marketwatch",
            "yahoo",
            "tradingview",
            "hdfc sky",
            "angel one",
            "5paisa",
            "groww",
            "dhan",
            "upstox",
            "motley",
            "simplywall",
            "telegram",
            "whatsapp",
            "twitter",
            "x.com",
            "reddit",
            "youtube",
            "blog",
        )

    /** Exchange filings and official sources (NSE, RBI, SEBI, PIB). */
    const val OFFICIAL = 1.0

    /** Major, well-known outlets and news agencies. */
    const val MAJOR = 0.8

    /** Any outlet we don't know. */
    const val UNKNOWN = 0.5

    /** Aggregators, broker blogs, social media. */
    const val LOW = 0.3

    fun of(
        source: String,
        isFiling: Boolean = false,
    ): Double {
        if (isFiling) return OFFICIAL
        val s = source.lowercase()
        val padded = " " + words(s) + " "
        return when {
            s.startsWith("nse filing") || official.any { " $it " in padded } -> OFFICIAL
            low.any { it in s } -> LOW
            major.any { " $it " in padded } -> MAJOR
            else -> UNKNOWN
        }
    }

    /** Lowercase words separated by single spaces: "Barron's" → "barron s", "ETMarkets.com" → "etmarkets com". */
    private fun words(s: String): String =
        s
            .lowercase()
            .split(nonWord)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
}
