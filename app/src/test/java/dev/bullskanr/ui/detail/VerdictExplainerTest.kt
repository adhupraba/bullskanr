package dev.bullskanr.ui.detail

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VerdictExplainerTest {
    private val reasons =
        mapOf("fundamentals" to listOf("Q2 FY27: revenue ₹55,992 cr (+16% YoY), profit ₹17,312 cr (+21% YoY)"))

    @Test fun `a buy names its two strongest reasons, what holds it back, and confidence`() {
        val why =
            VerdictExplainer.explain(
                contributions = mapOf("fundamentals" to 0.34, "macro" to 0.14, "news" to -0.05, "regime" to 0.01),
                reasons = reasons,
                confidence = 0.73,
                newsCoverage = 0.99,
            )
        assertEquals(
            listOf(
                "Mainly because its latest quarterly results are strong (profit +21% on a year ago) and " +
                    "world events (oil, rupee, rates, trade) favour its sector.",
                "Holding it back: recent news about the company is mostly bad.",
                "Confidence is high (73%).",
            ),
            why,
        )
    }

    @Test fun `a negative verdict leads with the negatives and notes unread news`() {
        val why =
            VerdictExplainer.explain(
                contributions = mapOf("fundamentals" to -0.31, "macro" to -0.14, "news" to 0.05),
                reasons = emptyMap(),
                confidence = 0.5,
                newsCoverage = 0.7,
            )
        assertTrue(why[0].startsWith("Mainly because its latest quarterly results are weak and world events"))
        assertEquals("On the plus side, recent news about the company is mostly good.", why[1])
        assertEquals("Confidence is moderate (50%), partly because some recent news hasn't been read yet.", why[2])
    }

    @Test fun `no contributions means no explanation`() {
        assertTrue(VerdictExplainer.explain(null, emptyMap(), 0.8, 1.0).isEmpty())
        assertEquals(
            listOf("Confidence is low (30%), so treat this as a weak signal."),
            VerdictExplainer.explain(mapOf("news" to 0.0), emptyMap(), 0.3, 1.0),
        )
    }
}
