package dev.entangle.app.data

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest.Prompt
import com.google.android.gms.auth.api.identity.AuthorizationRequest.ResourceParameter
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import dev.entangle.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class DriveAuthorizationException(
    message: String,
) : IOException(message)

internal class GoogleDriveAuthorization(
    context: Context,
    private val preferences: CloudPreferences,
) {
    private val client by lazy { Identity.getAuthorizationClient(context.applicationContext) }

    suspend fun start(
        pickBooks: Boolean,
        switchAccount: Boolean,
    ): AuthorizationResult =
        runInterruptible(Dispatchers.IO) {
            requireConfigured()
            val email = preferences.accountEmail.takeUnless { switchAccount }
            val request = request(email).setPrompt(driveAuthorizationPrompt(pickBooks, switchAccount, hasAccount = email != null))
            if (pickBooks) {
                request
                    .addResourceParameter(ResourceParameter.PICKER_OAUTH_TRIGGER, "true")
                    .addResourceParameter(ResourceParameter.PICKER_ALLOW_MULTIPLE, "true")
                    .addResourceParameter(ResourceParameter.PICKER_MIMETYPES, driveBookMimeTypes.joinToString(","))
                    .addResourceParameter(ResourceParameter.PICKER_ALLOW_FOLDER_SELECTION, "true")
            }
            waitFor(client.authorize(request.build()))
        }

    fun readResult(data: Intent?): AuthorizationResult = translateErrors { client.getAuthorizationResultFromIntent(data) }

    fun grantedToken(result: AuthorizationResult): String {
        if (result.grantedScopes.toSet() != setOf(DRIVE_FILE_SCOPE)) {
            throw DriveAuthorizationException("Google Drive file access was denied. Reconnect to grant access.")
        }
        return result.accessToken?.takeIf { it.isNotBlank() }
            ?: throw DriveAuthorizationException("Google did not grant Drive access. Reconnect and try again.")
    }

    fun acceptAccount(
        email: String,
        accessToken: String,
    ) = synchronized(tokenLock) {
        preferences.saveDriveAccount(email)
        session = Session(email, accessToken, tokenDeadline())
    }

    // Google Play services owns the grant and its renewal. Entangle keeps only a short-lived in-memory copy.
    fun token(
        email: String,
        rejected: String? = null,
    ): String =
        synchronized(tokenLock) {
            requireConfigured()
            if (preferences.accountEmail != email) throw DriveAuthorizationException("The Google Drive account changed.")
            if (preferences.needsAuthorization) throw DriveAuthorizationException("Reconnect Google Drive to open the original.")
            val current = session?.takeIf { it.email == email }
            if (current != null && current.token != rejected && SystemClock.elapsedRealtime() < current.deadline) {
                return@synchronized current.token
            }
            try {
                if (rejected != null) waitFor(client.clearToken(ClearTokenRequest.builder().setToken(rejected).build()))
                val grant = waitFor(client.authorize(request(email).build()))
                if (grant.hasResolution()) throw DriveAuthorizationException("Reconnect Google Drive to open the original.")
                grantedToken(grant).also { session = Session(email, it, tokenDeadline()) }
            } catch (error: DriveAuthorizationException) {
                preferences.requireAuthorization(email)
                session = null
                throw error
            }
        }

    fun rejectAccount(email: String) =
        synchronized(tokenLock) {
            preferences.requireAuthorization(email)
            if (session?.email == email) session = null
        }

    suspend fun disconnect(): Boolean =
        runInterruptible(Dispatchers.IO) {
            val email =
                synchronized(tokenLock) {
                    val current = preferences.accountEmail
                    preferences.clearDriveAccount()
                    if (session?.email == current) session = null
                    current
                } ?: return@runInterruptible true
            try {
                waitFor(
                    client.revokeAccess(
                        RevokeAccessRequest
                            .builder()
                            .setAccount(account(email))
                            .setScopes(scopes)
                            .build(),
                    ),
                )
                true
            } catch (_: IOException) {
                false
            }
        }

    private fun request(email: String?): AuthorizationRequest.Builder =
        AuthorizationRequest
            .builder()
            .setRequestedScopes(scopes)
            .setOptOutIncludingGrantedScopes(true)
            .apply { if (email != null) setAccount(account(email)) }

    private fun account(email: String) = Account(email, "com.google")

    private fun <T> waitFor(task: Task<T>): T =
        translateErrors {
            try {
                Tasks.await(task, 15, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                throw IOException("Google Play services did not respond. Try again.")
            } catch (error: ExecutionException) {
                throw error.cause ?: error
            }
        }

    private fun <T> translateErrors(action: () -> T): T =
        try {
            action()
        } catch (error: ApiException) {
            throw when (error.statusCode) {
                CommonStatusCodes.DEVELOPER_ERROR ->
                    DriveAuthorizationException("Google Drive setup is invalid. Register this app's package and signing SHA-1 with Google.")
                CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.INVALID_ACCOUNT ->
                    DriveAuthorizationException("Reconnect Google Drive and select an account with file access.")
                CommonStatusCodes.CANCELED ->
                    DriveAuthorizationException("Google Drive authorization was canceled.")
                else -> IOException("Google Play services could not authorize Drive (status ${error.statusCode}). Try again.")
            }
        }

    private data class Session(
        val email: String,
        val token: String,
        val deadline: Long,
    )

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private val scopes = listOf(Scope(DRIVE_FILE_SCOPE))
        private val tokenLock = Any()
        private var session: Session? = null

        // A 401 always clears the Play services cache and requests a fresh token once.
        private fun tokenDeadline() = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(45)

        private fun requireConfigured() {
            if (!BuildConfig.GOOGLE_DRIVE_ENABLED) {
                throw DriveAuthorizationException(
                    "Google Drive is unavailable in this build. Register the Android package and signing SHA-1, " +
                        "then build with ENTANGLE_GOOGLE_DRIVE_ENABLED=true.",
                )
            }
        }
    }
}

internal fun driveAuthorizationPrompt(
    pickBooks: Boolean,
    switchAccount: Boolean,
    hasAccount: Boolean,
): Int =
    when {
        pickBooks -> Prompt.CONSENT or if (switchAccount || !hasAccount) Prompt.SELECT_ACCOUNT else Prompt.NOT_SET
        switchAccount -> Prompt.SELECT_ACCOUNT
        else -> Prompt.NOT_SET
    }

internal fun pickedDriveIds(value: String?): List<String> =
    value
        .orEmpty()
        .split(',')
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
