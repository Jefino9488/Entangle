package dev.entangle.app.telemetry

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import dev.entangle.app.BuildConfig
import java.util.UUID

/**
 * Abstract key-value store enabling pure JVM tests without Android SharedPreferences mocks.
 */
interface TelemetryPrefsStorage {
    fun getString(
        key: String,
        defaultValue: String?,
    ): String?

    fun putString(
        key: String,
        value: String?,
    )

    fun getBoolean(
        key: String,
        defaultValue: Boolean,
    ): Boolean

    fun putBoolean(
        key: String,
        value: Boolean,
    )

    fun contains(key: String): Boolean
}

class SharedPrefsTelemetryStorage(
    private val prefs: SharedPreferences,
) : TelemetryPrefsStorage {
    override fun getString(
        key: String,
        defaultValue: String?,
    ): String? = prefs.getString(key, defaultValue)

    override fun putString(
        key: String,
        value: String?,
    ) {
        prefs
            .edit()
            .apply {
                if (value == null) remove(key) else putString(key, value)
            }.apply()
    }

    override fun getBoolean(
        key: String,
        defaultValue: Boolean,
    ): Boolean = prefs.getBoolean(key, defaultValue)

    override fun putBoolean(
        key: String,
        value: Boolean,
    ) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun contains(key: String): Boolean = prefs.contains(key)
}

class InMemoryTelemetryStorage : TelemetryPrefsStorage {
    private val values = LinkedHashMap<String, Any?>()

    override fun getString(
        key: String,
        defaultValue: String?,
    ): String? = (values[key] as? String) ?: defaultValue

    override fun putString(
        key: String,
        value: String?,
    ) {
        if (value == null) values.remove(key) else values[key] = value
    }

    override fun getBoolean(
        key: String,
        defaultValue: Boolean,
    ): Boolean = (values[key] as? Boolean) ?: defaultValue

    override fun putBoolean(
        key: String,
        value: Boolean,
    ) {
        values[key] = value
    }

    override fun contains(key: String): Boolean = values.containsKey(key)
}

data class TelemetryRuntimeMetadata(
    val appVersion: String = BuildConfig.VERSION_NAME,
    val buildType: String = BuildConfig.BUILD_TYPE,
    val androidVersion: String = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
    val deviceModel: String =
        listOf(Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty())
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { "Android" },
    val defaultTelemetryEnabled: Boolean = BuildConfig.TELEMETRY_DEFAULT_ENABLED,
    val defaultTesterAlias: String = BuildConfig.TELEMETRY_TESTER_ALIAS,
)

/**
 * Stores anonymous per-installation UUID, configurable debug tester alias, explicit
 * diagnostics opt-in consent, and the active retrieval mode label.
 *
 * No Google account, email, display name, or Android advertising ID is ever stored or read.
 */
class TelemetryPreferences(
    private val storage: TelemetryPrefsStorage,
    private val metadata: TelemetryRuntimeMetadata = TelemetryRuntimeMetadata(),
) {
    fun installId(): String {
        val existing = storage.getString(KEY_INSTALL_ID, null)?.trim()
        if (!existing.isNullOrEmpty() && isValidUuid(existing)) {
            return existing
        }
        val generated = UUID.randomUUID().toString()
        storage.putString(KEY_INSTALL_ID, generated)
        return generated
    }

    fun testerAlias(): String {
        val fallback = TelemetryRedactor.sanitizeTesterAlias(metadata.defaultTesterAlias, "tester_01")
        val raw = storage.getString(KEY_TESTER_ALIAS, null) ?: fallback
        return TelemetryRedactor.sanitizeTesterAlias(raw, fallback)
    }

    fun setTesterAlias(alias: String): String {
        val fallback = TelemetryRedactor.sanitizeTesterAlias(metadata.defaultTesterAlias, "tester_01")
        val normalized = TelemetryRedactor.sanitizeTesterAlias(alias, fallback)
        storage.putString(KEY_TESTER_ALIAS, normalized)
        return normalized
    }

    fun hasUserTelemetryPreference(): Boolean = storage.contains(KEY_TELEMETRY_ENABLED)

    fun isTelemetryEnabled(): Boolean =
        if (storage.contains(KEY_TELEMETRY_ENABLED)) {
            storage.getBoolean(KEY_TELEMETRY_ENABLED, metadata.defaultTelemetryEnabled)
        } else {
            metadata.defaultTelemetryEnabled
        }

    fun setTelemetryEnabled(enabled: Boolean) {
        storage.putBoolean(KEY_TELEMETRY_ENABLED, enabled)
    }

    fun activeRetrievalMode(): String = storage.getString(KEY_RETRIEVAL_MODE, DEFAULT_RETRIEVAL_MODE) ?: DEFAULT_RETRIEVAL_MODE

    fun setActiveRetrievalMode(mode: String) {
        val cleaned = mode.trim().uppercase().ifBlank { DEFAULT_RETRIEVAL_MODE }
        storage.putString(KEY_RETRIEVAL_MODE, cleaned)
    }

    fun snapshotIdentity(): TelemetryInstallIdentity =
        TelemetryInstallIdentity(
            installId = installId(),
            testerAlias = testerAlias(),
            appVersion = metadata.appVersion,
            buildType = metadata.buildType,
            androidVersion = metadata.androidVersion,
            deviceModel = metadata.deviceModel,
            retrievalMode = activeRetrievalMode(),
        )

    private fun isValidUuid(candidate: String): Boolean = runCatching { UUID.fromString(candidate) }.isSuccess

    companion object {
        private const val PREFS_NAME = "entangle_telemetry_prefs"
        private const val KEY_INSTALL_ID = "install_id"
        private const val KEY_TESTER_ALIAS = "tester_alias"
        private const val KEY_TELEMETRY_ENABLED = "telemetry_enabled"
        private const val KEY_RETRIEVAL_MODE = "active_retrieval_mode"
        const val DEFAULT_RETRIEVAL_MODE = "FP32_EXACT"

        fun create(
            context: Context,
            metadata: TelemetryRuntimeMetadata = TelemetryRuntimeMetadata(),
        ): TelemetryPreferences {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return TelemetryPreferences(SharedPrefsTelemetryStorage(prefs), metadata)
        }
    }
}
