package dev.bullskanr.ml.models

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.R
import dev.bullskanr.data.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** UI-facing state of one catalog model. */
sealed interface ModelDownloadState {
    data object NotInstalled : ModelDownloadState

    data object Queued : ModelDownloadState

    data class Downloading(
        val bytes: Long,
        val total: Long,
    ) : ModelDownloadState

    data object Verifying : ModelDownloadState

    data object Installed : ModelDownloadState

    data class Failed(
        val message: String,
    ) : ModelDownloadState
}

object ModelDownloads {
    private fun workName(spec: ModelSpec) = "model-download-${spec.id}"

    fun start(
        context: Context,
        spec: ModelSpec,
        wifiOnly: Boolean,
    ) {
        val req =
            OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setInputData(workDataOf(ModelDownloadWorker.KEY_ID to spec.id))
                .setConstraints(
                    Constraints
                        .Builder()
                        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .build(),
                ).build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(spec), ExistingWorkPolicy.KEEP, req)
    }

    fun cancel(
        context: Context,
        spec: ModelSpec,
    ) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(spec))
    }

    /** Clears finished/failed job records so a deleted model shows "Download" again. */
    fun forget(context: Context) {
        WorkManager.getInstance(context).pruneWork()
    }

    /** Deletes the installed file and any partial download. */
    fun delete(
        context: Context,
        spec: ModelSpec,
    ) {
        cancel(context, spec)
        forget(context)
        val dir = BullSkanrApp.graph(context).settings.modelsDir
        File(dir, spec.fileName).delete()
        File(dir, spec.fileName + ".part").delete()
    }

    /**
     * State of the download job only. Whether the file is installed is decided by the caller from the
     * models folder, so deletes/imports show up immediately. [ModelDownloadState.Installed] here means
     * "the last download just finished".
     */
    fun observe(
        context: Context,
        spec: ModelSpec,
    ): Flow<ModelDownloadState> {
        val dir by lazy(LazyThreadSafetyMode.NONE) { BullSkanrApp.graph(context).settings.modelsDir }
        return WorkManager
            .getInstance(context)
            .getWorkInfosForUniqueWorkFlow(workName(spec))
            .map { infos ->
                val info = infos.lastOrNull()
                when (info?.state) {
                    WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                        ModelDownloadState.Queued
                    }

                    WorkInfo.State.RUNNING -> {
                        val p = info.progress
                        if (p.getBoolean(ModelDownloadWorker.KEY_VERIFYING, false)) {
                            ModelDownloadState.Verifying
                        } else {
                            val bytes =
                                if (p.keyValueMap.containsKey(ModelDownloadWorker.KEY_BYTES)) {
                                    p.getLong(ModelDownloadWorker.KEY_BYTES, 0L)
                                } else {
                                    partialBytes(dir, spec)
                                }
                            ModelDownloadState.Downloading(bytes, spec.sizeBytes)
                        }
                    }

                    WorkInfo.State.FAILED -> {
                        ModelDownloadState.Failed(info.outputData.getString(ModelDownloadWorker.KEY_ERROR) ?: "Download failed")
                    }

                    WorkInfo.State.SUCCEEDED -> {
                        ModelDownloadState.Installed
                    }

                    else -> {
                        ModelDownloadState.NotInstalled
                    }
                }
            }.flowOn(Dispatchers.IO)
            .distinctUntilChanged()
    }

    fun partialBytes(
        dir: File,
        spec: ModelSpec,
    ) = File(dir, spec.fileName + ".part").let { if (it.exists()) it.length() else 0L }
}

/**
 * Downloads a model from Hugging Face into the app's models folder.
 * Resumable (HTTP Range on a .part file), runs as a foreground job with a progress notification,
 * and verifies size + SHA-256 before the file is renamed into place.
 */
class ModelDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    companion object {
        const val KEY_ID = "id"
        const val KEY_BYTES = "bytes"
        const val KEY_VERIFYING = "verifying"
        const val KEY_ERROR = "error"
        private const val NOTIF_ID = 2003
        private const val CHANNEL = "progress"
        private const val MAX_ATTEMPTS = 5
    }

    private val spec: ModelSpec? = ModelCatalog.byId(inputData.getString(KEY_ID).orEmpty())

    private fun notification(
        text: String,
        percent: Int?,
    ) = NotificationCompat
        .Builder(applicationContext, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle("Downloading ${spec?.title ?: "model"}")
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .apply { if (percent != null) setProgress(100, percent, false) else setProgress(0, 0, true) }
        .build()

    private fun foreground(
        text: String,
        percent: Int?,
    ) = ForegroundInfo(NOTIF_ID, notification(text, percent), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

    override suspend fun getForegroundInfo() = foreground("Starting…", null)

    override suspend fun doWork(): Result {
        val spec = spec ?: return fail("Unknown model")
        val dir = BullSkanrApp.graph(applicationContext).settings.modelsDir
        val target = File(dir, spec.fileName)
        if (target.exists() && target.length() == spec.sizeBytes) return Result.success()
        val part = File(dir, spec.fileName + ".part")

        val needed = spec.sizeBytes - (if (part.exists()) part.length() else 0L)
        val free = StatFs(dir.absolutePath).availableBytes
        if (free < needed + 300L * 1024 * 1024) {
            return fail("Not enough storage: need %.1f GB free, have %.1f GB".format(needed / 1e9, free / 1e9))
        }

        runCatching { setForeground(foreground("Connecting…", null)) }
        return try {
            download(spec, part)
            setProgress(workDataOf(KEY_VERIFYING to true))
            runCatching { setForeground(foreground("Verifying file…", null)) }
            val actual = sha256(part)
            if (part.length() != spec.sizeBytes || !actual.equals(spec.sha256, ignoreCase = true)) {
                part.delete()
                return fail("Downloaded file failed verification; please try again")
            }
            val settings = BullSkanrApp.graph(applicationContext).settings
            val hadModel = settings.resolveModel() != null
            if (!part.renameTo(target)) return fail("Could not move model into place")
            // Only auto-select when this is the first model on the phone; never switch the user's choice.
            if (!hadModel) settings.modelFileName = spec.fileName
            Result.success()
        } catch (e: IOException) {
            // Network hiccup: keep the .part file and let WorkManager retry (resumes from where it stopped).
            if (runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else fail("Network error: ${e.message}")
        }
    }

    private suspend fun download(
        spec: ModelSpec,
        part: File,
    ) = withContext(Dispatchers.IO) {
        val start = if (part.exists()) part.length() else 0L
        if (start >= spec.sizeBytes) return@withContext
        val req =
            Request
                .Builder()
                .url(spec.url)
                .header("User-Agent", "BullSkanr/0.1 (Android)")
                .apply { if (start > 0) header("Range", "bytes=$start-") }
                .build()
        Http.client
            .newBuilder()
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
            .newCall(req)
            .execute()
            .use { resp ->
                if (resp.code !in listOf(200, 206)) throw IOException("HTTP ${resp.code}")
                // Server ignored the Range header: start over.
                val resumeFrom = if (resp.code == 206) start else 0L
                RandomAccessFile(part, "rw").use { out ->
                    out.setLength(resumeFrom)
                    out.seek(resumeFrom)
                    val input = resp.body.byteStream()
                    val buf = ByteArray(1 shl 20)
                    var written = resumeFrom
                    var lastPct = -1
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        val pct = (written * 100 / spec.sizeBytes).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            setProgress(workDataOf(KEY_BYTES to written))
                            runCatching {
                                setForeground(foreground("%.2f / %.2f GB".format(written / 1e9, spec.sizeBytes / 1e9), pct))
                            }
                        }
                    }
                    if (written < spec.sizeBytes) throw IOException("Connection closed at ${written / (1 shl 20)} MB")
                }
            }
    }

    private suspend fun sha256(f: File): String =
        withContext(Dispatchers.IO) {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }

    private fun fail(msg: String) = Result.failure(workDataOf(KEY_ERROR to msg))
}
