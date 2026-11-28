package dev.bullskanr.ml.models

/**
 * On-device models the app can download directly from Hugging Face (public, no login).
 * Size and SHA-256 are the values Hugging Face publishes for each file (checked Nov 2026),
 * used to verify the download before it is ever loaded. Each URL names a fixed commit, not `main`: the bytes behind
 * it can't change under the fixed SHA-256, so a resumed download never joins two versions of the file.
 */
data class ModelSpec(
    val id: String,
    val title: String,
    val note: String,
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
)

object ModelCatalog {
    /** Commits whose files match the sizes and SHA-256 below (checked against the Hugging Face API, 28 Nov 2026). */
    private const val E4B_COMMIT = "f254b5ba6e36f7d89cc7892e268e9877bc20f0a0"
    private const val E2B_COMMIT = "2e12bfd869b2962984f97a1f2a26807316d534cc"

    private fun huggingFace(
        repo: String,
        commit: String,
        file: String,
    ) = "https://huggingface.co/$repo/resolve/$commit/$file"

    val all =
        listOf(
            ModelSpec(
                id = "gemma4-e4b-gpu",
                title = "Gemma 4 E4B (recommended)",
                note = "Most accurate for reading news; takes a bit longer per story.",
                fileName = "gemma-4-E4B-it-gpu.litertlm",
                url = huggingFace("litert-community/gemma-4-E4B-it-litert-lm", E4B_COMMIT, "gemma-4-E4B-it-gpu.litertlm"),
                sizeBytes = 3_310_938_740,
                sha256 = "ea168f5a601b543e02712f9381f26b06ddc7d4cbe2406410387c82d69b995a60",
            ),
            ModelSpec(
                id = "gemma4-e2b-gpu",
                title = "Gemma 4 E2B (faster, smaller)",
                note = "Quicker and lighter on storage, with slightly lower accuracy.",
                fileName = "gemma-4-E2B-it-gpu.litertlm",
                url = huggingFace("litert-community/gemma-4-E2B-it-litert-lm", E2B_COMMIT, "gemma-4-E2B-it-gpu.litertlm"),
                sizeBytes = 2_340_870_772,
                sha256 = "d3cfec6ae2e027a994e51366d44dbf522ec7531a4a35fbbfcd3e9cc9b927afc1",
            ),
        )

    fun byId(id: String) = all.firstOrNull { it.id == id }
}
