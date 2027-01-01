package dev.entangle.app.data

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import dev.entangle.app.domain.DriveImportProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import java.io.IOException

class DriveImportWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val fileId = inputData.getString(FILE_ID) ?: return Result.failure()
        val repository = LocalLibraryRepository(applicationContext)
        val account = inputData.getString(ACCOUNT)
        val linked = repository.cloudPreferences.accountEmail
        if (linked == null || (account != null && account != linked)) {
            return Result.success(workDataOf("error" to "Reconnect the selected Drive account and select the book again."))
        }
        val workId = id.toString()
        val controls = importControls(applicationContext)
        var title = "Drive book"
        var updatedAt = 0L

        fun checkControl() {
            val operation = controls.getString(workId, null)
            if (operation != null) throw StoppedImport(operation == PAUSE)
        }

        fun publish(
            phase: String,
            completed: Long = 0,
            total: Long = 0,
            force: Boolean = false,
        ) {
            val now = SystemClock.elapsedRealtime()
            if (!force && now - updatedAt < 700) return
            updatedAt = now
            setProgressAsync(workDataOf(FILE_ID to fileId, "title" to title, "phase" to phase, "completed" to completed, "total" to total))
        }

        fun failure(
            message: String?,
            retryable: Boolean = false,
        ): Result =
            Result.success(workDataOf("error" to message, FILE_ID to fileId, "title" to title, ACCOUNT to linked, "retryable" to retryable))

        return try {
            checkControl()
            publish("Checking Drive", force = true)
            val book =
                repository.importDriveFile(fileId, linked) { name, received, total ->
                    title = name
                    checkControl()
                    publish("Downloading", received, total, force = received == 0L)
                } ?: return Result.success()
            title = book.title
            publish("Preparing", force = true)
            repository.openDriveIndexWriter().use { writer ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    checkControl()
                    val progress = repository.processWithEngine(writer, book.id)
                    publish("Preparing", progress.processed.toLong(), progress.total.toLong())
                    when (progress.state) {
                        "ready" -> {
                            repository.evictLruCache()
                            repository.scheduleSemanticIndexIfNeeded(followUp = true)
                            return Result.success()
                        }
                        "paused" -> return Result.success()
                        "failed" -> return failure("${book.title}: ${progress.error}")
                    }
                    yield()
                }
            }
            @Suppress("UNREACHABLE_CODE")
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (stop: StoppedImport) {
            if (stop.paused) {
                Result.success(workDataOf(FILE_ID to fileId, "title" to title, ACCOUNT to linked, "phase" to "Paused"))
            } else {
                controls.edit { remove(workId) }
                Result.success()
            }
        } catch (error: DriveAuthorizationException) {
            failure(error.message, retryable = true)
        } catch (error: java.io.FileNotFoundException) {
            failure(error.message)
        } catch (error: IOException) {
            if (runAttemptCount < 4) Result.retry() else failure(error.message, retryable = true)
        } catch (error: Exception) {
            failure(error.message)
        }
    }

    private class StoppedImport(
        val paused: Boolean,
    ) : IOException()

    companion object {
        const val TAG = "entangle-drive-import"
        private const val FILE_ID = "fileId"
        private const val ACCOUNT = "driveAccount"
        private val enqueueLock = Mutex()
        private const val PAUSE = "pause"

        private fun importControls(context: Context) = context.getSharedPreferences("drive_import_controls", Context.MODE_PRIVATE)

        internal fun setStop(
            context: Context,
            jobId: String,
            pause: Boolean,
        ) {
            importControls(context).edit { putString(jobId, if (pause) PAUSE else "cancel") }
        }

        internal fun clearStop(
            context: Context,
            jobId: String,
        ) {
            importControls(context).edit { putString(jobId, "dismissed") }
        }

        internal fun progress(job: WorkInfo): DriveImportProgress? = job.progress.toProgress(job.id.toString())

        internal fun stopped(
            context: Context,
            job: WorkInfo,
            account: String?,
        ): DriveImportProgress? {
            if (!job.state.isFinished || job.outputData.getString(ACCOUNT) != account) return null
            val jobId = job.id.toString()
            val control = importControls(context).getString(jobId, null)
            return when {
                control == "dismissed" -> null
                control == PAUSE -> job.outputData.toProgress(jobId)
                job.outputData.getBoolean("retryable", false) ->
                    job.outputData.toProgress(jobId, phase = "Needs retry")
                else -> null
            }
        }

        private fun Data.toProgress(
            jobId: String,
            phase: String? = getString("phase"),
        ): DriveImportProgress? {
            val fileId = getString(FILE_ID) ?: return null
            val title = getString("title") ?: return null
            return DriveImportProgress(jobId, fileId, title, phase ?: return null, getLong("completed", 0), getLong("total", 0))
        }

        suspend fun enqueue(
            context: Context,
            ids: List<String>,
            account: String,
        ): Int =
            enqueueLock.withLock {
                val manager = WorkManager.getInstance(context)
                val activeTags =
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        manager
                            .getWorkInfosByTag(TAG)
                            .get()
                            .filterNot { it.state.isFinished }
                            .flatMap { it.tags }
                            .toSet()
                    }
                val requests =
                    ids.distinct().mapNotNull { id ->
                        val accountId = java.util.UUID.nameUUIDFromBytes(account.toByteArray())
                        val tag = "drive-file:$accountId:$id"
                        if (tag in activeTags) return@mapNotNull null
                        OneTimeWorkRequestBuilder<DriveImportWorker>()
                            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                            .setInputData(workDataOf(FILE_ID to id, ACCOUNT to account))
                            .addTag(TAG)
                            .addTag(tag)
                            .build()
                    }
                if (requests.isEmpty()) return@withLock 0
                val head = manager.beginUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, requests.first())
                requests
                    .drop(1)
                    .fold(head) { chain, request -> chain.then(request) }
                    .enqueue()
                    .await()
                requests.size
            }
    }
}
