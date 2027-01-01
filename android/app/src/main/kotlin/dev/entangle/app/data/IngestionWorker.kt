package dev.entangle.app.data

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.entangle.app.telemetry.EntangleTelemetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

class IngestionWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(DOCUMENT_ID) ?: return Result.failure()
        val processor = LocalLibraryRepository(applicationContext)
        val initialDoc = runCatching { processor.findDocument(id) }.getOrNull()
        val sourceType = if (initialDoc?.sourceProvider == "google_drive") "google_drive" else "local"
        val telemetry = EntangleTelemetry.clientOrNull()
        val startedMs = SystemClock.elapsedRealtime()
        var extractionMs = 0.0
        var indexMs = 0.0
        telemetry?.onPdfImportStarted(
            documentId = id,
            sourceType = sourceType,
            mediaType = initialDoc?.mediaType ?: "application/octet-stream",
            sizeBytes = initialDoc?.fileSizeBytes ?: 0L,
        )
        return try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val stepStart = SystemClock.elapsedRealtime()
                val progress = processor.processDocument(id)
                val stepMs = (SystemClock.elapsedRealtime() - stepStart).toDouble()
                if (progress.state == "extracting") {
                    extractionMs += stepMs
                } else {
                    indexMs += stepMs
                }
                setProgress(
                    workDataOf(
                        DOCUMENT_ID to id,
                        "state" to progress.state,
                        "processed" to progress.processed,
                        "total" to progress.total,
                    ),
                )
                when (progress.state) {
                    "ready", "paused" -> {
                        if (progress.state == "ready") {
                            val updatedDoc = runCatching { processor.findDocument(id) }.getOrNull()
                            val pageCount =
                                if (updatedDoc?.mediaType == "application/pdf") {
                                    runCatching { processor.indexedPdfPageCount(id) }.getOrDefault(0)
                                } else {
                                    progress.total
                                }
                            val method =
                                if (Build.VERSION.SDK_INT >= 35 && updatedDoc?.mediaType == "application/pdf") {
                                    "android_pdf_renderer"
                                } else {
                                    "native_rust"
                                }
                            telemetry?.onPdfImportCompleted(
                                documentId = id,
                                sourceType = sourceType,
                                extractionDurationMs = extractionMs,
                                indexDurationMs = indexMs,
                                passageCount = updatedDoc?.indexedPassages ?: progress.processed,
                                pageCount = pageCount,
                                extractionMethod = method,
                            )
                        }
                        processor.scheduleSemanticIndexIfNeeded(followUp = true)
                        return Result.success()
                    }
                    "failed" -> {
                        val totalMs = (SystemClock.elapsedRealtime() - startedMs).toDouble()
                        telemetry?.onPdfImportFailed(
                            documentId = id,
                            sourceType = sourceType,
                            failureCategory = classifyIngestionFailure(progress.error),
                            durationMs = totalMs,
                        )
                        val message = progress.error ?: "Document processing failed"
                        return if (IngestionOutcomePolicy.shouldRetry(runAttemptCount, message)) {
                            Result.retry()
                        } else {
                            Result.failure(workDataOf("error" to message))
                        }
                    }
                }
                yield()
            }
            @Suppress("UNREACHABLE_CODE")
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val totalMs = (SystemClock.elapsedRealtime() - startedMs).toDouble()
            telemetry?.onPdfImportFailed(
                documentId = id,
                sourceType = sourceType,
                failureCategory = classifyIngestionFailure(error.message),
                durationMs = totalMs,
                throwable = error,
            )
            val message = error.message ?: "Document processing failed"
            if (IngestionOutcomePolicy.shouldRetry(runAttemptCount, message)) {
                Result.retry()
            } else {
                Result.failure(workDataOf("error" to message))
            }
        }
    }

    private fun classifyIngestionFailure(rawError: String?): String {
        val msg = rawError?.lowercase().orEmpty()
        return when {
            msg.contains("password") || msg.contains("encrypt") -> "encrypted_or_locked"
            msg.contains("page") || msg.contains("pdf") -> "pdf_parse_error"
            msg.contains("empty") || msg.contains("no text") -> "empty_or_scanned_text"
            msg.contains("memory") -> "out_of_memory"
            msg.isBlank() -> "unknown"
            else -> "processing_error"
        }
    }

    companion object {
        const val DOCUMENT_ID = "documentId"
        const val TAG = "entangle-ingestion"

        fun enqueue(
            context: Context,
            documentId: String,
            replace: Boolean = false,
        ) {
            val request =
                OneTimeWorkRequestBuilder<IngestionWorker>()
                    .setInputData(Data.Builder().putString(DOCUMENT_ID, documentId).build())
                    .addTag(TAG)
                    .build()
            val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniqueWork("ingest-$documentId", policy, request)
        }
    }
}
