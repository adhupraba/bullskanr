package dev.bullskanr.ml.models

/**
 * Whether a model file may be handed to native code. A file with a catalog name must be the official file: same size,
 * and the same SHA-256 the first time it is seen (a download or import checks it; a file copied over USB is checked
 * before its first load). The check is remembered as a [fingerprint], so a 3 GB file is hashed once, not every run.
 */
object ModelTrust {
    enum class Verdict {
        /** Load it: an official file already checked, or a file the user imported and chose themselves. */
        LOAD,

        /** Right size but not checked yet: compare its SHA-256 first. */
        HASH_FIRST,

        /** A catalog name with the wrong size: not the official file. */
        REJECT,
    }

    /** Size and modification time: changes whenever the file is replaced, so an old check can't vouch for a new file. */
    fun fingerprint(
        size: Long,
        lastModified: Long,
    ): String = "$size:$lastModified"

    /**
     * @param expectedSize the catalog size for this file name, or null when the name isn't in the catalog.
     * @param checked the fingerprint recorded when this name last passed the hash check, if any.
     */
    fun verdict(
        expectedSize: Long?,
        size: Long,
        lastModified: Long,
        checked: String?,
    ): Verdict =
        when {
            expectedSize == null -> Verdict.LOAD
            size != expectedSize -> Verdict.REJECT
            checked == fingerprint(size, lastModified) -> Verdict.LOAD
            else -> Verdict.HASH_FIRST
        }
}
