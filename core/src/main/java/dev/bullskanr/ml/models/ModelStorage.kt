package dev.bullskanr.ml.models

/** Free-space rules for writing multi-GB model files, so a download or import never fills the phone. */
object ModelStorage {
    /** Space left free after a model file is written (other apps and the database still need room). */
    const val FREE_MARGIN_BYTES = 300L * 1024 * 1024

    /** When the size of an import isn't known up front, free space is checked again after every this many bytes. */
    const val RECHECK_EVERY_BYTES = 256L * 1024 * 1024

    /** True when [availableBytes] can take [neededBytes] more and still keep [FREE_MARGIN_BYTES] free. */
    fun hasRoom(
        availableBytes: Long,
        neededBytes: Long,
    ): Boolean = availableBytes >= neededBytes + FREE_MARGIN_BYTES

    /** "Not enough storage: need 4.2 GB free, have 2.0 GB" (decimal GB, as Android's storage settings show). */
    fun notEnoughMessage(
        neededBytes: Long,
        availableBytes: Long,
    ): String = "Not enough storage: need %.1f GB free, have %.1f GB".format((neededBytes + FREE_MARGIN_BYTES) / GB, availableBytes / GB)

    private const val GB = 1e9
}
