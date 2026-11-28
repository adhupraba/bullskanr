package dev.bullskanr.domain

/**
 * Decides whether a generic outlet headline is about a given company.
 * Uses the company name without legal suffixes ("Infosys Limited" → "Infosys") plus user aliases.
 */
class CompanyMatcher(
    symbol: String,
    companyName: String,
    extraAliases: List<String> = emptyList(),
) {
    val aliases: List<String> =
        buildSet {
            add(shortName(companyName))
            extraAliases.map { it.trim() }.filter { it.length >= 3 }.forEach { add(it) }
        }.filter { it.length >= 3 }

    private fun bounded(s: String) = """(?<![\p{L}\p{N}])${Regex.escape(s)}(?![\p{L}\p{N}])"""

    private val patterns =
        buildList {
            aliases.forEach { add(Regex(bounded(it), RegexOption.IGNORE_CASE)) }
            // Tickers ("HDFCBANK", "RELIANCE") only count in capitals; otherwise "reliance on imports" would match.
            if (symbol.length >= 5) add(Regex(bounded(symbol)))
        }

    fun matches(text: String): Boolean = patterns.any { it.containsMatchIn(text) }

    companion object {
        private val suffixes =
            Regex(
                """(?:\b(?:limited|ltd\.?|private|pvt\.?|corporation|corp\.?|company|co\.?)|\(india\))\s*$""",
                RegexOption.IGNORE_CASE,
            )

        fun shortName(name: String): String {
            var n = name.trim().replace(Regex("\\s+"), " ")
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
