package dev.bullskanr.domain

/**
 * Decides whether a headline is about a given company.
 * Uses the company name without legal suffixes or a leading "The" ("The Federal Bank Limited" → "Federal Bank") plus
 * user aliases. A name inside a longer known name doesn't count: "Bank of India" in "Reserve Bank of India" is another
 * institution. A name made only of commodity words ("Oil And Natural Gas") is too generic to match by itself, so
 * such a company needs its ticker, an alias or its full name in the text (SCORE-09).
 *
 * @param otherNames names of the other tracked companies, also treated as longer names that can contain this one.
 */
class CompanyMatcher(
    symbol: String,
    companyName: String,
    extraAliases: List<String> = emptyList(),
    otherNames: List<String> = emptyList(),
) {
    private val short = shortName(companyName)
    private val generic = isGeneric(short)
    private val ambiguousWord = !generic && isAmbiguousWord(short)
    private val isAmbiguousShort = ambiguousWord && short.length >= MIN_ALIAS_CHARS
    private val cleanedExtras = extraAliases.map(::normalizeWhitespace).filter { it.length >= MIN_ALIAS_CHARS }

    /** Capitalized variant pattern so all-caps DB names ("ETERNAL LIMITED") still match Title-Case ("Eternal"). */
    private val ambiguousForms: String =
        if (!isAmbiguousShort) {
            ""
        } else {
            titledWord(short).let { titled -> "${Regex.escape(titled)}|${Regex.escape(titled.uppercase())}" }
        }

    val aliases: List<String> =
        buildSet {
            if (generic) {
                // The legal name minus "Limited" ("Oil And Natural Gas Corporation") is specific enough.
                legalName(companyName).takeIf { !it.equals(short, ignoreCase = true) }?.let(::add)
            } else {
                add(short)
            }
            addAll(cleanedExtras)
        }.filter { it.length >= MIN_ALIAS_CHARS }

    private fun wordBounded(
        regexFragment: String,
        blockForeignExchange: Boolean = false,
    ): String {
        // Reject foreign exchange suffixes (.MI, .OL, .L) on tickers/short acronyms while still allowing .NS/.BO.
        val trailing =
            if (blockForeignExchange) {
                """(?![\p{L}\p{N}]|\.(?!(?:NS|BO)(?![\p{L}\p{N}]))[A-Za-z][A-Za-z]?[A-Za-z]?(?![\p{L}\p{N}]))"""
            } else {
                WORD_END_BOUNDARY
            }
        return "$WORD_START_BOUNDARY$regexFragment$trailing"
    }

    private fun bounded(
        s: String,
        blockForeignExchange: Boolean = false,
    ): String = wordBounded(Regex.escape(s), blockForeignExchange)

    private fun aliasPattern(alias: String): Regex =
        if (isAcronym(alias)) {
            Regex(bounded(alias, blockForeignExchange = true))
        } else {
            Regex(bounded(alias), RegexOption.IGNORE_CASE)
        }

    private val bareAmbiguousPattern: Regex? =
        if (isAmbiguousShort) Regex(wordBounded("(?:$ambiguousForms)", blockForeignExchange = true)) else null

    private val patterns =
        buildList {
            if (ambiguousWord) {
                if (isAmbiguousShort) {
                    // Explicit corporate forms ("Eternal Ltd", "Eternal Limited") count without extra market context.
                    add(Regex(wordBounded("""(?:$ambiguousForms)\s+(?:Ltd|LTD|ltd|Limited|LIMITED)""")))
                }
                cleanedExtras.mapTo(this, ::aliasPattern)
            } else {
                aliases.mapTo(this, ::aliasPattern)
            }
            // Tickers ("HDFCBANK", "RELIANCE") only count in capitals; otherwise "reliance on imports" would match.
            // A generic or ambiguous single-word company name also allows its shorter ticker ("ONGC", "ETERNAL").
            if (symbol.length >= MIN_TICKER || ((generic || ambiguousWord) && symbol.length >= MIN_GENERIC_TICKER)) {
                add(Regex(bounded(symbol, blockForeignExchange = true)))
            }
        }

    /** Longer names that contain one of [aliases]: a match inside them is about someone else. */
    private val containers: List<Regex> =
        buildList {
            (KNOWN_LONGER_NAMES + otherNames.map(::shortName))
                .filter { c -> aliases.any { a -> c.length > a.length && Regex(bounded(a), RegexOption.IGNORE_CASE).containsMatchIn(c) } }
                .mapTo(this) { Regex(bounded(it), RegexOption.IGNORE_CASE) }
            if (isAmbiguousShort) {
                // Other corporate entities ("Eternal Beauty Holdings", "Eternal Beauty Private Limited") carry 1-2 extra
                // capitalized words between the company's word and the corporate designator.
                val extraWord = """\s+(?:&\s+)?(?!Limited\b|Ltd\.?\b|Private\b|Pvt\.?\b)[A-Z][\p{L}.-]+"""
                add(Regex(wordBounded("""(?:$ambiguousForms)$extraWord(?:$extraWord)?\s+$CORP_SUFFIX""")))
            }
        }

    fun matches(text: String): Boolean {
        val covered = containers.flatMap { c -> c.findAll(text).map { it.range }.toList() }

        fun hasUncoveredMatch(p: Regex) = p.findAll(text).any { m -> covered.none { m.range.first >= it.first && m.range.last <= it.last } }
        if (patterns.any(::hasUncoveredMatch)) return true
        return bareAmbiguousPattern != null &&
            MARKET_CONTEXT.containsMatchIn(text) &&
            hasUncoveredMatch(bareAmbiguousPattern)
    }

    companion object {
        private const val MIN_ALIAS_CHARS = 3
        private const val MIN_ACRONYM_LEN = 2
        private const val MIN_TICKER = 5
        private const val MIN_GENERIC_TICKER = 3
        private const val MAX_ACRONYM_LEN = 4
        private const val WORD_START_BOUNDARY = """(?<![\p{L}\p{N}])"""
        private const val WORD_END_BOUNDARY = """(?![\p{L}\p{N}])"""
        private const val CORP_SUFFIX =
            """(?:(?:Private|Pvt\.?)\s+(?:Limited|Ltd\.?)|Private\s+Ltd\.?|Pvt\.?\s+Limited|Limited|Ltd\.?|Holdings?|Inc\.?|Corp\.?|Corporation|LLC|PLC|GmbH|SpA|Ventures?|Enterprises?|Group|Global|Worldwide|International)"""
        private val whitespaceRe = Regex("\\s+")

        private val suffixes =
            Regex(
                """(?:\b(?:limited|ltd\.?|private|pvt\.?|corporation|corp\.?|company|co\.?)|\(india\))\s*$""",
                RegexOption.IGNORE_CASE,
            )
        private val legalSuffix = Regex("""\s*\b(?:limited|ltd\.?)\s*$""", RegexOption.IGNORE_CASE)
        private val leadingThe = Regex("""^the\s+""", RegexOption.IGNORE_CASE)

        /** Institutions whose names contain listed companies' names. */
        private val KNOWN_LONGER_NAMES =
            listOf(
                "Reserve Bank of India",
                "State Bank of India",
                "Central Bank of India",
                "South Indian Bank",
                "Indian Overseas Bank",
                "Small Industries Development Bank of India",
                "Export-Import Bank of India",
                "INEC Rivers REC",
                "REC TD",
                "REC Silicon",
                "REC Solar",
                "REC Agreements",
                "REC Agreement",
                "Renewable Energy Certificate",
            )

        /** Ordinary English adjectives/nouns used alone as company names, so casual prose isn't mistaken for the stock. */
        private val ambiguousSingleWords =
            setOf(
                "eternal",
                "prime",
                "premier",
                "supreme",
                "sterling",
                "precision",
                "standard",
                "national",
                "united",
                "universal",
                "excel",
                "prestige",
            )

        // Excludes ordinary verbs/nouns like "market", "hold", "buy", "sell", "fall", "trade" that appear in non-stock prose.
        private val MARKET_CONTEXT =
            Regex(
                """\b(?:stock|stocks|share|shares|share\s+price|nse|bse|nifty|sensex|equity|market\s+cap|dividend|results|profit|revenue|margin|earnings|quarter|quarterly|q[1-4]|fy\d+|brokerage|analyst|target\s+price|ipo|sebi|rally|rallies|surge|surges|jump|jumps|slump|slumps|gainers|losers|valuation|ebitda|capex|buyback|split|bonus|listing|watchlist|trade\s+spotlight|order\s+win|ltd\.?|limited)\b""",
                RegexOption.IGNORE_CASE,
            )

        private fun normalizeWhitespace(s: String): String = s.trim().replace(whitespaceRe, " ")

        private fun titledWord(s: String): String = s.lowercase().replaceFirstChar { it.uppercaseChar() }

        private fun isAcronym(s: String): Boolean =
            s.length in MIN_ACRONYM_LEN..MAX_ACRONYM_LEN &&
                s.none { it.isWhitespace() || it.isLowerCase() } &&
                s.any { it.isUpperCase() }

        private fun isAmbiguousWord(short: String): Boolean = !short.contains(' ') && short.lowercase() in ambiguousSingleWords

        /** Words that name a commodity or an industry, not a company. */
        private val commodityWords =
            setOf(
                "oil",
                "and",
                "&",
                "natural",
                "gas",
                "petroleum",
                "energy",
                "power",
                "coal",
                "steel",
                "metal",
                "metals",
                "gold",
                "silver",
                "copper",
                "zinc",
                "aluminium",
                "cement",
                "sugar",
                "tea",
                "chemicals",
                "fertilisers",
                "fertilizers",
                "of",
                "the",
            )

        /** True when every word of [name] is a commodity word, so the name appears in market headlines all the time. */
        fun isGeneric(name: String): Boolean =
            name
                .lowercase()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
                .all { it in commodityWords }

        private fun legalName(name: String): String =
            normalizeWhitespace(name)
                .replace(legalSuffix, "")
                .trimEnd(',', '.')
                .trim()

        /**
         * What to search news for: the short name, full legal name for acronyms or ambiguous single words ("REC Limited",
         * "NHPC Limited", "Eternal Limited"), or ticker when generic.
         */
        fun searchQuery(
            name: String,
            symbol: String,
        ): String {
            val short = shortName(name)
            if (isGeneric(short)) return symbol
            if (isAcronym(short)) {
                val cleaned = normalizeWhitespace(name)
                return if (cleaned.equals(short, ignoreCase = true)) symbol else cleaned
            }
            if (isAmbiguousWord(short)) {
                val cleaned = normalizeWhitespace(name)
                if (cleaned.equals(short, ignoreCase = true)) return symbol
                return if (cleaned.none { it.isLowerCase() }) {
                    cleaned.split(' ').joinToString(" ", transform = ::titledWord)
                } else {
                    cleaned
                }
            }
            return short
        }

        /**
         * Google News query expression (without trailing `when:Nd`). Disambiguates short acronyms ("REC") and
         * common dictionary words ("Eternal") with corporate/exchange terms without repeating terms equal to the short name.
         */
        fun googleNewsQuery(
            name: String,
            symbol: String,
        ): String {
            val short = shortName(name)
            if (isGeneric(short)) return "\"$symbol\""
            val ambiguous = isAmbiguousWord(short)
            if (isAcronym(short) || ambiguous) {
                val queryShort = if (ambiguous) titledWord(short) else short
                val terms =
                    buildList {
                        add("\"$queryShort Ltd\"")
                        add("\"$queryShort Limited\"")
                        if (!symbol.equals(queryShort, ignoreCase = true) && symbol.length >= MIN_GENERIC_TICKER) {
                            add("\"$symbol\"")
                        }
                        add("\"share price\"")
                        add("stock")
                        add("shares")
                        if (!queryShort.equals("NSE", ignoreCase = true)) add("NSE")
                        if (!queryShort.equals("BSE", ignoreCase = true)) add("BSE")
                    }.joinToString(" OR ")
                return "\"$queryShort\" ($terms)"
            }
            return "\"$short\""
        }

        fun shortName(name: String): String {
            var n = normalizeWhitespace(name).replace(leadingThe, "")
            repeat(3) {
                n =
                    n
                        .replace(suffixes, "")
                        .trim()
                        .trimEnd(',', '.', '&')
                        .trim()
            }
            return n.ifEmpty { name.trim() }
        }
    }
}
