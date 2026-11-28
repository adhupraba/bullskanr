package dev.bullskanr.ui.detail

/**
 * Turns a verdict's score contributions into two or three plain sentences ("Why Buy?"): what pushes it, what holds
 * it back, and how sure the model is. Pure, so it is unit-tested directly.
 */
object VerdictExplainer {
    /** Contributions smaller than this don't move the verdict and aren't mentioned. */
    private const val MATTERS = 0.02
    private const val FORCES = "oil, rupee, rates, trade"
    private val profitGrowth = Regex("""profit [^()]*\(([+-]?\d+(?:\.\d+)?%) YoY\)""")

    fun explain(
        contributions: Map<String, Double>?,
        reasons: Map<String, List<String>>,
        confidence: Double,
        newsCoverage: Double,
    ): List<String> {
        if (contributions.isNullOrEmpty()) return emptyList()
        val total = contributions.values.sum()
        val up =
            contributions
                .filterValues { it > MATTERS }
                .entries
                .sortedByDescending { it.value }
                .map { it.key }
        val down =
            contributions
                .filterValues { it < -MATTERS }
                .entries
                .sortedBy { it.value }
                .map { it.key }
        val (main, against) = if (total >= 0) up to down else down to up
        val sentences = mutableListOf<String>()
        if (main.isNotEmpty()) {
            sentences += "Mainly because " + joinPhrases(main.take(2).map { phrase(it, positive = total >= 0, reasons) }) + "."
        }
        if (against.isNotEmpty()) {
            val lead = if (total >= 0) "Holding it back: " else "On the plus side, "
            sentences += lead + phrase(against.first(), positive = total < 0, reasons) + "."
        }
        sentences += confidenceSentence(confidence, newsCoverage)
        return sentences
    }

    /** "a", "a and b", "a, b and c". */
    private fun joinPhrases(parts: List<String>): String {
        if (parts.size == 1) return parts[0]
        return parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    }

    private fun phrase(
        component: String,
        positive: Boolean,
        reasons: Map<String, List<String>>,
    ): String =
        when (component) {
            "fundamentals" -> {
                val growth = reasons["fundamentals"]?.firstOrNull()?.let { profitGrowth.find(it)?.groupValues?.get(1) }
                val fact = growth?.let { " (profit $it on a year ago)" }.orEmpty()
                (if (positive) "its latest quarterly results are strong" else "its latest quarterly results are weak") + fact
            }

            "news" -> {
                if (positive) "recent news about the company is mostly good" else "recent news about the company is mostly bad"
            }

            "macro" -> {
                if (positive) "world events ($FORCES) favour its sector" else "world events ($FORCES) weigh on its sector"
            }

            "regime" -> {
                if (positive) "the overall market mood is supportive" else "the overall market mood is nervous"
            }

            "insider" -> {
                if (positive) "insiders have been buying shares" else "insiders have been selling shares"
            }

            "ownership" -> {
                if (positive) "promoters have been adding to their stake" else "promoter holding is falling or pledged"
            }

            else -> {
                component
            }
        }

    private fun confidenceSentence(
        confidence: Double,
        newsCoverage: Double,
    ): String {
        val pct = "%.0f%%".format(confidence * 100)
        val unreadNote = if (newsCoverage < 0.9) ", partly because some recent news hasn't been read yet" else ""
        return when {
            confidence >= 0.7 -> "Confidence is high ($pct)$unreadNote."
            confidence >= 0.45 -> "Confidence is moderate ($pct)$unreadNote."
            else -> "Confidence is low ($pct)$unreadNote, so treat this as a weak signal."
        }
    }
}
