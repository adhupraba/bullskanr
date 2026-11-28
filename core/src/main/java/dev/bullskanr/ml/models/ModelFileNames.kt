package dev.bullskanr.ml.models

/** File names for on-device model files the user imports from another app. */
object ModelFileNames {
    /** Extension of LiteRT-LM model bundles; the models folder lists only files ending in it. */
    const val EXTENSION = ".litertlm"

    /**
     * The name to save an imported model under, or null when [displayName] can't be one.
     *
     * The display name comes from whichever app provides the file, so it is untrusted: only its last path component
     * is kept, so a name like "../../x.litertlm" cannot write outside the models folder. Hidden names (leading dot,
     * including ".." and a bare ".litertlm") are refused, and the extension is lower-cased so the models list sees it.
     */
    fun safeImportName(displayName: String?): String? {
        val name = displayName?.substringAfterLast('/')?.substringAfterLast('\\')?.trim() ?: return null
        if (name.startsWith(".") || !name.endsWith(EXTENSION, ignoreCase = true)) return null
        return name.dropLast(EXTENSION.length) + EXTENSION
    }
}
