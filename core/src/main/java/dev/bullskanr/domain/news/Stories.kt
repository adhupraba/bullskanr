package dev.bullskanr.domain.news

import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow

/**
 * Groups headlines about the same story (across outlets) so the on-device model reads each story once
 * and the scorer counts it once, with coverage as an importance signal.
 *
 * Similarity: overlap coefficient on content tokens, after removing stop words and the company's own name
 * (every headline about a stock shares it, so it carries no signal about *which* story).
 */
object StoryClusterer {
    const val WINDOW_MS = 72 * 3_600_000L
    const val MIN_OVERLAP = 0.6
    const val MIN_SHARED = 3

    private val stop =
        setOf(
            "a",
            "an",
            "the",
            "and",
            "or",
            "of",
            "to",
            "in",
            "on",
            "for",
            "at",
            "by",
            "with",
            "from",
            "as",
            "is",
            "are",
            "be",
            "its",
            "it",
            "this",
            "that",
            "after",
            "over",
            "into",
            "amid",
            "says",
            "said",
            "new",
            "news",
            "share",
            "shares",
            "stock",
            "stocks",
            "ltd",
            "limited",
            "inc",
            "co",
            "company",
            "today",
            "report",
            "reports",
            "update",
            "latest",
            "here",
            "what",
            "why",
            "how",
            "all",
            "you",
            "your",
            "will",
            "has",
            "have",
            "had",
            "was",
            "were",
            "than",
            "more",
            "up",
            "down",
            "india",
            "indian",
            "rs",
            "crore",
            "cr",
            "lakh",
            "per",
            "cent",
            "percent",
            "via",
        )

    /** Light normalisation: lowercase, strip punctuation, drop stop words, crude plural/tense stemming. */
    fun tokens(
        text: String,
        exclude: Set<String> = emptySet(),
    ): Set<String> =
        text
            .lowercase()
            .replace(Regex("[’'`]s\\b"), "")
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .asSequence()
            .filter { it.isNotBlank() }
            .map(::stem)
            .filter { it.length >= 2 && it !in stop && it !in exclude }
            .toSet()

    private fun stem(w: String): String =
        when {
            w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
            w.length > 4 && w.endsWith("ies") -> w.dropLast(3) + "y"
            w.length > 4 && w.endsWith("es") && !w.endsWith("ses") -> w.dropLast(2)
            w.length > 4 && w.endsWith("ed") -> w.dropLast(2)
            w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
            else -> w
        }

    /** Tokens of the company's name/aliases, removed before comparing headlines of that stock. */
    fun companyTokens(names: List<String>): Set<String> = names.flatMap { tokens(it) }.toSet()

    fun similar(
        a: Set<String>,
        b: Set<String>,
    ): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        val shared = a.count { it in b }
        if (shared < MIN_SHARED) return false
        return shared.toDouble() / min(a.size, b.size) >= MIN_OVERLAP
    }
}

/** Source quality tiers. Exchange filings are primary; aggregators and SEO sites rank lowest. */
object SourceTier {
    private val major =
        listOf(
            "reuters",
            "economic times",
            "economictimes",
            "the economic times",
            "mint",
            "livemint",
            "business standard",
            "businessline",
            "hindu businessline",
            "the hindu",
            "cnbc",
            "moneycontrol",
            "business today",
            "financial express",
            "ndtv profit",
            "bloomberg",
            "press trust",
            "pti",
            "times of india",
            "hindustan times",
            "the print",
            "rbi",
        )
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

    fun of(
        source: String,
        isFiling: Boolean = false,
    ): Double {
        if (isFiling) return 1.0
        val s = source.lowercase()
        return when {
            s.startsWith("nse filing") || s.startsWith("rbi") -> 1.0
            low.any { it in s } -> 0.3
            major.any { it in s } -> 0.8
            else -> 0.5
        }
    }
}

/** Orders the tagging queue. It never drops anything: priority only decides what the model reads first. */
object TagPriority {
    private val eventWords =
        Regex(
            "\\b(result|results|profit|loss|revenue|earnings|q[1-4]|order|contract|acqui|merger|demerger|stake|sebi|" +
                "pledge|upgrade|downgrade|target|guidance|outlook|buyback|dividend|bonus|split|promoter|resign|appoint|" +
                "fraud|probe|raid|default|penalty|ban|tariff|sanction|war|attack|rbi|repo|rate cut|rate hike|budget|gst|" +
                "fda|warning letter|recall|strike|shutdown|fire|explosion|block deal|bulk deal|qip|rights issue|ofs)",
            RegexOption.IGNORE_CASE,
        )
    private val narration =
        Regex(
            "(shares? (rise|rises|rose|fall|falls|fell|jump|jumps|surge|surges|gain|gains|slip|slips|drop|drops)\\b.*\\d+(\\.\\d+)?%|" +
                "outperforms? (the )?market|underperforms? (the )?market|moved? (up|down) by|day'?s (high|low)|" +
                "\\b(call|put)s?\\b.*\\bstrike\\b|technical (view|analysis)|stocks? to (buy|watch)|top gainers|top losers)",
            RegexOption.IGNORE_CASE,
        )

    fun eventBoost(title: String): Double =
        when {
            narration.containsMatchIn(title) -> 0.5
            eventWords.containsMatchIn(title) -> 2.0
            else -> 1.0
        }

    fun priority(
        title: String,
        tier: Double,
        coverage: Int,
        publishedAt: Long,
        nowMillis: Long,
        namesCompany: Boolean,
        isFiling: Boolean,
        isMacro: Boolean,
    ): Double {
        val ageHours = ((nowMillis - publishedAt) / 3_600_000.0).coerceAtLeast(0.0)
        val recency = 0.5.pow(ageHours / 72.0)
        val relevance = if (namesCompany || isFiling || isMacro) 1.0 else 0.5
        val base = tier * eventBoost(title) * relevance * (1 + ln(coverage.coerceAtLeast(1).toDouble()) / ln(2.0)) * recency
        return if (isFiling) base + 100 else base // important filings always first
    }
}

/** Headlines that justify an out-of-schedule check (hourly watcher). */
object WatchWords {
    private val re =
        Regex(
            "\\b(war|attack|missile|(air|drone|military|missile) strikes?|invasion|sanction|tariff|embargo|ban|blockade|" +
                "terror|coup|ceasefire|" +
                "emergency|rate (cut|hike)|repo rate|crash|plunge|circuit breaker|fraud|raid|default|insolven|bankrupt|" +
                "sebi (order|bars|bans)|downgrade|recall|warning letter|explosion|shutdown|resign)",
            RegexOption.IGNORE_CASE,
        )

    fun matches(title: String) = re.containsMatchIn(title)
}
