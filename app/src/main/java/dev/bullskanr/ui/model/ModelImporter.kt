package dev.bullskanr.ui.model

import android.content.ContentResolver
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import dev.bullskanr.data.Settings
import dev.bullskanr.ml.models.ModelCatalog
import dev.bullskanr.ml.models.ModelFileNames
import dev.bullskanr.ml.models.ModelStorage
import dev.bullskanr.ml.models.ModelVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Copies a .litertlm file the user picked (Files, Drive, a USB stick…) into the models folder.
 *
 * The copy goes to its own temp file ([ModelFileNames.IMPORT_SUFFIX]), never a download's `.part`, and is deleted when
 * the import fails or is cancelled; leftovers from a crash go at the next [sweepStale]. Free space is checked first
 * (and while copying when the size isn't known). An existing model is never replaced, and a file with a catalog
 * model's name must be that official file (size and SHA-256), so a verified download can't be swapped for another.
 */
internal class ModelImporter(
    private val resolver: ContentResolver,
    private val modelsDir: () -> File,
    private val settings: () -> Settings,
) {
    /** What the importer reports while it works. */
    interface Listener {
        fun started(name: String)

        fun progress(fraction: Float)

        /** Copy done; now comparing a catalog-named file with the official one. */
        fun checking(name: String)
    }

    /** Temp file of the import that is copying now, so [sweepStale] leaves it alone. */
    @Volatile private var activeTemp: String? = null

    /** Copies [uri] in and returns the new file; throws with a message for the user when refused or failed. */
    suspend fun import(
        uri: Uri,
        listener: Listener,
    ): File =
        withContext(Dispatchers.IO) {
            val (rawName, size) = nameAndSize(uri)
            val name =
                requireNotNull(ModelFileNames.safeImportName(rawName)) {
                    "Pick a model file named like model${ModelFileNames.EXTENSION} (got $rawName)"
                }
            val dir = modelsDir()
            val dest = File(dir, name)
            // Belt and braces: the resolved target must sit directly in the models folder.
            check(dest.canonicalFile.parentFile == dir.canonicalFile) { "Unsafe file name: $rawName" }
            refuseClash(name, dir)
            val spec = ModelVerifier.specFor(name)
            check(spec == null || size < 0 || size == spec.sizeBytes) { "$name isn't the official ${spec?.title} file (size differs)" }
            val free = StatFs(dir.absolutePath).availableBytes
            val needed = size.coerceAtLeast(0)
            check(ModelStorage.hasRoom(free, needed)) { ModelStorage.notEnoughMessage(needed, free) }

            listener.started(name)
            val tmp = File(dir, ModelFileNames.importTempName(name))
            activeTemp = tmp.name
            var moved = false
            try {
                copy(uri, tmp, size, dir, listener)
                if (spec != null) {
                    listener.checking(name)
                    val official = tmp.length() == spec.sizeBytes && ModelVerifier.sha256(tmp).equals(spec.sha256, ignoreCase = true)
                    check(official) { "$name isn't the official ${spec.title} file (checksum differs)" }
                }
                // Again: a download of the same model may have finished while this one copied.
                refuseClash(name, dir)
                check(tmp.renameTo(dest)) { "Could not move the model into place" }
                moved = true
                if (spec != null) ModelVerifier.recordChecked(dest, settings())
                dest
            } finally {
                // Failed, refused or cancelled: never leave gigabytes behind where the model list can't show them.
                if (!moved) tmp.delete()
                activeTemp = null
            }
        }

    /** Deletes temp files left by a failed, cancelled or crashed import (and older imports' `.part` files). */
    fun sweepStale() {
        val dir = modelsDir()
        val names = dir.list().orEmpty().toList()
        val active = activeTemp // read after listing: an import that starts meanwhile has set it already
        ModelFileNames
            .staleTempFiles(names, ModelCatalog.all.map { it.fileName }.toSet(), active)
            .forEach { File(dir, it).delete() }
    }

    private fun refuseClash(
        name: String,
        dir: File,
    ) {
        ModelFileNames.clash(name, dir.list().orEmpty().toList())?.let {
            error("A model named $it is already on the phone; rename the file to import it as another model")
        }
    }

    /** Display name and size the providing app reports; an empty cursor (some providers) gets the default name. */
    private fun nameAndSize(uri: Uri): Pair<String?, Long> =
        resolver.query(uri, null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use DEFAULT_NAME to UNKNOWN_SIZE
            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx) else null
            name to (if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else UNKNOWN_SIZE)
        } ?: (DEFAULT_NAME to UNKNOWN_SIZE)

    private suspend fun copy(
        uri: Uri,
        tmp: File,
        size: Long,
        dir: File,
        listener: Listener,
    ) {
        val input = resolver.openInputStream(uri) ?: error("Couldn't open the picked file")
        input.use { inp ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(BUFFER_BYTES)
                var copied = 0L
                var nextSpaceCheck = ModelStorage.RECHECK_EVERY_BYTES
                while (true) {
                    // Closing the app or leaving the screen cancels the copy; the finally above deletes the temp file.
                    coroutineContext.ensureActive()
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    copied += n
                    if (size > 0) {
                        listener.progress(copied.toFloat() / size)
                    } else if (copied >= nextSpaceCheck) {
                        nextSpaceCheck += ModelStorage.RECHECK_EVERY_BYTES
                        check(
                            ModelStorage.hasRoom(StatFs(dir.absolutePath).availableBytes, 0),
                        ) { "Storage is almost full, so the import stopped" }
                    }
                }
            }
        }
    }

    private companion object {
        const val BUFFER_BYTES = 8 * 1024 * 1024
        const val UNKNOWN_SIZE = -1L
        const val DEFAULT_NAME = "model.litertlm"
    }
}
