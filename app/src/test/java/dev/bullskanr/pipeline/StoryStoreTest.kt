package dev.bullskanr.pipeline

import dev.bullskanr.data.db.ItemEntity
import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.domain.news.SourceTier
import dev.bullskanr.domain.news.StoryClusterer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoryStoreTest {
    private val baseNow = 1_732_720_000_000L
    private val excludeTokens = StoryClusterer.companyTokens(listOf("Tata Consultancy Services", "TCS"))
    private val namesCompany: (String) -> Boolean = { "tcs" in it.lowercase() }

    @Test
    fun `normal ingest clusters headlines across outlets, upgrades representative, and sanitizes urls`() =
        runBlocking {
            val ops = FakeStoryStoreOps()
            val store = StoryStore(ops, clock = { baseNow })
            val entries =
                listOf(
                    RawEntry(
                        title = "TCS wins massive European cloud migration contract",
                        body = "Low tier summary",
                        url = "  https://blog.example.com/tcs-cloud?utm=1  ",
                        source = "Unknown Blog",
                        publishedAt = baseNow - 2_000L,
                    ),
                    RawEntry(
                        title = "TCS bags massive European cloud migration deal",
                        body = "Major outlet summary",
                        url = "https://www.business-standard.com/tcs-cloud",
                        source = "Google News · Business Standard",
                        publishedAt = baseNow - 1_000L,
                    ),
                    RawEntry(
                        title = "TCS opens new AI research lab in Bengaluru",
                        body = "Unsafe link test",
                        url = "javascript:alert(1)",
                        source = "Livemint",
                        publishedAt = baseNow,
                    ),
                )

            val result = store.ingest("TCS", ItemKind.NEWS, entries, excludeTokens, namesCompany, baseNow)

            assertEquals(3, result.newItems)
            assertEquals(2, result.newStoryIds.size)
            assertEquals(1, ops.transactionCalls)
            assertTrue(ops.opsOutsideTransaction.isEmpty(), "Expected all persistence ops inside transaction")

            val allItems = ops.items.values.toList()
            assertTrue(allItems.all { it.storyId != null })
            assertEquals("https://blog.example.com/tcs-cloud?utm=1", allItems[0].url)
            assertEquals("https://www.business-standard.com/tcs-cloud", allItems[1].url)
            assertEquals("", allItems[2].url)

            assertEquals(allItems[0].storyId, allItems[1].storyId)
            val clustered = ops.stories.getValue(allItems[0].storyId!!)
            assertEquals(2, clustered.coverage)
            assertEquals("Unknown Blog · Business Standard", clustered.sources)
            assertEquals("TCS bags massive European cloud migration deal", clustered.title)
            assertEquals("Google News · Business Standard", clustered.source)
            assertEquals("https://www.business-standard.com/tcs-cloud", clustered.url)
            assertEquals(baseNow - 2_000L, clustered.firstSeen)
            assertEquals(baseNow - 1_000L, clustered.lastSeen)

            val separate = ops.stories.getValue(allItems[2].storyId!!)
            assertEquals(1, separate.coverage)
            assertEquals("", separate.url)
        }

    @Test
    fun `re-ingesting same entries rescues orphaned items left with null storyId`() =
        runBlocking {
            val ops = FakeStoryStoreOps()
            val store = StoryStore(ops, clock = { baseNow })
            val entries =
                listOf(
                    RawEntry(
                        title = "TCS wins massive European cloud migration contract",
                        body = "Moneycontrol report",
                        url = "https://www.moneycontrol.com/tcs-cloud",
                        source = "Moneycontrol",
                        publishedAt = baseNow - 2_000L,
                    ),
                    RawEntry(
                        title = "TCS bags massive European cloud migration deal",
                        body = "Livemint report",
                        url = "https://www.livemint.com/tcs-cloud",
                        source = "Livemint",
                        publishedAt = baseNow - 1_000L,
                    ),
                )

            ops.seedItemsFromCrash(entries, symbol = "TCS", kind = ItemKind.NEWS, fetchedAt = baseNow - 5_000L)
            assertEquals(2, ops.items.size)
            assertTrue(ops.items.values.all { it.storyId == null })

            val result = store.ingest("TCS", ItemKind.NEWS, entries, excludeTokens, namesCompany, baseNow)

            assertEquals(0, result.newItems)
            assertEquals(1, result.newStoryIds.size)
            val storyId = result.newStoryIds.single()
            assertTrue(ops.items.values.all { it.storyId == storyId })
            val story = ops.stories.getValue(storyId)
            assertEquals(2, story.coverage)
            assertEquals("Moneycontrol · Livemint", story.sources)
        }

    @Test
    fun `ingest with empty entries rescues orphaned items only for matching symbol and kind`() =
        runBlocking {
            val ops = FakeStoryStoreOps()
            val store = StoryStore(ops, clock = { baseNow })
            ops.seedItem(
                orphanItem(
                    id = "tcs-news-1",
                    source = "Moneycontrol",
                    title = "TCS wins massive European cloud migration contract",
                    publishedAt = baseNow - 3_000L,
                ),
            )
            ops.seedItem(
                orphanItem(
                    id = "tcs-news-2",
                    source = "Google News · Livemint",
                    title = "TCS bags massive European cloud migration deal",
                    publishedAt = baseNow - 2_000L,
                ),
            )
            ops.seedItem(
                orphanItem(
                    id = "infy-news-1",
                    symbol = "INFY",
                    source = "Livemint",
                    title = "Infosys wins cloud contract",
                    publishedAt = baseNow - 1_000L,
                ),
            )
            ops.seedItem(
                orphanItem(
                    id = "tcs-filing-1",
                    kind = ItemKind.ANNOUNCEMENT,
                    source = "NSE filing · Acquisition",
                    title = "Acquisition of CloudCo",
                    body = "Acquisition",
                    publishedAt = baseNow - 1_000L,
                ),
            )

            val first = store.ingest("TCS", ItemKind.NEWS, emptyList(), excludeTokens, namesCompany, baseNow)

            assertEquals(0, first.newItems)
            assertEquals(1, first.newStoryIds.size)
            val rescuedStoryId = first.newStoryIds.single()
            assertEquals(rescuedStoryId, ops.items.getValue("tcs-news-1").storyId)
            assertEquals(rescuedStoryId, ops.items.getValue("tcs-news-2").storyId)
            assertEquals(2, ops.stories.getValue(rescuedStoryId).coverage)
            assertNull(ops.items.getValue("infy-news-1").storyId)
            assertNull(ops.items.getValue("tcs-filing-1").storyId)

            val second = store.ingest("TCS", ItemKind.NEWS, emptyList(), excludeTokens, namesCompany, baseNow)
            assertEquals(0, second.newItems)
            assertTrue(second.newStoryIds.isEmpty())
            assertEquals(1, ops.stories.size)
        }

    @Test
    fun `rescued announcement orphans stay unmerged and preserve routine rule tagging and url sanitization`() =
        runBlocking {
            val ops = FakeStoryStoreOps()
            val taggedTime = baseNow + 500L
            val store = StoryStore(ops, clock = { taggedTime })
            ops.seedItem(
                orphanItem(
                    id = "filing-routine",
                    kind = ItemKind.ANNOUNCEMENT,
                    source = "NSE filing · Trading Window",
                    title = "Closure of trading window for Q4 financial prep",
                    body = "Trading Window",
                    url = "https://www.nseindia.com/routine.pdf",
                    publishedAt = baseNow - 2_000L,
                ),
            )
            ops.seedItem(
                orphanItem(
                    id = "filing-material",
                    kind = ItemKind.ANNOUNCEMENT,
                    source = "NSE filing · Acquisition",
                    title = "Acquisition of majority stake in Alpha Tech Ltd",
                    body = "Acquisition",
                    url = "javascript:alert(1)",
                    publishedAt = baseNow - 1_000L,
                ),
            )

            val result = store.ingest("TCS", ItemKind.ANNOUNCEMENT, emptyList(), excludeTokens, { true }, baseNow)

            assertEquals(0, result.newItems)
            assertEquals(2, result.newStoryIds.size)
            assertEquals("filing-routine", ops.items.getValue("filing-routine").storyId)
            assertEquals("filing-material", ops.items.getValue("filing-material").storyId)

            val routineStory = ops.stories.getValue("filing-routine")
            assertEquals("rule", routineStory.taggedBy)
            assertEquals(taggedTime, routineStory.taggedAt)
            assertEquals(0.0, routineStory.sentiment)
            assertEquals(0.05, routineStory.materiality)
            assertEquals("other", routineStory.eventType)
            assertEquals(0.95, routineStory.credibility)
            assertEquals("https://www.nseindia.com/routine.pdf", routineStory.url)

            val materialStory = ops.stories.getValue("filing-material")
            assertNull(materialStory.taggedBy)
            assertNull(materialStory.taggedAt)
            assertEquals("", materialStory.url)
        }

    @Test
    fun `rescued orphan upgrades untagged recent story but never swaps already-tagged story text`() =
        runBlocking {
            val ops = FakeStoryStoreOps()
            val store = StoryStore(ops, clock = { baseNow })
            ops.seedStory(
                storyEntity(
                    id = "tagged-story",
                    title = "TCS wins massive European cloud migration contract",
                    body = "Original tagged text",
                    url = "https://blog.example.com/tagged",
                    source = "Unknown Blog",
                    publishedAt = baseNow - 5_000L,
                    taggedAt = baseNow - 4_000L,
                ),
            )
            ops.seedItem(
                orphanItem(
                    id = "orphan-higher-tier",
                    source = "Reuters",
                    title = "TCS bags massive European cloud migration deal",
                    body = "Reuters summary",
                    url = "https://www.reuters.com/tcs-cloud",
                    publishedAt = baseNow - 1_000L,
                ),
            )

            val result = store.ingest("TCS", ItemKind.NEWS, emptyList(), excludeTokens, namesCompany, baseNow)

            assertEquals(0, result.newItems)
            assertTrue(result.newStoryIds.isEmpty())
            assertEquals("tagged-story", ops.items.getValue("orphan-higher-tier").storyId)

            val updated = ops.stories.getValue("tagged-story")
            assertEquals(2, updated.coverage)
            assertEquals("Unknown Blog · Reuters", updated.sources)
            // Read, and only a blog carried it: with Reuters as the second outlet it counts from now on.
            assertEquals(listOf("tagged-story"), result.nowCountingIds)
            assertEquals("Original tagged text", updated.body)
            assertEquals("https://blog.example.com/tagged", updated.url)

            // Repeat for an untagged recent story: representative text and url must upgrade.
            val untaggedOps = FakeStoryStoreOps()
            val untaggedStore = StoryStore(untaggedOps, clock = { baseNow })
            untaggedOps.seedStory(
                storyEntity(
                    id = "untagged-story",
                    title = "TCS wins massive European cloud migration contract",
                    body = "Original untagged text",
                    url = "https://blog.example.com/untagged",
                    source = "Unknown Blog",
                    publishedAt = baseNow - 5_000L,
                    taggedAt = null,
                ),
            )
            untaggedOps.seedItem(
                orphanItem(
                    id = "orphan-reuters",
                    source = "Reuters",
                    title = "TCS bags massive European cloud migration deal",
                    body = "Reuters summary",
                    url = "https://www.reuters.com/tcs-cloud",
                    publishedAt = baseNow - 1_000L,
                ),
            )
            val untaggedResult = untaggedStore.ingest("TCS", ItemKind.NEWS, emptyList(), excludeTokens, namesCompany, baseNow)
            assertTrue(untaggedResult.nowCountingIds.isEmpty(), "not read yet, so nothing to alert on")
            val upgraded = untaggedOps.stories.getValue("untagged-story")
            assertEquals("Reuters summary", upgraded.body)
            assertEquals("https://www.reuters.com/tcs-cloud", upgraded.url)
            assertEquals("Reuters", upgraded.source)
        }

    @Test
    fun `a read story from a major outlet already counts, so a second outlet doesn't report it again`() =
        runBlocking {
            val ops = FakeStoryStoreOps()
            ops.seedStory(
                storyEntity(
                    id = "reuters-story",
                    title = "TCS wins massive European cloud migration contract",
                    body = "Reuters text",
                    url = "https://www.reuters.com/tcs",
                    source = "Reuters",
                    publishedAt = baseNow - 5_000L,
                    taggedAt = baseNow - 4_000L,
                ),
            )
            ops.seedItem(
                orphanItem(
                    id = "blog-copy",
                    source = "Unknown Blog",
                    title = "TCS bags massive European cloud migration deal",
                    publishedAt = baseNow - 1_000L,
                ),
            )
            val result =
                StoryStore(
                    ops,
                    clock = { baseNow },
                ).ingest("TCS", ItemKind.NEWS, emptyList(), excludeTokens, namesCompany, baseNow)
            assertEquals(2, ops.stories.getValue("reuters-story").coverage)
            assertTrue(result.nowCountingIds.isEmpty())
        }

    @Test
    fun `SCORE-03 a read story is read again when an item naming the event joins it`() =
        runBlocking {
            val ops = FakeStoryStoreOps()
            ops.seedStory(
                storyEntity(
                    id = "chatter",
                    title = "TCS bags massive European cloud migration deal",
                    body = "Chatter",
                    url = "https://example.com/chatter",
                    source = "Reuters",
                    publishedAt = baseNow - 5_000L,
                    taggedAt = baseNow - 4_000L,
                ).copy(sentiment = 0.2, materiality = 0.3, tagAttempts = 1),
            )
            ops.seedItem(
                orphanItem(
                    id = "event",
                    source = "Business Standard",
                    title = "TCS wins massive European cloud migration contract",
                    body = "Contract details",
                    publishedAt = baseNow - 1_000L,
                ),
            )
            StoryStore(ops, clock = { baseNow }).ingest("TCS", ItemKind.NEWS, emptyList(), excludeTokens, namesCompany, baseNow)
            val story = ops.stories.getValue("chatter")
            assertEquals("TCS wins massive European cloud migration contract", story.title)
            assertEquals("Contract details", story.body)
            assertNull(story.taggedAt)
            assertNull(story.sentiment)
            assertEquals(0, story.tagAttempts)
            assertEquals(2, story.coverage)
        }

    @Test
    fun `transaction rolls back items and stories when clustering throws mid-ingest`() =
        runBlocking {
            val ops = FakeStoryStoreOps()
            val store = StoryStore(ops, clock = { baseNow })

            val existingItem =
                orphanItem(
                    id = "existing-item",
                    source = "Livemint",
                    title = "Existing story headline",
                    publishedAt = baseNow - 10_000L,
                ).copy(storyId = "existing-story")
            ops.seedItem(existingItem)
            ops.seedStory(
                storyEntity(
                    id = "existing-story",
                    title = existingItem.title,
                    body = existingItem.body,
                    url = existingItem.url,
                    source = existingItem.source,
                    publishedAt = existingItem.publishedAt,
                ),
            )

            var setStoryCount = 0
            ops.onSetStory = { _, _ ->
                setStoryCount++
                if (setStoryCount == 2) {
                    throw IllegalStateException("Simulated failure on second item")
                }
            }

            val entries =
                listOf(
                    RawEntry(
                        title = "TCS launches semiconductor partnership in Gujarat",
                        body = "First item",
                        url = "https://www.livemint.com/semi",
                        source = "Livemint",
                        publishedAt = baseNow - 2_000L,
                    ),
                    RawEntry(
                        title = "TCS appoints new chief financial officer",
                        body = "Second item",
                        url = "https://www.moneycontrol.com/cfo",
                        source = "Moneycontrol",
                        publishedAt = baseNow - 1_000L,
                    ),
                )

            assertFailsWith<IllegalStateException> {
                store.ingest("TCS", ItemKind.NEWS, entries, excludeTokens, namesCompany, baseNow)
            }

            assertEquals(setOf("existing-item"), ops.items.keys)
            assertEquals(setOf("existing-story"), ops.stories.keys)

            ops.onSetStory = null
            val recovered = store.ingest("TCS", ItemKind.NEWS, entries, excludeTokens, namesCompany, baseNow)
            assertEquals(2, recovered.newItems)
            assertEquals(2, recovered.newStoryIds.size)
            assertEquals(3, ops.items.size)
            assertEquals(3, ops.stories.size)
            assertTrue(ops.items.values.all { it.storyId != null })
        }

    @Test
    fun `transaction rolls back and rethrows CancellationException when cancelled mid-ingest`() =
        runBlocking {
            val ops = FakeStoryStoreOps()
            val store = StoryStore(ops, clock = { baseNow })
            var insertCount = 0
            ops.onInsertStory = {
                insertCount++
                if (insertCount == 2) {
                    throw CancellationException("Worker cancelled")
                }
            }

            val entries =
                listOf(
                    RawEntry(
                        title = "TCS launches semiconductor partnership in Gujarat",
                        body = "First item",
                        url = "https://www.livemint.com/semi",
                        source = "Livemint",
                        publishedAt = baseNow - 2_000L,
                    ),
                    RawEntry(
                        title = "TCS appoints new chief financial officer",
                        body = "Second item",
                        url = "https://www.moneycontrol.com/cfo",
                        source = "Moneycontrol",
                        publishedAt = baseNow - 1_000L,
                    ),
                )

            assertFailsWith<CancellationException> {
                store.ingest("TCS", ItemKind.NEWS, entries, excludeTokens, namesCompany, baseNow)
            }

            assertTrue(ops.items.isEmpty(), "Expected inserted items to be rolled back on cancellation")
            assertTrue(ops.stories.isEmpty(), "Expected inserted stories to be rolled back on cancellation")
        }

    private fun orphanItem(
        id: String,
        symbol: String = "TCS",
        kind: String = ItemKind.NEWS,
        source: String,
        title: String,
        body: String = "Body",
        url: String = "https://example.com/$id",
        publishedAt: Long,
    ) = ItemEntity(
        id = id,
        symbol = symbol,
        kind = kind,
        source = source,
        title = title,
        body = body,
        url = url,
        publishedAt = publishedAt,
        fetchedAt = publishedAt,
        storyId = null,
    )

    private fun storyEntity(
        id: String,
        title: String,
        body: String,
        url: String,
        source: String,
        publishedAt: Long,
        taggedAt: Long? = null,
    ) = StoryEntity(
        id = id,
        symbol = "TCS",
        kind = ItemKind.NEWS,
        title = title,
        body = body,
        url = url,
        source = source,
        sourceTier = SourceTier.of(source),
        firstSeen = publishedAt,
        lastSeen = publishedAt,
        sources = StoryStore.outletName(source),
        tokens = StoryClusterer.tokens(title, excludeTokens).joinToString(" "),
        taggedAt = taggedAt,
        taggedBy = if (taggedAt != null) "llm" else null,
    )

    private class FakeStoryStoreOps : StoryStoreOps {
        val items = LinkedHashMap<String, ItemEntity>()
        val stories = LinkedHashMap<String, StoryEntity>()
        val opsOutsideTransaction = mutableListOf<String>()
        var transactionCalls = 0
        var onSetStory: ((itemId: String, storyId: String) -> Unit)? = null
        var onInsertStory: ((StoryEntity) -> Unit)? = null

        private var inTransaction = false
        private var nextItemRowId = 1L
        private var nextStoryRowId = 1L

        fun seedItem(item: ItemEntity) {
            items[item.id] = item
        }

        fun seedStory(story: StoryEntity) {
            stories[story.id] = story
        }

        /** Simulates a pre-fix crash after [insertIgnore] committed items with `storyId == null` before clustering. */
        suspend fun seedItemsFromCrash(
            entries: List<RawEntry>,
            symbol: String,
            kind: String,
            fetchedAt: Long,
        ) {
            val preFixOps =
                object : StoryStoreOps by this {
                    override suspend fun <T> withTransaction(block: suspend () -> T): T = block()

                    override suspend fun insertStory(story: StoryEntity): Long = throw IllegalStateException("crash before clustering")
                }
            runCatching {
                StoryStore(preFixOps, clock = { fetchedAt }).ingest(
                    symbol = symbol,
                    kind = kind,
                    entries = entries,
                    excludeTokens = emptySet(),
                    namesCompany = { true },
                    now = fetchedAt,
                )
            }
        }

        private fun recordOp(name: String) {
            if (!inTransaction) opsOutsideTransaction += name
        }

        override suspend fun <T> withTransaction(block: suspend () -> T): T {
            assertFalse(inTransaction, "Nested transactions are not expected")
            transactionCalls++
            val itemsSnapshot = LinkedHashMap(items)
            val storiesSnapshot = LinkedHashMap(stories)
            val itemRowSnapshot = nextItemRowId
            val storyRowSnapshot = nextStoryRowId
            inTransaction = true
            return try {
                block()
            } catch (t: Throwable) {
                items.clear()
                items.putAll(itemsSnapshot)
                stories.clear()
                stories.putAll(storiesSnapshot)
                nextItemRowId = itemRowSnapshot
                nextStoryRowId = storyRowSnapshot
                throw t
            } finally {
                inTransaction = false
            }
        }

        override suspend fun insertIgnore(items: List<ItemEntity>): List<Long> {
            recordOp("insertIgnore")
            return items.map { item ->
                if (item.id in this.items) {
                    -1L
                } else {
                    this.items[item.id] = item
                    nextItemRowId++
                }
            }
        }

        override suspend fun unassigned(
            symbol: String,
            kind: String,
        ): List<ItemEntity> {
            recordOp("unassigned")
            return items.values
                .filter { it.symbol == symbol && it.kind == kind && it.storyId == null }
                .sortedBy { it.publishedAt }
        }

        override suspend fun recentStories(
            symbol: String,
            kind: String,
            since: Long,
        ): List<StoryEntity> {
            recordOp("recentStories")
            return stories.values.filter { it.symbol == symbol && it.kind == kind && it.lastSeen >= since }
        }

        override suspend fun insertStory(story: StoryEntity): Long {
            recordOp("insertStory")
            onInsertStory?.invoke(story)
            if (story.id in stories) return -1L
            stories[story.id] = story
            return nextStoryRowId++
        }

        override suspend fun upsertStory(story: StoryEntity) {
            recordOp("upsertStory")
            stories[story.id] = story
        }

        override suspend fun setStory(
            itemId: String,
            storyId: String,
        ) {
            recordOp("setStory")
            onSetStory?.invoke(itemId, storyId)
            val existing = assertNotNull(items[itemId], "Expected item $itemId to exist before setStory")
            items[itemId] = existing.copy(storyId = storyId)
        }
    }
}
