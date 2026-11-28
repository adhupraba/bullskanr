package dev.bullskanr.ml.models

/**
 * On-device models the app can download directly from Hugging Face (public, no login).
 * Size and SHA-256 are the values Hugging Face publishes for each file (checked Nov 2026),
 * used to verify the download before it is ever loaded.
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
    val all =
        listOf(
            ModelSpec(
                id = "gemma4-e4b-gpu",
                title = "Gemma 4 E4B (recommended)",
                note = "Most accurate for reading news; takes a bit longer per story.",
                fileName = "gemma-4-E4B-it-gpu.litertlm",
                url = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it-gpu.litertlm",
                sizeBytes = 3_310_938_740,
                sha256 = "ea168f5a601b543e02712f9381f26b06ddc7d4cbe2406410387c82d69b995a60",
            ),
            ModelSpec(
                id = "gemma4-e2b-gpu",
                title = "Gemma 4 E2B (faster, smaller)",
                note = "Quicker and lighter on storage, with slightly lower accuracy.",
                fileName = "gemma-4-E2B-it-gpu.litertlm",
                url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it-gpu.litertlm",
                sizeBytes = 2_340_870_772,
                sha256 = "d3cfec6ae2e027a994e51366d44dbf522ec7531a4a35fbbfcd3e9cc9b927afc1",
            ),
        )

    fun byId(id: String) = all.firstOrNull { it.id == id }
}
