package dev.bullskanr.ml.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ModelCatalogTest {
    @Test fun `catalog entries are valid and unique`() {
        val ids = ModelCatalog.all.map { it.id }
        val files = ModelCatalog.all.map { it.fileName }
        assertEquals(ids.size, ids.distinct().size)
        assertEquals(files.size, files.distinct().size)
        for (spec in ModelCatalog.all) {
            assertTrue(spec.fileName.endsWith(".litertlm"), spec.fileName)
            assertTrue(spec.url.startsWith("https://huggingface.co/") && spec.url.contains("/resolve/"), spec.url)
            // MODEL-08: a fixed commit, never a branch, so the bytes can't change under the fixed SHA-256.
            assertTrue(Regex("/resolve/[0-9a-f]{40}/").containsMatchIn(spec.url), spec.url)
            assertTrue(spec.url.endsWith("/" + spec.fileName), spec.url)
            assertTrue(spec.sizeBytes > 0L, spec.id)
            assertTrue(Regex("^[0-9a-f]{64}$").matches(spec.sha256), spec.sha256)
            assertEquals(spec, ModelCatalog.byId(spec.id))
        }
    }

    @Test fun `gemma 4 e4b is recommended default in catalog`() {
        val rec = assertNotNull(ModelCatalog.all.firstOrNull())
        assertEquals("gemma4-e4b-gpu", rec.id)
        assertTrue(rec.title.contains("recommended", ignoreCase = true))
    }
}
