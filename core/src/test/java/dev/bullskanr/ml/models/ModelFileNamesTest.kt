package dev.bullskanr.ml.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
}
