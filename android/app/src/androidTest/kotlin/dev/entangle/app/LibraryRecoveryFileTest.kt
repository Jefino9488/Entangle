package dev.entangle.app

import android.app.usage.StorageStatsManager
import android.os.Process
import android.os.storage.StorageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.data.LibraryRecoveryFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.entangle_android.Engine
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class LibraryRecoveryFileTest {
    @Test
    fun encryptedLocalCopyRestoresSearchAndReadingPositionOnlyWithTheRecoveryCode() =
        runBlocking {
            val target = InstrumentationRegistry.getInstrumentation().targetContext
            val folder = Files.createTempDirectory(target.cacheDir.toPath(), "recovery-test").toFile()
            try {
                val original = File(folder, "book.txt")
                original.writeText("The spiral groove carries the radial nerve behind the humerus.")
                val code = LibraryRecoveryFile.recoveryCode()
                val export = File(folder, "export.etg2")
                Engine.open(File(folder, "source.sqlite").absolutePath).use { source ->
                    source.registerDocument("book", "Anatomy", original.absolutePath, "text/plain")
                    assertEquals("ready", source.processDocument("book", 32u).state)
                    source.savePosition("book", 4u, 23u)
                    export.outputStream().use { LibraryRecoveryFile(source, folder).export(it, code) }
                }
                original.delete()

                Engine.open(File(folder, "target.sqlite").absolutePath).use { restored ->
                    val backup = LibraryRecoveryFile(restored, folder)
                    val locked = runCatching { export.inputStream().use { backup.import(it, LibraryRecoveryFile.recoveryCode()) } }
                    assertTrue(locked.isFailure)
                    assertEquals(0u, restored.status().documentCount)
                    val report = export.inputStream().use { backup.import(it, code) }
                    assertEquals(1u, report.documentsRestored)
                    assertFalse(restored.documents().single().cachedLocally)
                    assertEquals(4u, restored.documents().single().pageIndex)
                    assertEquals(23u, restored.documents().single().scrollOffset)
                    assertEquals(
                        "The spiral groove carries the radial nerve behind the humerus.",
                        restored.passages("book", null).single().text,
                    )
                    assertEquals(1, restored.search("humerus", null, 5u).size)
                    val rejected = runCatching { export.inputStream().use { backup.import(it, code) } }
                    assertTrue(rejected.isFailure)
                    assertEquals(1u, restored.status().documentCount)
                    assertEquals(23u, restored.documents().single().scrollOffset)
                }
            } finally {
                folder.deleteRecursively()
            }
        }

    @Test
    fun installedReleaseFitsIn100Mb() =
        runBlocking {
            val target = InstrumentationRegistry.getInstrumentation().targetContext
            assumeTrue(
                "Run with the size check on a clean release install",
                InstrumentationRegistry.getArguments().getString("checkReleaseSize") == "true",
            )
            val stats =
                target
                    .getSystemService(StorageStatsManager::class.java)
                    .queryStatsForPackage(StorageManager.UUID_DEFAULT, target.packageName, Process.myUserHandle())
            val appBytes = stats.appBytes
            android.util.Log.i("EntangleSize", "Installed core app: $appBytes bytes")
            assertTrue("$appBytes bytes", appBytes < 100_000_000L)
        }
}
