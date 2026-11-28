package dev.bullskanr.ml.models

/** File names in the on-device models folder: imported names, temp files, and which model a run may pick on its own. */
object ModelFileNames {
    /** Extension of LiteRT-LM model bundles; the models folder lists only files ending in it. */
    const val EXTENSION = ".litertlm"

    /** A catalog download in progress; kept between attempts so the download can resume. */
    const val PART_SUFFIX = ".part"

    /** An import in progress. Its own suffix, so an import never truncates or resumes a download's [PART_SUFFIX] file. */
    const val IMPORT_SUFFIX = ".import"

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

    fun importTempName(name: String): String = name + IMPORT_SUFFIX

    /**
     * The file in [existing] that [name] would replace, or null. Compared ignoring case: shared storage treats
     * "Model.litertlm" and "model.litertlm" as one file, so a rename would silently overwrite it.
     */
    fun clash(
        name: String,
        existing: Collection<String>,
    ): String? = existing.firstOrNull { it.equals(name, ignoreCase = true) }

    /**
     * Leftover temp files to delete: every import temp file except [activeImport] (an import that is still copying),
     * and `.part` files that belong to no catalog model (older versions used `.part` for imports too). A catalog
     * model's `.part` is kept: its download resumes from it.
     */
    fun staleTempFiles(
        names: Collection<String>,
        catalogFileNames: Set<String>,
        activeImport: String?,
    ): List<String> =
        names.filter { n ->
            when {
                n == activeImport -> false
                n.endsWith(IMPORT_SUFFIX) -> true
                n.endsWith(PART_SUFFIX) -> n.removeSuffix(PART_SUFFIX) !in catalogFileNames
                else -> false
            }
        }

    /**
     * The model a run uses: the one the user [selected] when it is in [files], else the first catalog model present
     * (in [catalogFileNames] order, recommended first). Any other file is never picked on its own: something copied
     * into the folder over USB must be chosen in the Model tab before native code loads it.
     */
    fun autoPick(
        files: Collection<String>,
        selected: String?,
        catalogFileNames: List<String>,
    ): String? = selected?.takeIf { it in files } ?: catalogFileNames.firstOrNull { it in files }
}
