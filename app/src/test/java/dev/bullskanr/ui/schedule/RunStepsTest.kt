package dev.bullskanr.ui.schedule

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RunStepsTest {
    /** The 27 Nov 22:18 run as the app logged it. */
    private val log =
        """
        Price history: +0 days (0 still missing)
        Index history: +0 days (0 still missing)
        FII/DII flows: 2 rows
        News: 16 new items → 11 new stories (2 market-wide, 1 filings)
        Model: Cloudflare Workers AI · @cf/openai/gpt-oss-120b · queue 32 · batches of 15
        Hosted model stopped (quota): HTTP 429: AiError: AiError: you have used up your daily free allocation of 10,000 neurons, please upgrade to Cloudflare's Workers Paid plan
        Reading the remaining 32 on the phone
        Model: gemma-4-E4B-it-gpu.litertlm · GPU, init 10.3s · queue 32
        Tagging: 25 read, 2 gave up, 5 waiting
        Signals: {ETERNAL=WATCH, ICICIBANK=BUY}
        """.trimIndent()

    @Test fun `a real run reads as steps`() {
        val steps = RunSteps.parse(log)
        assertEquals(
            listOf(
                RunStep(StepKind.DONE, "Market prices up to date"),
                RunStep(StepKind.DONE, "Foreign and domestic fund flows updated"),
                RunStep(StepKind.DONE, "Fetched news: 11 new stories (2 market-wide, 1 filings)"),
                RunStep(StepKind.DONE, "Reading 32 stories with Cloudflare Workers AI · @cf/openai/gpt-oss-120b"),
            ),
            steps.take(4),
        )
        assertEquals(StepKind.WARNING, steps[4].kind)
        assertTrue(steps[4].text.startsWith("Hosted model stopped: its usage ran out (HTTP 429"))
        assertTrue(steps[4].text.endsWith("…)"), steps[4].text)
        assertEquals(RunStep(StepKind.INFO, "Switched to the phone for the remaining 32"), steps[5])
        assertEquals(RunStep(StepKind.DONE, "Reading 32 stories on the phone (gemma-4-E4B-it-gpu, GPU)"), steps[6])
        assertEquals(RunStep(StepKind.WARNING, "Read 25 stories, 2 couldn't be read, 5 left for the next run"), steps[7])
        assertEquals(RunStep(StepKind.DONE, "Verdicts: ETERNAL Watch, ICICIBANK Buy"), steps[8])
        assertEquals(9, steps.size)
    }

    @Test fun `missing history, source warnings and failures`() {
        val steps =
            RunSteps.parse(
                """
                Price history: +16 days (4 still missing)
                Index history: +0 days (0 still missing)
                ⚠ ICICIBANK Google News failed: timeout
                ✗ java.io.IOException: boom
                	at dev.bullskanr.Foo.bar(Foo.kt:1)
                something new
                """.trimIndent(),
            )
        assertEquals(RunStep(StepKind.INFO, "Market prices: +16 days of price data, 4 days of price data still to fetch"), steps[0])
        assertEquals(RunStep(StepKind.WARNING, "ICICIBANK Google News failed: timeout"), steps[1])
        assertEquals(RunStep(StepKind.FAILED, "Run failed: java.io.IOException: boom"), steps[2])
        assertEquals(RunStep(StepKind.INFO, "something new"), steps[3])
        assertEquals(4, steps.size)
    }
}
