package dev.bullskanr.ml.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelFileNamesTest {
    @Test fun `plain model names are kept`() {
        assertEquals("gemma.litertlm", ModelFileNames.safeImportName("gemma.litertlm"))
        assertEquals("gemma.litertlm", ModelFileNames.safeImportName("  gemma.litertlm "))
    }

    @Test fun `folder parts are dropped so a name cannot leave the models folder`() {
        assertEquals("x.litertlm", ModelFileNames.safeImportName("../../databases/x.litertlm"))
        assertEquals("x.litertlm", ModelFileNames.safeImportName("Download/x.litertlm"))
        assertEquals("x.litertlm", ModelFileNames.safeImportName("..\\..\\x.litertlm"))
    }

    @Test fun `the extension is matched in any case and saved lower-case`() {
        assertEquals("MODEL.litertlm", ModelFileNames.safeImportName("MODEL.LITERTLM"))
    }

    @Test fun `hidden, empty, missing and wrong-type names are refused`() {
        assertNull(ModelFileNames.safeImportName(null))
        assertNull(ModelFileNames.safeImportName(""))
        assertNull(ModelFileNames.safeImportName(".."))
        assertNull(ModelFileNames.safeImportName("a/.."))
        assertNull(ModelFileNames.safeImportName(".litertlm"))
        assertNull(ModelFileNames.safeImportName(".gemma.litertlm"))
        assertNull(ModelFileNames.safeImportName("model.bin"))
        assertNull(ModelFileNames.safeImportName("model.litertlm/"))
    }

    private val catalog = listOf("gemma-4-E4B-it-gpu.litertlm", "gemma-4-E2B-it-gpu.litertlm")

    @Test fun `MODEL-02 imports use their own temp suffix, never a download's part file`() {
        val tmp = ModelFileNames.importTempName("gemma-4-E4B-it-gpu.litertlm")
        assertEquals("gemma-4-E4B-it-gpu.litertlm.import", tmp)
        assertFalse(tmp.endsWith(ModelFileNames.PART_SUFFIX))
    }

    @Test fun `MODEL-04 a name that differs only in case still clashes`() {
        assertEquals("Gemma.litertlm", ModelFileNames.clash("gemma.litertlm", listOf("other.litertlm", "Gemma.litertlm")))
        assertNull(ModelFileNames.clash("new.litertlm", listOf("gemma.litertlm", "new.litertlm.import")))
    }

    @Test fun `MODEL-03 leftover temp files are swept, live ones kept`() {
        val names =
            listOf(
                "gemma-4-E4B-it-gpu.litertlm",
                "gemma-4-E4B-it-gpu.litertlm.part", // a paused download: resumes from it
                "custom.litertlm.part", // an older version's import temp file
                "custom.litertlm.import", // a crashed import
                "copying.litertlm.import", // the import running now
            )
        assertEquals(
            listOf("custom.litertlm.part", "custom.litertlm.import"),
            ModelFileNames.staleTempFiles(names, catalog.toSet(), activeImport = "copying.litertlm.import"),
        )
    }

    @Test fun `SEC-10 only the selected file or a catalog model is picked`() {
        assertEquals("mine.litertlm", ModelFileNames.autoPick(listOf("mine.litertlm", catalog[1]), "mine.litertlm", catalog))
        assertEquals(catalog[1], ModelFileNames.autoPick(listOf("dropped.litertlm", catalog[1]), null, catalog))
        assertEquals(catalog[0], ModelFileNames.autoPick(catalog.reversed(), "deleted.litertlm", catalog))
        assertNull(ModelFileNames.autoPick(listOf("dropped.litertlm"), null, catalog), "an unknown file is never picked on its own")
    }

    @Test fun `SEC-10 a catalog name loads only as the official file, checked once`() {
        val size = 3_310_938_740L
        assertEquals(ModelTrust.Verdict.LOAD, ModelTrust.verdict(expectedSize = null, size = 5, lastModified = 1, checked = null))
        assertEquals(ModelTrust.Verdict.REJECT, ModelTrust.verdict(size, size - 1, 1, null))
        assertEquals(ModelTrust.Verdict.HASH_FIRST, ModelTrust.verdict(size, size, 1, null))
        assertEquals(ModelTrust.Verdict.LOAD, ModelTrust.verdict(size, size, 1, ModelTrust.fingerprint(size, 1)))
        // Replaced since the check (new modification time): checked again.
        assertEquals(ModelTrust.Verdict.HASH_FIRST, ModelTrust.verdict(size, size, 2, ModelTrust.fingerprint(size, 1)))
    }

    @Test fun `MODEL-05 a model is written only with room to spare`() {
        val gb = 1_000_000_000L
        assertTrue(ModelStorage.hasRoom(availableBytes = 5 * gb, neededBytes = 4 * gb))
        assertFalse(ModelStorage.hasRoom(availableBytes = 4 * gb + ModelStorage.FREE_MARGIN_BYTES - 1, neededBytes = 4 * gb))
        assertEquals("Not enough storage: need 4.3 GB free, have 2.0 GB", ModelStorage.notEnoughMessage(4 * gb, 2 * gb))
    }
}
