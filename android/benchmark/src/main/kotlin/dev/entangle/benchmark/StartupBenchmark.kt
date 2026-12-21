package dev.entangle.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold-start and frame timing for the real app.
 *
 * Run with the emulator or a device attached:
 * `./gradlew :benchmark:connectedBenchmarkAndroidTest`
 *
 * Results are emitted to the benchmark module's test report and should be copied into
 * docs/build-results.md.
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @OptIn(ExperimentalMetricApi::class)
    @Test
    fun coldStartup() =
        benchmarkRule.measureRepeated(
            packageName = "dev.entangle.app",
            metrics =
                listOf(
                    StartupTimingMetric(),
                    FrameTimingMetric(),
                    MemoryUsageMetric(
                        MemoryUsageMetric.Mode.Max,
                        listOf(
                            MemoryUsageMetric.SubMetric.HeapSize,
                            MemoryUsageMetric.SubMetric.RssAnon,
                            MemoryUsageMetric.SubMetric.Gpu,
                        ),
                    ),
                ),
            compilationMode = CompilationMode.None(),
            iterations = 10,
            startupMode = StartupMode.COLD,
            setupBlock = { pressHome() },
        ) {
            startActivityAndWait()
        }
}
