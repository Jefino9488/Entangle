package dev.entangle.app.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import dev.entangle.app.R
import dev.entangle.app.telemetry.EntangleTelemetry
import kotlinx.coroutines.CancellationException
import uniffi.entangle_android.EngineException
import uniffi.entangle_android.SemanticProgressRecord

class SemanticIndexWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val fingerprint = inputData.getString(FINGERPRINT) ?: return Result.failure()
        val repository = LocalLibraryRepository(applicationContext)
        val telemetry = EntangleTelemetry.clientOrNull()
        val activeMode = EntangleTelemetry.activeRetrievalMode()
        val startedMs = SystemClock.elapsedRealtime()
        return try {
            val progress = repository.semanticProgress()
            val model = progress.model
            if (model?.fingerprint != fingerprint || !model.autoIndex) return Result.success()
            if (inputData.getBoolean(SKIP_COMPLETE, false) && progress.embeddedPassages == progress.totalPassages) {
                return Result.success()
            }
            setForeground(notification(progress))
            repository.runSemanticIndex(fingerprint) { update ->
                setProgress(workDataOf("embedded" to update.embeddedPassages.toLong(), "total" to update.totalPassages.toLong()))
                setForeground(notification(update))
            }
            val finalProgress = repository.semanticProgress()
            val indexDurationMs = (SystemClock.elapsedRealtime() - startedMs).toDouble()
            val validateStartMs = SystemClock.elapsedRealtime()
            val sidecarStatus = runCatching { repository.validateHybridSemanticIndex() }.getOrNull()
            val validateMs = (SystemClock.elapsedRealtime() - validateStartMs).toDouble()
            telemetry?.onSemanticIndexGenerated(
                retrievalMode = activeMode,
                embeddedPassages = finalProgress.embeddedPassages.toInt(),
                totalPassages = finalProgress.totalPassages.toInt(),
                durationMs = indexDurationMs,
                vectorCount = sidecarStatus?.vectorCount?.toLong() ?: finalProgress.embeddedPassages.toLong(),
                documentCount = sidecarStatus?.documentCount?.toInt() ?: 0,
                success = true,
            )
            if (activeMode != "FP32_EXACT" || sidecarStatus != null) {
                telemetry?.onSemanticSidecarValidated(
                    valid = sidecarStatus != null,
                    retrievalMode = activeMode,
                    vectorCount = sidecarStatus?.vectorCount?.toLong() ?: 0L,
                    documentCount = sidecarStatus?.documentCount?.toInt() ?: 0,
                    dimensions = sidecarStatus?.dimensions?.toInt() ?: 0,
                    durationMs = validateMs,
                    failureCategory = if (sidecarStatus == null) "sidecar_missing_or_corrupt" else null,
                )
            }
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (_: EngineException.IndexBusy) {
            // A cancelled native batch can still be committing before its session is released.
            Result.retry()
        } catch (error: Exception) {
            val message = (error.message ?: "Smart Search preparation paused").take(1024)
            repository.recordSemanticIndexError(fingerprint, message)
            val totalMs = (SystemClock.elapsedRealtime() - startedMs).toDouble()
            telemetry?.onSemanticIndexGenerated(
                retrievalMode = activeMode,
                embeddedPassages = 0,
                totalPassages = 0,
                durationMs = totalMs,
                vectorCount = 0L,
                documentCount = 0,
                success = false,
                failureCategory = error.javaClass.simpleName,
            )
            telemetry?.recordError("semantic_index", error)
            Result.failure(workDataOf("error" to message))
        }
    }

    private fun notification(progress: SemanticProgressRecord): ForegroundInfo {
        val channel = "semantic-index"
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "Smart Search preparation", NotificationManager.IMPORTANCE_LOW))
        val total = progress.totalPassages.toInt()
        val embedded = progress.embeddedPassages.toInt()
        val notification =
            NotificationCompat
                .Builder(applicationContext, channel)
                .setSmallIcon(R.drawable.ic_entangle)
                .setContentTitle("Preparing books for Smart Search")
                .setContentText("$embedded of $total sections ready")
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(total, embedded, total == 0)
                .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val TAG = "entangle-semantic-index"
        private const val FINGERPRINT = "fingerprint"
        private const val SKIP_COMPLETE = "skipComplete"
        private const val NOTIFICATION_ID = 1874

        fun workName(fingerprint: String) = "$TAG-$fingerprint"

        suspend fun enqueue(
            context: Context,
            fingerprint: String,
            followUp: Boolean,
            skipComplete: Boolean,
        ) {
            val name = workName(fingerprint)
            val request =
                OneTimeWorkRequestBuilder<SemanticIndexWorker>()
                    .setInputData(workDataOf(FINGERPRINT to fingerprint, SKIP_COMPLETE to skipComplete))
                    .addTag(TAG)
                    .addTag(name)
                    .build()
            val policy = if (followUp) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniqueWork(name, policy, request).await()
        }

        suspend fun cancel(
            context: Context,
            fingerprint: String,
        ) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(fingerprint)).await()
        }
    }
}
