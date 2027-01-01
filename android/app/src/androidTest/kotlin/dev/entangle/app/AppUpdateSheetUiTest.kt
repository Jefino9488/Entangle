package dev.entangle.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.data.AppUpdateManager
import dev.entangle.app.data.AppUpdateProtocol
import dev.entangle.app.data.AppUpdateTransport
import dev.entangle.app.domain.AppUpdateRelease
import dev.entangle.app.domain.AppUpdateState
import dev.entangle.app.ui.AppUpdateSheet
import dev.entangle.app.ui.EntangleTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class AppUpdateSheetUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun appUpdateSheetRendersReleaseNotesProgressAndInstallStates() {
        var downloads = 0
        var installs = 0
        var toggles = 0
        val release =
            AppUpdateRelease(
                tagName = "v0.2.0",
                versionName = "0.2.0",
                title = "Entangle v0.2.0",
                notes = "Material 3 Expressive animations and in-app updater.",
                publishedAtIso = "2026-12-13T17:00:00Z",
                prerelease = true,
                apkName = "entangle-0.2.0.apk",
                apkUrl = "https://github.com/Jefino9488/Entangle/releases/download/v0.2.0/entangle-0.2.0.apk",
                apkSizeBytes = 54_000_000L,
            )
        compose.setContent {
            EntangleTheme(dark = false) {
                AppUpdateSheet(
                    state =
                        AppUpdateState(
                            currentVersionName = "0.1.0-debug",
                            currentVersionCode = 1,
                            includePreReleases = true,
                            availableRelease = release,
                        ),
                    onCheck = {},
                    onDownload = { downloads++ },
                    onCancelDownload = {},
                    onInstallReady = { installs++ },
                    onTogglePreReleases = { toggles++ },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithTag("availableUpdateCard").assertIsDisplayed()
        compose.onNodeWithText("Material 3 Expressive animations and in-app updater.").assertIsDisplayed()
        compose.onNodeWithTag("includePreReleasesSwitch").performClick()
        compose.onNodeWithTag("downloadUpdateButton").performClick()
        compose.runOnIdle {
            assertEquals(1, toggles)
            assertEquals(1, downloads)
            assertEquals(0, installs)
        }
    }

    @Test
    fun githubReleaseJsonParserFiltersDraftsUnsignedApksAndBuildVariant() {
        val json =
            """
            [
              {
                "tag_name": "v0.3.0",
                "name": "Draft Release",
                "draft": true,
                "prerelease": false,
                "assets": [
                  {"name": "entangle-0.3.0-universal.apk", "browser_download_url": "https://github.com/Jefino9488/Entangle/releases/download/v0.3.0/entangle-0.3.0-universal.apk", "size": 50000000}
                ]
              },
              {
                "tag_name": "v0.2.1",
                "name": "Entangle v0.2.1",
                "draft": false,
                "prerelease": true,
                "assets": [
                  {"name": "entangle-0.2.1-unsigned.apk", "browser_download_url": "https://github.com/Jefino9488/Entangle/releases/download/v0.2.1/entangle-0.2.1-unsigned.apk", "size": 52000000},
                  {"name": "entangle-0.2.1-universal.apk", "browser_download_url": "https://github.com/Jefino9488/Entangle/releases/download/v0.2.1/entangle-0.2.1-universal.apk", "size": 84000000},
                  {"name": "entangle-0.2.1-arm64-v8a.apk", "browser_download_url": "https://github.com/Jefino9488/Entangle/releases/download/v0.2.1/entangle-0.2.1-arm64-v8a.apk", "size": 54000000},
                  {"name": "entangle-0.2.1-debug.apk", "browser_download_url": "https://github.com/Jefino9488/Entangle/releases/download/v0.2.1/entangle-0.2.1-debug.apk", "size": 95000000},
                  {"name": "SHA256SUMS.txt", "browser_download_url": "https://github.com/Jefino9488/Entangle/releases/download/v0.2.1/SHA256SUMS.txt", "size": 256}
                ]
              }
            ]
            """.trimIndent()
        val arm64Rel =
            AppUpdateProtocol.selectLatestUpdate(
                releasesJson = json,
                currentVersionName = "0.1.0",
                currentIsDebug = false,
                includePreReleases = true,
                preferredAbis = listOf("arm64-v8a", "armeabi-v7a"),
            )
        assertNotNull(arm64Rel)
        assertEquals("entangle-0.2.1-arm64-v8a.apk", arm64Rel!!.apkName)
        assertNotNull(arm64Rel.sha256Url)

        val x86UniversalRel =
            AppUpdateProtocol.selectLatestUpdate(
                releasesJson = json,
                currentVersionName = "0.1.0",
                currentIsDebug = false,
                includePreReleases = true,
                preferredAbis = listOf("x86_64"),
            )
        assertNotNull(x86UniversalRel)
        assertEquals("entangle-0.2.1-universal.apk", x86UniversalRel!!.apkName)

        val dbg =
            AppUpdateProtocol.selectLatestUpdate(
                releasesJson = json,
                currentVersionName = "0.1.0-debug",
                currentIsDebug = true,
                includePreReleases = true,
                preferredAbis = listOf("arm64-v8a"),
            )
        assertNotNull(dbg)
        assertEquals("entangle-0.2.1-debug.apk", dbg!!.apkName)
        assertNull(
            AppUpdateProtocol.selectLatestUpdate(
                releasesJson = json,
                currentVersionName = "0.1.0",
                currentIsDebug = false,
                includePreReleases = false,
                preferredAbis = listOf("arm64-v8a"),
            ),
        )
    }

    @Test
    fun managerVerifiesApkPackageChecksumAndBuildsFileProviderInstallUri() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val selfApk = File(context.applicationInfo.sourceDir)
            assertTrue("Installed test target APK should exist", selfApk.isFile)
            val digest = MessageDigest.getInstance("SHA-256")
            selfApk.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val apkHash = digest.digest().joinToString("") { "%02x".format(it) }
            val releaseJson =
                """
                [
                  {
                    "tag_name": "v99.0.0",
                    "name": "Entangle v99.0.0",
                    "draft": false,
                    "prerelease": true,
                    "assets": [
                      {"name": "entangle-99.0.0.apk", "browser_download_url": "https://github.com/Jefino9488/Entangle/releases/download/v99.0.0/entangle-99.0.0.apk", "size": ${selfApk.length()}},
                      {"name": "SHA256SUMS.txt", "browser_download_url": "https://github.com/Jefino9488/Entangle/releases/download/v99.0.0/SHA256SUMS.txt", "size": 120}
                    ]
                  }
                ]
                """.trimIndent()
            var checksumLine = "$apkHash  entangle-99.0.0.apk\n"
            val fakeTransport =
                object : AppUpdateTransport {
                    override suspend fun fetchText(
                        url: String,
                        accept: String,
                    ): String = if (url.endsWith("SHA256SUMS.txt")) checksumLine else releaseJson

                    override suspend fun downloadFile(
                        url: String,
                        destination: File,
                        expectedTotalBytes: Long,
                        onProgress: (Long, Long) -> Unit,
                    ) {
                        selfApk.copyTo(destination, overwrite = true)
                        onProgress(selfApk.length(), selfApk.length())
                    }
                }

            val manager = AppUpdateManager(context, fakeTransport)
            manager.clearStaleApks()
            val found = manager.checkForUpdates(includePreReleases = true, currentVersionName = "0.1.0-debug", currentIsDebug = true)
            assertNotNull(found)
            val verified = manager.downloadAndVerify(found!!) { _, _ -> }
            assertEquals(apkHash, verified.sha256Hex)
            assertTrue(verified.file.isFile)
            val installIntent = manager.buildInstallIntent(verified.file)
            assertEquals("application/vnd.android.package-archive", installIntent.type)
            assertEquals("${context.packageName}.fileprovider", installIntent.data?.authority)

            // Tampered SHA-256 must fail cleanly and clean up invalid cached APK
            checksumLine = "${"0".repeat(64)}  entangle-99.0.0.apk\n"
            manager.clearStaleApks()
            val err = runCatching { manager.downloadAndVerify(found) { _, _ -> } }.exceptionOrNull()
            assertNotNull(err)
            assertTrue(err!!.message.orEmpty().contains("SHA-256"))
            assertNull(manager.existingVerifiedApk(found))
            manager.clearStaleApks()
        }
}
