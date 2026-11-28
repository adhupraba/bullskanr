package dev.bullskanr.ml.models

import dev.bullskanr.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * Makes sure a model file is safe to hand to native code ([ModelTrust]): a file with a catalog name must be the
 * official one. Downloads and imports check it as they finish; a file copied over USB is checked before its first
 * load (a few seconds per GB, once).
 */
object ModelVerifier {
    private const val HASH_BUFFER_BYTES = 1 shl 20

    /** The catalog entry for [name], ignoring case as shared storage does. */
    fun specFor(name: String): ModelSpec? = ModelCatalog.all.firstOrNull { it.fileName.equals(name, ignoreCase = true) }

    /** Throws [IOException] unless [file] may be loaded; hashes it first when it has a catalog name and hasn't been checked. */
    suspend fun ensureTrusted(
        file: File,
        settings: Settings,
    ) = withContext(Dispatchers.IO) {
        val spec = specFor(file.name)
        when (ModelTrust.verdict(spec?.sizeBytes, file.length(), file.lastModified(), settings.checkedModel(file.name))) {
            ModelTrust.Verdict.LOAD -> {
                Unit
            }

            ModelTrust.Verdict.REJECT -> {
                throw IOException("${file.name} isn't the official ${spec?.title} file (size differs); delete it and download again")
            }

            ModelTrust.Verdict.HASH_FIRST -> {
                if (!sha256(file).equals(spec?.sha256, ignoreCase = true)) {
                    throw IOException(
                        "${file.name} isn't the official ${spec?.title} file (checksum differs); delete it and download again",
                    )
                }
                recordChecked(file, settings)
            }
        }
    }

    /** Remembers that [file], as it is now, passed the SHA-256 check. */
    fun recordChecked(
        file: File,
        settings: Settings,
    ) = settings.setCheckedModel(file.name, ModelTrust.fingerprint(file.length(), file.lastModified()))

    /** SHA-256 of [file] as lowercase hex; stops when the coroutine is cancelled. */
    suspend fun sha256(file: File): String =
        withContext(Dispatchers.IO) {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(HASH_BUFFER_BYTES)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }
}
