package dev.entangle.app.telemetry

import android.content.Context
import com.posthog.PersonProfiles
import com.posthog.PostHog
import com.posthog.PostHogBeforeSend
import com.posthog.android.PostHogAndroid
import com.posthog.android.PostHogAndroidConfig
import com.posthog.logs.PostHogLogSeverity
import dev.entangle.app.BuildConfig
import java.util.Date
import java.util.UUID

/**
 * Isolated wrapper around the official PostHog Android SDK.
 * No other Entangle package imports `com.posthog.*`, allowing clean removal or replacement.
 *
 * Configuration notes:
 * - Anonymous events only (`PersonProfiles.IDENTIFIED_ONLY`, `getAnonymousId` bound to install UUID).
 * - Session replay and unrestricted UI autocapture stay disabled.
 * - Redaction hooks run via both pre-submission sanitizer and PostHog `beforeSend` / `logs.addBeforeSend`.
 * - Every SDK operation fails safely without throwing into host code.
 */
class PostHogTelemetryClient(
    context: Context,
    private val apiKey: String = BuildConfig.POSTHOG_API_KEY,
    private val host: String = BuildConfig.POSTHOG_HOST,
) : TelemetryTransport {
    private val appContext = context.applicationContext

    @Volatile
    private var initialized = false

    @Volatile
    private var optedOut = true

    @Volatile
    private var currentIdentity: TelemetryInstallIdentity? = null

    override val name: String = "posthog-android"

    override val isConfigured: Boolean
        get() = apiKey.isNotBlank() && initialized

    override fun initialize(
        identity: TelemetryInstallIdentity,
        optOut: Boolean,
    ) {
        currentIdentity = identity
        optedOut = optOut
        if (apiKey.isBlank()) {
            return
        }
        runCatching {
            val installUuid = runCatching { UUID.fromString(identity.installId) }.getOrElse { UUID.randomUUID() }
            val config =
                PostHogAndroidConfig(
                    projectToken = apiKey.trim(),
                    host = host.trim().ifBlank { "https://us.i.posthog.com" },
                    captureApplicationLifecycleEvents = false,
                    captureDeepLinks = false,
                    captureScreenViews = false,
                    capturePushNotificationSubscriptions = false,
                    capturePushNotificationOpened = false,
                ).apply {
                    this.optOut = optOut
                    sessionReplay = false
                    surveys = false
                    personProfiles = PersonProfiles.IDENTIFIED_ONLY
                    setDefaultPersonProperties = false
                    flushAt = 15
                    flushIntervalSeconds = 20
                    maxQueueSize = 1000
                    maxBatchSize = 50
                    errorTrackingConfig.autoCapture = false
                    getAnonymousId = { _ -> installUuid }
                    addBeforeSend(
                        PostHogBeforeSend { event ->
                            val cleanProps = TelemetryRedactor.redactProperties(event.properties ?: emptyMap())
                            event.copy(properties = cleanProps.toMutableMap())
                        },
                    )
                    logs.serviceName = "entangle-android"
                    logs.serviceVersion = identity.appVersion
                    logs.environment = identity.buildType
                    logs.resourceAttributes =
                        TelemetryRedactor.redactProperties(
                            mapOf(
                                "device.model" to identity.deviceModel,
                                "os.version" to identity.androidVersion,
                                "tester.alias" to identity.testerAlias,
                            ),
                        )
                    logs.rateCapMaxLogs = 120
                    logs.rateCapWindowSeconds = 10
                    logs.maxBufferSize = 500
                    logs.addBeforeSend { record ->
                        record.copy(
                            body = TelemetryRedactor.redactString(record.body),
                            attributes = TelemetryRedactor.redactProperties(record.attributes),
                        )
                    }
                }
            PostHogAndroid.setup(appContext, config)
            registerIdentitySuperProperties(identity)
            if (optOut) {
                PostHog.optOut()
            } else {
                PostHog.optIn()
            }
            initialized = true
        }
    }

    override fun updateIdentity(identity: TelemetryInstallIdentity) {
        currentIdentity = identity
        if (!isConfigured) return
        runCatching {
            registerIdentitySuperProperties(identity)
        }
    }

    override fun setOptOut(optOut: Boolean) {
        optedOut = optOut
        if (!isConfigured) return
        runCatching {
            if (optOut) {
                PostHog.optOut()
            } else {
                PostHog.optIn()
                currentIdentity?.let(::registerIdentitySuperProperties)
            }
        }
    }

    override fun sendEvent(
        name: String,
        distinctId: String,
        timestampEpochMs: Long,
        properties: Map<String, Any>,
    ): Boolean {
        if (!isConfigured || optedOut) return false
        return runCatching {
            val sanitized = TelemetryRedactor.redactProperties(properties)
            PostHog.capture(
                event = name,
                distinctId = distinctId,
                properties = sanitized,
                timestamp = Date(timestampEpochMs),
            )
            true
        }.getOrDefault(false)
    }

    override fun sendLog(
        severity: String,
        message: String,
        attributes: Map<String, Any>,
    ): Boolean {
        if (!isConfigured || optedOut) return false
        return runCatching {
            val mappedSeverity = PostHogLogSeverity.from(severity) ?: PostHogLogSeverity.INFO
            val cleanMessage = TelemetryRedactor.redactString(message)
            if (cleanMessage.isBlank()) return false
            val cleanAttrs = TelemetryRedactor.redactProperties(attributes)
            PostHog.logger.log(cleanMessage, severity = mappedSeverity, attributes = cleanAttrs)
            true
        }.getOrDefault(false)
    }

    override fun captureError(
        throwable: Throwable,
        properties: Map<String, Any>,
    ) {
        if (!isConfigured || optedOut) return
        runCatching {
            val cleanProps = TelemetryRedactor.redactProperties(properties)
            PostHog.captureException(throwable, properties = cleanProps)
        }
    }

    override fun flush() {
        if (!isConfigured || optedOut) return
        runCatching { PostHog.flush() }
    }

    override fun shutdown() {
        if (!initialized) return
        initialized = false
        runCatching { PostHog.close() }
    }

    private fun registerIdentitySuperProperties(identity: TelemetryInstallIdentity) {
        PostHog.register(TelemetrySchema.Props.INSTALL_ID, identity.installId)
        PostHog.register(TelemetrySchema.Props.TESTER_ALIAS, identity.testerAlias)
        PostHog.register(TelemetrySchema.Props.APP_VERSION, identity.appVersion)
        PostHog.register(TelemetrySchema.Props.BUILD_TYPE, identity.buildType)
        PostHog.register(TelemetrySchema.Props.ANDROID_VERSION, identity.androidVersion)
        PostHog.register(TelemetrySchema.Props.DEVICE_MODEL, identity.deviceModel)
        PostHog.register(TelemetrySchema.Props.RETRIEVAL_MODE, identity.retrievalMode)
    }
}
