package dev.bullskanr.data.sources.nse

import dev.bullskanr.data.net.HttpStatusException
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NseClientTest {
    private val sampleDate = LocalDate.of(2026, 11, 25)

    @Test fun `404 and 400 on api fail immediately on attempt 0 without retry or delay`(): Unit =
        runBlocking {
            val apiCalls = AtomicInteger(0)
            val client404 =
                NseClient(
                    minGapMs = 0L,
                    retryBaseMs = 5_000L,
                    httpGet = { url, _ ->
                        if (!url.endsWith("nseindia.com/")) {
                            apiCalls.incrementAndGet()
                            throw HttpStatusException(404, url)
                        }
                        ""
                    },
                )
            val t0 = System.nanoTime()
            val ex404 = assertFailsWith<HttpStatusException> { client404.allIndices() }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000
            assertEquals(404, ex404.code)
            assertEquals(1, apiCalls.get())
            assertTrue(elapsedMs < 1_000L, "404 must not sleep retry backoff, took ${elapsedMs}ms")

            apiCalls.set(0)
            val client400 =
                NseClient(
                    minGapMs = 0L,
                    retryBaseMs = 5_000L,
                    httpGet = { url, _ ->
                        if (!url.endsWith("nseindia.com/")) {
                            apiCalls.incrementAndGet()
                            throw HttpStatusException(400, url)
                        }
                        ""
                    },
                )
            val ex400 = assertFailsWith<HttpStatusException> { client400.allIndices() }
            assertEquals(400, ex400.code)
            assertEquals(1, apiCalls.get())
        }

    @Test fun `403 and 429 are retried and succeed when transient`(): Unit =
        runBlocking {
            val apiCalls = AtomicInteger(0)
            val warmUps = AtomicInteger(0)
            val client =
                NseClient(
                    minGapMs = 0L,
                    retryBaseMs = 10L,
                    httpGet = { url, _ ->
                        if (url.endsWith("nseindia.com/")) {
                            warmUps.incrementAndGet()
                            ""
                        } else {
                            when (apiCalls.incrementAndGet()) {
                                1 -> throw HttpStatusException(403, url)
                                2 -> throw HttpStatusException(429, url)
                                else -> """[{"index":"NIFTY 50","last":24000.0}]"""
                            }
                        }
                    },
                )
            val rows = client.allIndices()
            assertEquals(3, apiCalls.get())
            assertEquals(2, warmUps.get())
            assertEquals("NIFTY 50", rows.single().name)
        }

    @Test fun `api has no trailing delay after final failed attempt`(): Unit =
        runBlocking {
            val apiCalls = AtomicInteger(0)
            var lastAttemptTimeNs = 0L
            val client =
                NseClient(
                    minGapMs = 0L,
                    retryBaseMs = 250L,
                    httpGet = { url, _ ->
                        if (url.endsWith("nseindia.com/")) {
                            ""
                        } else {
                            apiCalls.incrementAndGet()
                            lastAttemptTimeNs = System.nanoTime()
                            throw HttpStatusException(500, url)
                        }
                    },
                )
            val ex = assertFailsWith<HttpStatusException> { client.allIndices() }
            val trailingMs = (System.nanoTime() - lastAttemptTimeNs) / 1_000_000
            assertEquals(500, ex.code)
            assertEquals(3, apiCalls.get())
            // Attempt 2 would otherwise sleep 750ms; throwing immediately should take well under 150ms.
            assertTrue(trailingMs < 150L, "Expected no trailing delay after final attempt, took ${trailingMs}ms")
        }

    @Test fun `circuit breaker trips after 5 consecutive failures and resets on success`(): Unit =
        runBlocking {
            val apiCalls = AtomicInteger(0)
            var shouldFail = true
            val client =
                NseClient(
                    minGapMs = 0L,
                    retryBaseMs = 1L,
                    httpGet = { url, _ ->
                        if (url.endsWith("nseindia.com/")) {
                            ""
                        } else {
                            apiCalls.incrementAndGet()
                            if (shouldFail) throw IOException("upstream down")
                            """[{"index":"NIFTY 50","last":24100.0}]"""
                        }
                    },
                )

            // 4 failures followed by a success resets the failure counter.
            repeat(4) {
                assertFailsWith<IOException> { client.allIndices() }
            }
            assertEquals(12, apiCalls.get())
            shouldFail = false
            assertEquals(1, client.allIndices().size)
            assertEquals(13, apiCalls.get())

            // 5 consecutive failures open the circuit; the 6th call fails immediately without hitting httpGet.
            shouldFail = true
            repeat(NseClient.MAX_CONSECUTIVE_FAILURES) {
                assertFailsWith<IOException> { client.allIndices() }
            }
            val callsWhenTripped = apiCalls.get()
            val openEx = assertFailsWith<IOException> { client.allIndices() }
            assertTrue(openEx.message.orEmpty().contains("circuit open", ignoreCase = true))
            assertEquals(callsWhenTripped, apiCalls.get())
        }

    @Test fun `bhavcopyFromBytes rejects zip bomb exceeding 64 MiB uncompressed cap`() {
        assertEquals(64L * 1024 * 1024, NseClient.MAX_BHAVCOPY_UNCOMPRESSED_BYTES)

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("bomb.csv"))
            val chunk = ByteArray(1024 * 1024) { 'A'.code.toByte() }
            // 65 MiB of identical bytes compresses to ~65 KiB.
            repeat(65) { zip.write(chunk) }
            zip.closeEntry()
        }
        val zipBomb = out.toByteArray()
        assertTrue(zipBomb.size < 256 * 1024, "Expected highly compressed fixture, got ${zipBomb.size} bytes")

        val ex =
            assertFailsWith<IOException> {
                NseClient.bhavcopyFromBytes(zipBomb, sampleDate)
            }
        assertTrue(ex.message.orEmpty().contains("exceeded", ignoreCase = true), "Got: ${ex.message}")
    }

    @Test fun `archive endpoints pace consecutive calls`(): Unit =
        runBlocking {
            val csvIndex =
                """
                Index Name,Index Date,Open Index Value,High Index Value,Low Index Value,Closing Index Value,Points Change,Change(%),Volume,Turnover (Rs. Cr.),P/E,P/B,Div Yield
                Nifty 50,25-11-2026,24200,24300,24100,24250,50,0.2,100,1000,22.0,3.5,1.2
                """.trimIndent()
            val csvMaster =
                """
                SYMBOL,NAME OF COMPANY, SERIES, DATE OF LISTING, PAID UP VALUE, MARKET LOT, ISIN NUMBER, FACE VALUE
                INFY,Infosys,EQ,01-JAN-1995,5,1,INE009A01021,5
                """.trimIndent()
            val client =
                NseClient(
                    minGapMs = 60L,
                    retryBaseMs = 1L,
                    httpGet = { url, _ ->
                        if (url.contains("EQUITY_L.csv")) csvMaster else csvIndex
                    },
                    httpGetBytes = { _, _ -> throw HttpStatusException(404, "https://example.com/404") },
                )
            val t0 = System.nanoTime()
            client.symbolMaster()
            client.bhavcopy(sampleDate)
            client.indexCloses(sampleDate)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000
            // 3 archive calls spaced by >= 60ms -> at least ~120ms (allow scheduler jitter >= 90ms).
            assertTrue(elapsedMs >= 90L, "Expected pacing across archive calls, took ${elapsedMs}ms")
        }
}
