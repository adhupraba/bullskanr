package dev.bullskanr.eval

import dev.bullskanr.ml.engine.GenRequest
import dev.bullskanr.ml.engine.GenResult
import dev.bullskanr.ml.engine.HostedException
import dev.bullskanr.ml.engine.LlmEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GoldEvalTest {
    @Test fun `gold set loads and routine filings are excluded`() {
        val (version, items) = GoldSet.load()
        assertTrue(version.startsWith("v1"))
        assertEquals(331, items.size)
        val ev = GoldSet.evaluable(items)
        assertTrue(ev.size < items.size, "routine filings should be dropped")
        assertTrue(ev.filterIsInstance<GoldItem.Macro>().size == 75)
    }

    @Test fun `perfect tagger scores perfectly, inverted tagger is caught`() {
        val (_, items) = GoldSet.load()
        val company = items.filterIsInstance<GoldItem.Company>()
        val perfect = company.map { CompanyOutcome(it, true, it.direction * 0.8, if (it.about) it.materiality else 0.0, it.event, 1) }
        val m = goldReport("v", "perfect", perfect).metrics()
        assertEquals(1.0, m.getValue("company.direction_balanced_acc"), 1e-9)
        assertEquals(1.0, m.getValue("company.event_acc_non_other"), 1e-9)
        assertEquals(0.0, m.getValue("company.direction_opposite_rate"), 1e-9)
        val inverted = company.map { CompanyOutcome(it, true, -it.direction * 0.8, it.materiality, it.event, 1) }
        assertEquals(1.0, goldReport("v", "inv", inverted).metrics().getValue("company.direction_opposite_rate"), 1e-9)
    }

    @Test fun `spearman`() {
        assertEquals(1.0, GoldMetrics.spearman(listOf(1.0, 2.0, 3.0, 4.0), listOf(10.0, 20.0, 30.0, 40.0)), 1e-9)
        assertEquals(-1.0, GoldMetrics.spearman(listOf(1.0, 2.0, 3.0), listOf(3.0, 2.0, 1.0)), 1e-9)
    }

    @Test fun `gold evaluator streams partial items when maxDurationMillis is reached`() =
        runBlocking {
            val (_, all) = GoldSet.load()
            val items = GoldSet.evaluable(all).take(5)
            val engine =
                object : LlmEngine {
                    override val description = "fake"
                    override val initSeconds = 0.0

                    override suspend fun generate(request: GenRequest): GenResult {
                        delay(40)
                        return GenResult(
                            text = """{"sentiment":0.5,"materiality":0.6,"event_type":"results","credibility":0.9}""",
                            wallMillis = 40,
                            timeToFirstTokenSec = 0.01,
                            prefillTokens = 10,
                            decodeTokens = 10,
                            prefillTokensPerSec = 100.0,
                            decodeTokensPerSec = 20.0,
                        )
                    }

                    override fun close() {}
                }
            val streamed = mutableListOf<Any>()
            val out = GoldEvaluator(engine).run(items, maxDurationMillis = 100L, onItem = { streamed += it })
            assertEquals(streamed.size, out.size)
            assertTrue(out.size in 1..4, "expected partial completion, got ${out.size}")
        }

    @Test fun `LLM-06 a hosted gold run stops at the time cap and names engine failures`() =
        runBlocking {
            val (_, all) = GoldSet.load()
            val items = GoldSet.evaluable(all).filterIsInstance<GoldItem.Company>().take(8)
            val engine =
                object : LlmEngine {
                    override val description = "fake hosted"
                    override val initSeconds = 0.0
                    override val batchSize = 2
                    override val parallelism = 1
                    var calls = 0

                    override suspend fun generate(request: GenRequest): GenResult {
                        delay(100)
                        if (++calls == 1) throw HostedException(HostedException.Kind.QUOTA, "daily quota used up")
                        val ids = Regex("""(?m)^Item id: (\d+)""").findAll(request.userPrompt).map { it.groupValues[1] }
                        val answers =
                            ids.joinToString(
                                ",",
                            ) { """{"id":$it,"sentiment":0.5,"materiality":0.6,"event_type":"results","credibility":0.9}""" }
                        return GenResult("""{"items":[$answers]}""", 100, null, 10, 10, null, null)
                    }

                    override fun close() {}
                }
            val out = GoldEvaluator(engine).run(items, maxDurationMillis = 250L).filterIsInstance<CompanyOutcome>()
            assertTrue(out.size in 2..6, "expected the cap to stop the run part-way, got ${out.size}")
            val failed = out.filter { !it.ok }
            assertEquals(2, failed.size)
            assertTrue(failed.all { it.engineError && it.failure!!.startsWith("hosted error (quota)") }, failed.toString())
            val m = goldReport("v", "fake", out).metrics()
            assertEquals(1.0, m.getValue("company.valid_output"), 1e-9, "quota errors aren't invalid model output")
            assertEquals(2.0, m.getValue("company.engine_errors"))
            assertFalse(out.any { it.ok && it.engineError })
        }
}
