package dev.bullskanr.pipeline

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AnalysisPipelineRunTrackingTest {
    private data class FinishedRun(
        val id: Long,
        val finishedAt: Long,
        val status: String,
        val log: String,
    )

    @Test
    fun `cancelled run still persists CANCELLED status and partial log under NonCancellable`() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val logBuf = StringBuilder("Step 1 ok\n")
            val finishedRuns = mutableListOf<FinishedRun>()
            var activeDuringFinish = false

            val job =
                launch {
                    AnalysisPipeline.executeTrackedRun(
                        runId = 42L,
                        prune = {},
                        finish = { id, finishedAt, status, logText ->
                            // Room suspends; it only executes if the coroutine context is active (NonCancellable).
                            activeDuringFinish = currentCoroutineContext().isActive
                            finishedRuns += FinishedRun(id, finishedAt, status, logText)
                        },
                        delete = {},
                        recordNote = { logBuf.append(it).append('\n') },
                        logText = { logBuf.toString() },
                        summaryOf = { _: String -> "OK" },
                        shouldDelete = { false },
                        nowMs = { 9_000L },
                    ) {
                        logBuf.append("Fetching news...\n")
                        started.complete(Unit)
                        awaitCancellation()
                    }
                }

            started.await()
            job.cancel()
            job.join()

            assertTrue(job.isCancelled)
            assertTrue(activeDuringFinish, "finish() must run inside NonCancellable so Room writes succeed")
            assertEquals(1, finishedRuns.size)
            assertEquals(42L, finishedRuns.single().id)
            assertEquals(9_000L, finishedRuns.single().finishedAt)
            assertEquals("CANCELLED", finishedRuns.single().status)
            assertEquals("Step 1 ok\nFetching news...\n", finishedRuns.single().log)
        }

    @Test
    fun `failed run persists FAILED status and stack trace even if cancelled concurrently`() =
        runBlocking {
            val logBuf = StringBuilder()
            val finishedRuns = mutableListOf<FinishedRun>()
            var activeDuringFinish = false

            val job =
                launch {
                    val self = this
                    assertFailsWith<IllegalStateException> {
                        AnalysisPipeline.executeTrackedRun(
                            runId = 7L,
                            prune = {},
                            finish = { id, finishedAt, status, logText ->
                                activeDuringFinish = currentCoroutineContext().isActive
                                finishedRuns += FinishedRun(id, finishedAt, status, logText)
                            },
                            delete = {},
                            recordNote = { logBuf.append(it).append('\n') },
                            logText = { logBuf.toString() },
                            summaryOf = { _: String -> "OK" },
                            shouldDelete = { false },
                            nowMs = { 12_345L },
                        ) {
                            self.coroutineContext[Job]!!.cancel()
                            throw IllegalStateException("boom")
                        }
                    }
                }

            job.join()
            assertTrue(activeDuringFinish)
            assertEquals(1, finishedRuns.size)
            assertEquals("FAILED: boom", finishedRuns.single().status)
            assertTrue(finishedRuns.single().log.startsWith("✗ java.lang.IllegalStateException: boom"))
        }

    @Test
    fun `quiet watch run finishes and deletes under NonCancellable even if cancelled right as execution returns`() =
        runBlocking {
            val finishedIds = mutableListOf<Long>()
            val deletedIds = mutableListOf<Long>()
            var activeDuringDelete = false

            val job =
                launch {
                    val self = this
                    val result =
                        AnalysisPipeline.executeTrackedRun(
                            runId = 99L,
                            prune = {},
                            finish = { id, _, _, _ -> finishedIds += id },
                            delete = { id ->
                                activeDuringDelete = currentCoroutineContext().isActive
                                deletedIds += id
                            },
                            recordNote = {},
                            logText = { "" },
                            summaryOf = { r: String -> r },
                            shouldDelete = { true },
                            nowMs = { 5_000L },
                        ) {
                            self.coroutineContext[Job]!!.cancel()
                            "OK · quiet"
                        }
                    assertEquals("OK · quiet", result)
                    assertFalse(currentCoroutineContext().isActive)
                }

            job.join()
            assertEquals(listOf(99L), finishedIds)
            assertEquals(listOf(99L), deletedIds)
            assertTrue(activeDuringDelete)
        }
}
