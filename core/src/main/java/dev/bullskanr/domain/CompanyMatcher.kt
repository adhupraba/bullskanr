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

    val aliases: List<String> =
        buildSet {
            if (generic) {
                // The legal name minus "Limited" ("Oil And Natural Gas Corporation") is specific enough.
                legalName(companyName).takeIf { !it.equals(short, ignoreCase = true) }?.let(::add)
            } else {
                add(short)
            }
            extraAliases.map { it.trim() }.filter { it.length >= 3 }.forEach { add(it) }
        }.filter { it.length >= 3 }

    private fun bounded(s: String) = """(?<![\p{L}\p{N}])${Regex.escape(s)}(?![\p{L}\p{N}])"""

    private val patterns =
        buildList {
            aliases.forEach { add(Regex(bounded(it), RegexOption.IGNORE_CASE)) }
            // Tickers ("HDFCBANK", "RELIANCE") only count in capitals; otherwise "reliance on imports" would match.
            // A generic name has nothing else, so its shorter ticker ("ONGC") counts too.
            if (symbol.length >= MIN_TICKER || (generic && symbol.length >= MIN_GENERIC_TICKER)) add(Regex(bounded(symbol)))
        }

    /** Longer names that contain one of [aliases]: a match inside them is about someone else. */
    private val containers: List<Regex> =
        (KNOWN_LONGER_NAMES + otherNames.map(::shortName))
            .filter { c -> aliases.any { a -> c.length > a.length && Regex(bounded(a), RegexOption.IGNORE_CASE).containsMatchIn(c) } }
            .map { Regex(bounded(it), RegexOption.IGNORE_CASE) }

    fun matches(text: String): Boolean {
        val covered = containers.flatMap { c -> c.findAll(text).map { it.range }.toList() }
        return patterns.any { p -> p.findAll(text).any { m -> covered.none { m.range.first >= it.first && m.range.last <= it.last } } }
    }

    companion object {
        private const val MIN_TICKER = 5
        private const val MIN_GENERIC_TICKER = 3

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
            )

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
            name
                .trim()
                .replace(Regex("\\s+"), " ")
                .replace(legalSuffix, "")
                .trimEnd(',', '.')
                .trim()

        /** What to search news for: the short name, or the ticker when the name is too generic ("Oil And Natural Gas"). */
        fun searchQuery(
            name: String,
            symbol: String,
        ): String = shortName(name).let { if (isGeneric(it)) symbol else it }

        fun shortName(name: String): String {
            var n = name.trim().replace(Regex("\\s+"), " ").replace(leadingThe, "")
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
