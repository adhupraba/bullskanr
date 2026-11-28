package dev.bullskanr.pipeline

import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.StockEntity
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.domain.news.SourceTier
import dev.bullskanr.ml.engine.BackendChoice
import dev.bullskanr.ml.engine.GenRequest
import dev.bullskanr.ml.engine.GenResult
import dev.bullskanr.ml.engine.HostedException
import dev.bullskanr.ml.engine.LlmEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TaggingServiceTest {
    private val baseNow = 1_732_720_000_000L
    private val stocks =
        listOf(
            StockEntity("TCS", "Tata Consultancy Services", "INE467B01029"),
            StockEntity("INFY", "Infosys Limited", "INE009A01021"),
            StockEntity("HDFCBANK", "HDFC Bank Limited", "INE040A01034"),
        )

    @Test
    fun `RUN-01 on-device load failure returns Result with loadError and does not throw`() =
        runBlocking {
            val store =
                FakeTaggingStore(
                    listOf(
                        story("s1", "TCS", "TCS wins cloud deal", lastSeen = baseNow - 1_000L),
                        story("s2", "INFY", "Infosys opens AI hub", lastSeen = baseNow - 2_000L),
                    ),
                )
            val env =
                FakeTaggingEnvironment(
                    modelFile = File("gemma-4-E4B-it-gpu.litertlm"),
                    loadOnDeviceImpl = { _, _ -> throw IllegalStateException("corrupt litertlm weights") },
                )
            val service = TaggingService(store, env, clock = { baseNow })
            val notes = mutableListOf<String>()
            val models = mutableListOf<ActiveModel?>()

            val result =
                service.run(
                    stocks = stocks,
                    now = baseNow,
                    deadline = baseNow + 60_000L,
                    progress = {},
                    note = notes::add,
                    onModel = models::add,
                )

            assertEquals("corrupt litertlm weights", result.loadError)
            assertEquals(0, result.tagged)
            assertEquals(0, result.taggedHosted)
            assertEquals(0, result.taggedOnDevice)
            assertEquals(0, result.fallback)
            assertEquals(2, result.remaining)
            assertFalse(result.skippedNoModel)
            assertTrue(notes.any { it == "⚠ News not read: on-device model failed to load (corrupt litertlm weights)" })
            assertNull(models.last())
        }

    @Test
    fun `RUN-01 unexpected error during on-device reading closes engine under NonCancellable and returns loadError`() =
        runBlocking {
            val store =
                FakeTaggingStore(
                    listOf(
                        story("s1", "TCS", "TCS wins cloud deal", lastSeen = baseNow - 1_000L),
                        story("s2", "INFY", "Infosys opens AI hub", lastSeen = baseNow - 2_000L),
                    ),
                )
            var upsertCount = 0
            store.onUpsert = {
                upsertCount++
                if (upsertCount == 2) throw IllegalStateException("disk I/O failure")
            }
            var closedUnderActiveContext = false
            var closeCount = 0
            val engine = FakeLlmEngine("gemma.litertlm · GPU") { okCompanyJson() }
            val env =
                FakeTaggingEnvironment(
                    modelFile = File("gemma.litertlm"),
                    loadOnDeviceImpl = { _, _ ->
                        LoadedOnDeviceEngine(engine) {
                            closeCount++
                            closedUnderActiveContext = currentCoroutineContext().isActive
                        }
                    },
                )
            val service = TaggingService(store, env, clock = { baseNow })
            val notes = mutableListOf<String>()

            val result =
                service.run(
                    stocks = stocks,
                    now = baseNow,
                    deadline = baseNow + 60_000L,
                    progress = {},
                    note = notes::add,
                )

            assertEquals("disk I/O failure", result.loadError)
            assertEquals(1, result.tagged)
            assertEquals(1, result.taggedOnDevice)
            assertEquals(0, result.taggedHosted)
            assertEquals(1, result.remaining)
            assertEquals(1, closeCount)
            assertTrue(closedUnderActiveContext)
            assertTrue(notes.any { it.contains("⚠ News not read: on-device tagging failed (disk I/O failure)") })
        }

    @Test
    fun `RUN-03 cancellation right after loading on-device engine closes it under NonCancellable`() =
        runBlocking {
            val store = FakeTaggingStore(listOf(story("s1", "TCS", "TCS wins cloud deal", lastSeen = baseNow - 1_000L)))
            var closeCount = 0
            var activeDuringClose = false
            val engine = FakeLlmEngine("gemma-4-E4B-it-gpu.litertlm · GPU") { okCompanyJson() }
            val env =
                FakeTaggingEnvironment(
                    modelFile = File("gemma-4-E4B-it-gpu.litertlm"),
                    loadOnDeviceImpl = { _, _ ->
                        LoadedOnDeviceEngine(engine) {
                            closeCount++
                            activeDuringClose = currentCoroutineContext().isActive
                        }
                    },
                )
            val service = TaggingService(store, env, clock = { baseNow })
            var onModelCalls = 0

            val job =
                launch {
                    val self = this
                    assertFailsWith<CancellationException> {
                        service.run(
                            stocks = stocks,
                            now = baseNow,
                            deadline = baseNow + 60_000L,
                            progress = {},
                            note = {},
                            onModel = {
                                onModelCalls++
                                if (onModelCalls == 2) {
                                    self.coroutineContext[Job]!!.cancel()
                                    throw CancellationException("cancelled during onModel")
                                }
                            },
                        )
                    }
                }
            job.join()

            assertEquals(1, closeCount)
            assertTrue(activeDuringClose, "Engine closeSuspending() must run inside NonCancellable")
            assertEquals(0, engine.calls)
            assertNull(store.stories.getValue("s1").taggedAt)
        }

    @Test
    fun `RUN-03 cancellation during on-device generate closes engine and does not persist failure attempt`() =
        runBlocking {
            val store = FakeTaggingStore(listOf(story("s1", "TCS", "TCS wins cloud deal", lastSeen = baseNow - 1_000L)))
            var closeCount = 0
            var activeDuringClose = false
            val started = CompletableDeferred<Unit>()
            lateinit var runningJob: Job
            val engine =
                FakeLlmEngine("gemma.litertlm · CPU") {
                    started.complete(Unit)
                    runningJob.cancel()
                    throw CancellationException("worker stopped")
                }
            val env =
                FakeTaggingEnvironment(
                    modelFile = File("gemma.litertlm"),
                    loadOnDeviceImpl = { _, _ ->
                        LoadedOnDeviceEngine(engine) {
                            closeCount++
                            activeDuringClose = currentCoroutineContext().isActive
                        }
                    },
                )
            val service = TaggingService(store, env, clock = { baseNow })

            runningJob =
                launch {
                    assertFailsWith<CancellationException> {
                        service.run(
                            stocks = stocks,
                            now = baseNow,
                            deadline = baseNow + 60_000L,
                            progress = {},
                            note = {},
                        )
                    }
                }
            started.await()
            runningJob.join()

            assertEquals(1, closeCount)
            assertTrue(activeDuringClose)
            val untouched = store.stories.getValue("s1")
            assertNull(untouched.taggedAt)
            assertEquals(0, untouched.tagAttempts)
        }

    @Test
    fun `RUN-05 shouldYield flipping true after first on-device item stops queue cleanly`() =
        runBlocking {
            val store =
                FakeTaggingStore(
                    listOf(
                        story("s1", "TCS", "TCS wins cloud deal", lastSeen = baseNow - 1_000L),
                        story("s2", "INFY", "Infosys wins cloud deal", lastSeen = baseNow - 2_000L),
                        story("s3", "HDFCBANK", "HDFC Bank posts growth", lastSeen = baseNow - 3_000L),
                    ),
                )
            var shouldYield = false
            var closeCount = 0
            val engine =
                FakeLlmEngine("gemma.litertlm · GPU") {
                    shouldYield = true
                    okCompanyJson()
                }
            val env =
                FakeTaggingEnvironment(
                    modelFile = File("gemma.litertlm"),
                    loadOnDeviceImpl = { _, _ -> LoadedOnDeviceEngine(engine) { closeCount++ } },
                )
            val service = TaggingService(store, env, clock = { baseNow })
            val notes = mutableListOf<String>()

            val result =
                service.run(
                    stocks = stocks,
                    now = baseNow,
                    deadline = baseNow + 60_000L,
                    shouldYield = { shouldYield },
                    progress = {},
                    note = notes::add,
                )

            assertEquals(1, result.tagged)
            assertEquals(1, result.taggedOnDevice)
            assertEquals(0, result.taggedHosted)
            assertEquals(2, result.remaining)
            assertEquals(1, result.taggedIds.size)
            assertEquals(1, engine.calls)
            assertEquals(1, closeCount)
            assertTrue(notes.contains("Yielded to higher-priority run"))
        }

    @Test
    fun `RUN-05 shouldYield flipping true after first hosted batch stops without loading on-device fallback`() =
        runBlocking {
            val store =
                FakeTaggingStore(
                    listOf(
                        story("s1", "TCS", "TCS wins cloud deal", lastSeen = baseNow - 1_000L),
                        story("s2", "INFY", "Infosys wins cloud deal", lastSeen = baseNow - 2_000L),
                        story("s3", "HDFCBANK", "HDFC Bank posts growth", lastSeen = baseNow - 3_000L),
                    ),
                )
            var shouldYield = false
            val hosted =
                FakeLlmEngine("OpenAI · gpt-4o-mini", batchSize = 1, parallelism = 1, hosted = true) { req ->
                    shouldYield = true
                    okBatchJson(req)
                }
            var onDeviceLoadAttempts = 0
            val env =
                FakeTaggingEnvironment(
                    useHosted = true,
                    fallbackToLocal = true,
                    modelFile = File("gemma.litertlm"),
                    hostedEngine = hosted,
                    loadOnDeviceImpl = { _, _ ->
                        onDeviceLoadAttempts++
                        error("should not load on-device model after yielding")
                    },
                )
            val service = TaggingService(store, env, clock = { baseNow })
            val notes = mutableListOf<String>()

            val result =
                service.run(
                    stocks = stocks,
                    now = baseNow,
                    deadline = baseNow + 60_000L,
                    shouldYield = { shouldYield },
                    progress = {},
                    note = notes::add,
                )

            assertEquals(1, result.tagged)
            assertEquals(1, result.taggedHosted)
            assertEquals(0, result.taggedOnDevice)
            assertEquals(2, result.remaining)
            assertEquals(1, hosted.calls)
            assertEquals(0, onDeviceLoadAttempts)
            assertEquals(1, notes.count { it == "Yielded to higher-priority run" })
        }

    @Test
    fun `RUN-10 hosted tags first batches then falls back on quota to on-device and tracks counts accurately`() =
        runBlocking {
            val store =
                FakeTaggingStore(
                    listOf(
                        story("s1", "TCS", "TCS wins deal", lastSeen = baseNow - 1_000L),
                        story("s2", "INFY", "Infosys wins deal", lastSeen = baseNow - 2_000L),
                        story("s3", "HDFCBANK", "HDFC Bank opens branches", lastSeen = baseNow - 3_000L),
                        story(
                            id = "m1",
                            symbol = MACRO_SYMBOL,
                            title = "Crude oil rises sharply",
                            lastSeen = baseNow - 1_500L,
                            kind = ItemKind.MACRO,
                        ),
                    ),
                )
            var hostedAttempt = 0
            val hosted =
                FakeLlmEngine("Cloudflare · gpt-oss", batchSize = 2, parallelism = 1, hosted = true) { req ->
                    hostedAttempt++
                    // Batch 1 = first 2 company stories, batch 2 = 1 macro story, batch 3 = remaining company story (fails quota).
                    if (hostedAttempt == 3) {
                        throw HostedException(HostedException.Kind.QUOTA, "daily neuron quota exhausted")
                    }
                    okBatchJson(req)
                }
            val onDevice =
                FakeLlmEngine("gemma-4-E4B-it-gpu.litertlm · GPU") { req ->
                    if ("macro forces" in req.systemPrompt) okMacroJson() else okCompanyJson()
                }
            var onDeviceClosed = false
            val env =
                FakeTaggingEnvironment(
                    useHosted = true,
                    fallbackToLocal = true,
                    modelFile = File("gemma-4-E4B-it-gpu.litertlm"),
                    hostedEngine = hosted,
                    loadOnDeviceImpl = { _, _ -> LoadedOnDeviceEngine(onDevice) { onDeviceClosed = true } },
                )
            val service = TaggingService(store, env, clock = { baseNow })

            val result =
                service.run(
                    stocks = stocks,
                    now = baseNow,
                    deadline = baseNow + 60_000L,
                    progress = {},
                    note = {},
                )

            assertEquals(4, result.tagged)
            assertEquals(3, result.taggedHosted)
            assertEquals(1, result.taggedOnDevice)
            assertEquals(0, result.fallback)
            assertEquals(0, result.remaining)
            assertNull(result.loadError)
            assertFalse(result.skippedNoModel)
            assertEquals(4, result.taggedIds.toSet().size)
            assertTrue(onDeviceClosed)
            assertEquals(1, onDevice.calls)
        }

    @Test
    fun `RUN-10 repeated parse failures increment fallback only and not hosted or on-device counts`() =
        runBlocking {
            val failingStory = story("s1", "TCS", "TCS update", lastSeen = baseNow - 1_000L).copy(tagAttempts = 1)
            val store = FakeTaggingStore(listOf(failingStory))
            val onDevice = FakeLlmEngine("gemma.litertlm · CPU") { "not json" }
            val env =
                FakeTaggingEnvironment(
                    modelFile = File("gemma.litertlm"),
                    loadOnDeviceImpl = { _, _ -> LoadedOnDeviceEngine(onDevice) {} },
                )
            val service = TaggingService(store, env, clock = { baseNow })

            val result =
                service.run(
                    stocks = stocks,
                    now = baseNow,
                    deadline = baseNow + 60_000L,
                    progress = {},
                    note = {},
                )

            assertEquals(0, result.tagged)
            assertEquals(0, result.taggedHosted)
            assertEquals(0, result.taggedOnDevice)
            assertEquals(1, result.fallback)
            assertEquals(0, result.remaining)
            assertNotNull(store.stories.getValue("s1").taggedAt)
            assertEquals("fallback", store.stories.getValue("s1").taggedBy)
        }

    @Test
    fun `LLM-03 on-device engine errors cost no story an attempt and stop the phone loop`() =
        runBlocking {
            val store =
                FakeTaggingStore(
                    listOf(
                        story("s1", "TCS", "TCS wins cloud deal", lastSeen = baseNow - 1_000L),
                        story("s2", "INFY", "Infosys opens AI hub", lastSeen = baseNow - 2_000L),
                        story("m1", MACRO_SYMBOL, "Crude oil rises sharply", lastSeen = baseNow - 1_500L, kind = ItemKind.MACRO),
                    ),
                )
            val engine = FakeLlmEngine("gemma.litertlm · GPU") { throw IllegalStateException("GPU delegate failed") }
            val env =
                FakeTaggingEnvironment(
                    modelFile = File("gemma.litertlm"),
                    loadOnDeviceImpl = { _, _ -> LoadedOnDeviceEngine(engine) {} },
                )
            val notes = mutableListOf<String>()

            val result =
                TaggingService(store, env, clock = { baseNow }).run(
                    stocks = stocks,
                    now = baseNow,
                    deadline = baseNow + 60_000L,
                    progress = {},
                    note = notes::add,
                )

            assertEquals(1, engine.calls, "the loop stops at the first engine failure")
            assertEquals(0, result.tagged)
            assertEquals(0, result.fallback)
            assertEquals(3, result.remaining)
            assertTrue(result.loadError!!.contains("GPU delegate failed"))
            assertTrue(notes.any { it.startsWith("⚠ News not read: on-device model failed") }, notes.toString())
            store.stories.values.forEach {
                assertEquals(0, it.tagAttempts, it.id)
                assertNull(it.taggedAt, it.id)
            }
        }

    @Test
    fun `LLM-01 hosted stories a cut-off reply never reached keep their attempts`() =
        runBlocking {
            val store =
                FakeTaggingStore(
                    listOf(
                        story("s1", "TCS", "TCS wins cloud deal", lastSeen = baseNow - 1_000L),
                        story("s2", "INFY", "Infosys opens AI hub", lastSeen = baseNow - 2_000L),
                    ),
                )
            val hosted =
                FakeLlmEngine("Groq · gpt-oss", batchSize = 2, hosted = true, finishFor = { "length" }) { """{"items":[{"id":""" }
            val env = FakeTaggingEnvironment(useHosted = true, fallbackToLocal = false, hostedEngine = hosted)
            val notes = mutableListOf<String>()

            val result =
                TaggingService(store, env, clock = { baseNow }).run(
                    stocks = stocks,
                    now = baseNow,
                    deadline = baseNow + 60_000L,
                    progress = {},
                    note = notes::add,
                )

            assertEquals(0, result.tagged)
            assertEquals(0, result.fallback)
            assertEquals(2, result.remaining)
            store.stories.values.forEach { assertEquals(0, it.tagAttempts, it.id) }
            assertTrue(notes.any { it.startsWith("Batch reply cut off: 2 stories") }, notes.toString())
        }

    @Test
    fun `LLM-01 the finished items of a cut-off reply are kept and the rest asked again`() =
        runBlocking {
            val store =
                FakeTaggingStore(
                    listOf(
                        story("s1", "TCS", "TCS wins cloud deal", lastSeen = baseNow - 1_000L),
                        story("s2", "INFY", "Infosys opens AI hub", lastSeen = baseNow - 2_000L),
                    ),
                )
            val header = Regex("""(?m)^Item id: (\d+) · ref: (\w+)""")
            val hosted =
                FakeLlmEngine(
                    "Groq · gpt-oss",
                    batchSize = 2,
                    hosted = true,
                    finishFor = { req -> if (header.findAll(req.userPrompt).count() > 1) "length" else "stop" },
                ) { req ->
                    // Room for one answer per reply.
                    val (id, ref) = header.find(req.userPrompt)!!.destructured
                    """{"items":[{"id":$id,"ref":"$ref","sentiment":0.6,"materiality":0.8,"event_type":"order_win","credibility":0.9}]}"""
                }
            val env = FakeTaggingEnvironment(useHosted = true, fallbackToLocal = false, hostedEngine = hosted)

            val result =
                TaggingService(store, env, clock = { baseNow }).run(
                    stocks = stocks,
                    now = baseNow,
                    deadline = baseNow + 60_000L,
                    progress = {},
                    note = {},
                )

            assertEquals(2, result.tagged)
            assertEquals(2, result.taggedHosted)
            assertEquals(2, hosted.calls)
            assertEquals(listOf(20 to 10), env.usageCalls, "usage of both requests, counted once per batch")
        }

    @Test
    fun `pending window includes 15 to 30 day stories and excludes stories older than 30 days`() =
        runBlocking {
            val dayMs = 86_400_000L
            val store =
                FakeTaggingStore(
                    listOf(
                        story("filing-20d", "TCS", "TCS Q2 results", lastSeen = baseNow - 20 * dayMs, kind = ItemKind.ANNOUNCEMENT),
                        story("news-29d", "INFY", "Infosys Q2 filing", lastSeen = baseNow - 29 * dayMs),
                        story("macro-20d", MACRO_SYMBOL, "Brent crude rises", lastSeen = baseNow - 20 * dayMs, kind = ItemKind.MACRO),
                        story("stale-31d", "TCS", "Old announcement", lastSeen = baseNow - 31 * dayMs, kind = ItemKind.ANNOUNCEMENT),
                        story("macro-31d", MACRO_SYMBOL, "Old macro", lastSeen = baseNow - 31 * dayMs, kind = ItemKind.MACRO),
                    ),
                )
            val service = TaggingService(store, FakeTaggingEnvironment(), clock = { baseNow })
            val queuedIds = service.pending(stocks, baseNow).map { it.id }.toSet()
            assertEquals(setOf("filing-20d", "news-29d", "macro-20d"), queuedIds)
        }

    private fun story(
        id: String,
        symbol: String,
        title: String,
        lastSeen: Long,
        kind: String = ItemKind.NEWS,
    ) = StoryEntity(
        id = id,
        symbol = symbol,
        kind = kind,
        title = title,
        body = "Summary for $title",
        url = "https://example.com/$id",
        source = "Livemint",
        sourceTier = SourceTier.of("Livemint"),
        firstSeen = lastSeen,
        lastSeen = lastSeen,
        sources = "Livemint",
        tokens = title.lowercase(),
    )

    private fun okCompanyJson(): String =
        """{"sentiment":0.6,"materiality":0.8,"event_type":"order_win","credibility":0.9,"summary":"Positive update"}"""

    private fun okMacroJson(): String =
        """{"factors":[{"factor":"crude_oil","direction":0.5,"magnitude":0.6,"sectors":["REFINING_OMC"]}],"persistence":"transient","credibility":0.9,"india_relevance":0.8}"""

    private fun okBatchJson(req: GenRequest): String {
        val ids = Regex("""Item id: (\d+)""").findAll(req.userPrompt).map { it.groupValues[1].toInt() }.toList()
        val isMacro = "macro forces" in req.systemPrompt
        val items =
            ids.joinToString(",") { id ->
                if (isMacro) {
                    """{"id":$id,"factors":[{"factor":"crude_oil","direction":0.5,"magnitude":0.6,"sectors":["REFINING_OMC"]}],"persistence":"transient","credibility":0.9,"india_relevance":0.8}"""
                } else {
                    """{"id":$id,"sentiment":0.6,"materiality":0.8,"event_type":"order_win","credibility":0.9,"summary":"Positive update"}"""
                }
            }
        return """{"items":[$items]}"""
    }

    private class FakeTaggingStore(
        initial: List<StoryEntity>,
    ) : TaggingStore {
        val stories = linkedMapOf<String, StoryEntity>().apply { initial.forEach { put(it.id, it) } }
        var onUpsert: ((StoryEntity) -> Unit)? = null

        override suspend fun untagged(
            symbols: List<String>,
            stockSince: Long,
            macroSince: Long,
        ): List<StoryEntity> =
            stories.values.filter { s ->
                s.taggedAt == null &&
                    (
                        (s.symbol != MACRO_SYMBOL && s.symbol in symbols && s.lastSeen >= stockSince) ||
                            (s.symbol == MACRO_SYMBOL && s.lastSeen >= macroSince)
                    )
            }

        override suspend fun upsert(story: StoryEntity) {
            onUpsert?.invoke(story)
            stories[story.id] = story
        }
    }

    private class FakeTaggingEnvironment(
        override val useHosted: Boolean = false,
        override val providerId: String = "cloudflare",
        override val fallbackToLocal: Boolean = true,
        override val backend: BackendChoice = BackendChoice.GPU,
        private val modelFile: File? = null,
        private val hostedEngine: LlmEngine? = null,
        private val missingHosted: String? = null,
        private val loadOnDeviceImpl: suspend (File, BackendChoice) -> LoadedOnDeviceEngine = { _, _ ->
            error("Unexpected loadOnDevice")
        },
    ) : TaggingEnvironment {
        val usageCalls = mutableListOf<Pair<Int, Int>>()

        override fun resolveModel(): File? = modelFile

        override fun addUsage(
            inTokens: Int,
            outTokens: Int,
        ) {
            usageCalls += inTokens to outTokens
        }

        override fun hostedEngine(): LlmEngine? = hostedEngine

        override fun missingHostedSetting(): String? = missingHosted

        override suspend fun loadOnDevice(
            model: File,
            backend: BackendChoice,
        ): LoadedOnDeviceEngine = loadOnDeviceImpl(model, backend)
    }

    private class FakeLlmEngine(
        override val description: String,
        override val batchSize: Int = 1,
        override val parallelism: Int = 1,
        override val hosted: Boolean = false,
        private val finishFor: (GenRequest) -> String? = { null },
        private val respond: suspend (GenRequest) -> String,
    ) : LlmEngine {
        override val initSeconds: Double = 0.5
        var calls: Int = 0
            private set

        override suspend fun generate(request: GenRequest): GenResult {
            calls++
            return GenResult(
                text = respond(request),
                wallMillis = 10L,
                timeToFirstTokenSec = null,
                prefillTokens = 10,
                decodeTokens = 5,
                prefillTokensPerSec = null,
                decodeTokensPerSec = null,
                finishReason = finishFor(request),
            )
        }

        override fun close() {}
    }
}
