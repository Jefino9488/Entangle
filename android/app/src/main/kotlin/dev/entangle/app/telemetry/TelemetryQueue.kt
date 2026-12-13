package dev.entangle.app.telemetry

import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Bounded, persistent offline queue for Entangle telemetry events with duplicate suppression,
 * age-based eviction, safe recovery from corrupt lines, and separate bounded diagnostic logs.
 *
 * All queue operations execute asynchronously on a single background executor so Compose rendering,
 * PDF reading, and semantic retrieval never block.
 */
class TelemetryQueue(
    private val queueDir: File,
    private val maxQueueEvents: Int = DEFAULT_MAX_EVENTS,
    private val maxEventAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val maxLogEntries: Int = DEFAULT_MAX_LOGS,
    private val dedupeWindowMs: Long = DEFAULT_DEDUPE_WINDOW_MS,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "entangle-telemetry-queue").apply { isDaemon = true }
        },
) {
    private val lock = Any()
    private val eventsFile = File(queueDir, "pending_events.jsonl")
    private val recentDedupeKeys = LinkedHashMap<String, Long>()
    private val recentLogs = ArrayDeque<TelemetryLogEntry>(maxLogEntries.coerceAtLeast(16))

    @Volatile
    private var loaded = false

    private val pendingEvents = ArrayList<QueuedTelemetryEvent>()
    private var droppedCount = 0
    private var lastFlushError: String? = null

    fun enqueueEvent(
        name: String,
        distinctId: String,
        properties: Map<String, Any>,
        dedupeKey: String? = null,
        timestampMs: Long = nowMs(),
        onQueued: (() -> Unit)? = null,
    ) {
        executor.execute {
            val inserted = enqueueBlocking(name, distinctId, properties, dedupeKey, timestampMs)
            if (inserted) {
                onQueued?.invoke()
            }
        }
    }

    internal fun enqueueBlocking(
        name: String,
        distinctId: String,
        properties: Map<String, Any>,
        dedupeKey: String? = null,
        timestampMs: Long = nowMs(),
    ): Boolean {
        synchronized(lock) {
            ensureLoadedLocked()
            pruneExpiredLocked(timestampMs)
            if (dedupeKey != null && isDuplicateLocked(dedupeKey, timestampMs)) {
                return false
            }
            val record =
                QueuedTelemetryEvent(
                    eventId = UUID.randomUUID().toString(),
                    name = name,
                    distinctId = distinctId,
                    timestampEpochMs = timestampMs,
                    dedupeKey = dedupeKey,
                    properties = TelemetryRedactor.redactProperties(properties),
                    attempts = 0,
                )
            while (pendingEvents.size >= maxQueueEvents) {
                pendingEvents.removeAt(0)
                droppedCount += 1
            }
            pendingEvents.add(record)
            if (dedupeKey != null) {
                recordDedupeLocked(dedupeKey, timestampMs)
            }
            persistLocked()
            return true
        }
    }

    fun recordLog(
        severity: String,
        category: String,
        message: String,
        attributes: Map<String, String>,
        timestampMs: Long = nowMs(),
    ) {
        executor.execute {
            recordLogBlocking(severity, category, message, attributes, timestampMs)
        }
    }

    internal fun recordLogBlocking(
        severity: String,
        category: String,
        message: String,
        attributes: Map<String, String>,
        timestampMs: Long = nowMs(),
    ) {
        val entry =
            TelemetryLogEntry(
                timestampIso = Instant.ofEpochMilli(timestampMs).toString(),
                severity = severity.lowercase(),
                category = category,
                message = TelemetryRedactor.redactString(message),
                attributes = TelemetryRedactor.redactLogAttributes(attributes),
            )
        synchronized(lock) {
            while (recentLogs.size >= maxLogEntries) {
                recentLogs.removeFirst()
            }
            recentLogs.addLast(entry)
        }
    }

    fun flushAsync(
        transport: TelemetryTransport,
        maxBatch: Int = 25,
    ) {
        executor.execute {
            flushBlocking(transport, maxBatch)
        }
    }

    internal fun flushBlocking(
        transport: TelemetryTransport,
        maxBatch: Int = 25,
    ): Int {
        if (!transport.isConfigured) {
            return 0
        }
        val batch: List<QueuedTelemetryEvent>
        synchronized(lock) {
            ensureLoadedLocked()
            pruneExpiredLocked(nowMs())
            if (pendingEvents.isEmpty()) {
                return 0
            }
            batch = pendingEvents.take(maxBatch.coerceAtLeast(1)).toList()
        }

        val deliveredIds = HashSet<String>(batch.size)
        var failureMessage: String? = null
        for (item in batch) {
            val sent =
                runCatching {
                    transport.sendEvent(
                        name = item.name,
                        distinctId = item.distinctId,
                        timestampEpochMs = item.timestampEpochMs,
                        properties = item.properties,
                    )
                }.getOrElse { error ->
                    failureMessage = error.message ?: error.javaClass.simpleName
                    false
                }
            if (sent) {
                deliveredIds.add(item.eventId)
            } else {
                if (failureMessage == null) {
                    failureMessage = "Transport declined or deferred event delivery"
                }
                break
            }
        }

        synchronized(lock) {
            if (deliveredIds.isNotEmpty()) {
                pendingEvents.removeAll { it.eventId in deliveredIds }
                lastFlushError = null
            }
            if (failureMessage != null) {
                for (i in pendingEvents.indices) {
                    val existing = pendingEvents[i]
                    if (existing.eventId !in deliveredIds) {
                        pendingEvents[i] = existing.copy(attempts = existing.attempts + 1)
                        break
                    }
                }
                lastFlushError = TelemetryRedactor.redactString(failureMessage.orEmpty())
            }
            persistLocked()
        }
        if (deliveredIds.isNotEmpty()) {
            runCatching { transport.flush() }
        }
        return deliveredIds.size
    }

    fun pendingSnapshot(): List<QueuedTelemetryEvent> =
        synchronized(lock) {
            ensureLoadedLocked()
            pendingEvents.toList()
        }

    fun recentLogsSnapshot(): List<TelemetryLogEntry> =
        synchronized(lock) {
            recentLogs.toList()
        }

    fun clearAll() {
        synchronized(lock) {
            ensureLoadedLocked()
            pendingEvents.clear()
            recentDedupeKeys.clear()
            recentLogs.clear()
            droppedCount = 0
            lastFlushError = null
            runCatching {
                if (eventsFile.exists()) {
                    eventsFile.delete()
                }
            }
        }
    }

    fun pendingCount(): Int =
        synchronized(lock) {
            ensureLoadedLocked()
            pendingEvents.size
        }

    fun droppedCount(): Int = synchronized(lock) { droppedCount }

    fun recentLogCount(): Int = synchronized(lock) { recentLogs.size }

    fun lastFlushError(): String? = synchronized(lock) { lastFlushError }

    fun awaitIdle() {
        val future = executor.submit {}
        future.get()
    }

    fun shutdown() {
        executor.shutdown()
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        runCatching {
            if (!queueDir.exists()) {
                queueDir.mkdirs()
            }
            if (eventsFile.exists()) {
                eventsFile.forEachLine(Charsets.UTF_8) { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) {
                        decodeEventLine(trimmed)?.let { pendingEvents.add(it) }
                    }
                }
                pruneExpiredLocked(nowMs())
                while (pendingEvents.size > maxQueueEvents) {
                    pendingEvents.removeAt(0)
                    droppedCount += 1
                }
            }
        }
    }

    private fun pruneExpiredLocked(currentMs: Long) {
        val cutoff = currentMs - maxEventAgeMs
        pendingEvents.removeAll { it.timestampEpochMs < cutoff }
        val iter = recentDedupeKeys.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (currentMs - entry.value > dedupeWindowMs) {
                iter.remove()
            }
        }
    }

    private fun isDuplicateLocked(
        key: String,
        currentMs: Long,
    ): Boolean {
        val lastSeen = recentDedupeKeys[key] ?: return false
        return (currentMs - lastSeen) <= dedupeWindowMs
    }

    private fun recordDedupeLocked(
        key: String,
        currentMs: Long,
    ) {
        recentDedupeKeys[key] = currentMs
        while (recentDedupeKeys.size > MAX_DEDUPE_ENTRIES) {
            val oldest = recentDedupeKeys.keys.firstOrNull() ?: break
            recentDedupeKeys.remove(oldest)
        }
    }

    private fun persistLocked() {
        runCatching {
            if (!queueDir.exists()) {
                queueDir.mkdirs()
            }
            val tmp = File(queueDir, "pending_events.jsonl.tmp")
            val content = pendingEvents.joinToString("\n", transform = ::encodeEventLine)
            tmp.writeText(if (content.isEmpty()) "" else "$content\n", Charsets.UTF_8)
            if (!tmp.renameTo(eventsFile)) {
                eventsFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun encodeEventLine(event: QueuedTelemetryEvent): String =
        TelemetryJson.encode(
            linkedMapOf(
                "eventId" to event.eventId,
                "name" to event.name,
                "distinctId" to event.distinctId,
                "timestampEpochMs" to event.timestampEpochMs,
                "dedupeKey" to event.dedupeKey,
                "properties" to event.properties,
                "attempts" to event.attempts,
            ),
        )

    @Suppress("UNCHECKED_CAST")
    private fun decodeEventLine(line: String): QueuedTelemetryEvent? {
        val obj = TelemetryJson.parseObject(line) ?: return null
        val eventId = obj["eventId"] as? String ?: return null
        val name = obj["name"] as? String ?: return null
        val distinctId = obj["distinctId"] as? String ?: return null
        val timestampMs = (obj["timestampEpochMs"] as? Number)?.toLong() ?: return null
        val dedupeKey = obj["dedupeKey"] as? String
        val rawProps = (obj["properties"] as? Map<String, Any?>) ?: emptyMap()
        val cleanProps = LinkedHashMap<String, Any>()
        for ((k, v) in rawProps) {
            if (v != null) cleanProps[k] = v
        }
        val attempts = (obj["attempts"] as? Number)?.toInt() ?: 0
        return QueuedTelemetryEvent(
            eventId = eventId,
            name = name,
            distinctId = distinctId,
            timestampEpochMs = timestampMs,
            dedupeKey = dedupeKey,
            properties = cleanProps,
            attempts = attempts,
        )
    }

    companion object {
        const val DEFAULT_MAX_EVENTS: Int = 500
        const val DEFAULT_MAX_AGE_MS: Long = 14L * 24L * 60L * 60L * 1000L
        const val DEFAULT_MAX_LOGS: Int = 250
        const val DEFAULT_DEDUPE_WINDOW_MS: Long = 3_000L
        private const val MAX_DEDUPE_ENTRIES: Int = 512
    }
}
