package dev.entangle.app

import android.content.ComponentCallbacks2
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.diagnostics.AppDiagnostics
import dev.entangle.app.ui.EntangleApp

class MainActivity : ComponentActivity() {
    private val viewModel: EntangleViewModel by viewModels()

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppDiagnostics.init(applicationContext)
        enableEdgeToEdge()
        setContent { EntangleApp(viewModel, calculateWindowSizeClass(this).widthSizeClass) }
    }

    override fun onResume() {
        super.onResume()
        AppDiagnostics.onAppResume(applicationContext)
        viewModel.setAppForeground(true)
        viewModel.resumePreview()
    }

    override fun onPause() {
        viewModel.setAppForeground(false)
        AppDiagnostics.onAppPause(applicationContext)
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            viewModel.releasePreview()
            viewModel.releaseIdleGpuTts()
        }
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            viewModel.handleMemoryPressure()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        viewModel.handleMemoryPressure()
    }
}
