package dev.bullskanr.pipeline

/**
 * The model reading news right now, shown while a run is in progress.
 * [note] says why it isn't the chosen hosted model (e.g. "OpenAI usage ran out, so the phone reads the rest").
 */
data class ActiveModel(
    val name: String,
    val onPhone: Boolean,
    val note: String? = null,
) {
    companion object {
        /** "gemma-4-E4B-it-gpu.litertlm · GPU" → "gemma-4-E4B-it-gpu · GPU". */
        fun phoneName(description: String) = description.replace(Regex("""\.(litertlm|task|bin)\b"""), "")
    }
}
