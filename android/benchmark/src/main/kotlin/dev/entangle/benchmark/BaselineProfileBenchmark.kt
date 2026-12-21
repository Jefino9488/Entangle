package dev.entangle.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates a baseline profile for the app.
 *
 * Run with:
 * `ANDROID_SERIAL=emulator-5554 ./gradlew :benchmark:connectedBenchmarkAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.entangle.benchmark.BaselineProfileBenchmark`
 *
 * The generated `baseline-prof.txt` is written to the connected-test additional output and must
 * be committed under `android/app/src/main/baselineProfiles/`.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileBenchmark {
    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun generate() =
        baselineProfileRule.collect(
            packageName = "dev.entangle.app",
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()
            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            listOf("Discover", "History", "Settings", "Home").forEach { label ->
                device.findObject(By.text(label))?.click()
                device.waitForIdle()
            }
        }
}
