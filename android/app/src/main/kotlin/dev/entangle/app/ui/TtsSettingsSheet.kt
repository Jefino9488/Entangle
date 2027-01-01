package dev.entangle.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.TtsState
import dev.entangle.app.domain.formatBinarySize
import dev.entangle.app.tts.KOKORO_VOICES
import dev.entangle.app.tts.NarrationProfile
import dev.entangle.app.tts.PHONON_VOICES
import dev.entangle.app.tts.SpeechEngineKind
import dev.entangle.app.tts.SpeechVoice
import dev.entangle.app.tts.TtsModelManagerState
import dev.entangle.app.tts.TtsModelVariant
import dev.entangle.app.tts.formatSpeedLabel

private val featuredKokoroVoiceOrder =
    KOKORO_VOICES.mapIndexed { idx, voice -> voice.id to idx }.toMap()

@Composable
internal fun EntangleTtsSettingsSheetHost(
    state: AppState,
    viewModel: EntangleViewModel,
    previewSamples: List<String> = emptyList(),
    onDismiss: () -> Unit,
) {
    TtsSettingsSheet(
        settings = state.readingSettings,
        modelState = state.ttsModels,
        ttsState = state.tts,
        previewSamples = previewSamples,
        onSelectEnginePreference = viewModel::setTtsEnginePreference,
        onSelectNarrationProfile = viewModel::setTtsNarrationProfile,
        onSelectVoice = viewModel::setTtsVoice,
        onChangeSpeed = viewModel::setTtsSpeed,
        onToggleAllowKokoroCpu = viewModel::setAllowKokoroCpuAdvanced,
        onDownloadVariant = viewModel::downloadTtsModel,
        onCancelDownload = viewModel::cancelTtsDownload,
        onVerifyVariant = viewModel::verifyTtsModel,
        onRemoveVariant = viewModel::removeTtsModel,
        onPreviewVoice = { viewModel.previewTtsVoice() },
        onPreviewSample = { sample -> viewModel.previewTtsVoice(sample) },
        onStopPreview = viewModel::stopTts,
        sleepTimerEndsAtMs = state.ttsSleepTimerEndsAtMs,
        sleepTimerMinutes = state.ttsSleepTimerMinutes,
        onSetSleepTimerMinutes = viewModel::setTtsSleepTimerMinutes,
        onDismiss = onDismiss,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TtsSettingsSheet(
    settings: ReadingSettings,
    modelState: TtsModelManagerState,
    ttsState: TtsState = TtsState(),
    previewSamples: List<String> = emptyList(),
    onSelectEnginePreference: (String) -> Unit,
    onSelectNarrationProfile: (NarrationProfile) -> Unit,
    onSelectVoice: (SpeechEngineKind, String) -> Unit,
    onChangeSpeed: (Float) -> Unit,
    onToggleAllowKokoroCpu: (Boolean) -> Unit,
    onDownloadVariant: (TtsModelVariant) -> Unit,
    onCancelDownload: () -> Unit,
    onVerifyVariant: (TtsModelVariant) -> Unit,
    onRemoveVariant: (TtsModelVariant) -> Unit,
    onPreviewVoice: () -> Unit,
    onPreviewSample: ((String) -> Unit)? = null,
    onStopPreview: () -> Unit = {},
    sleepTimerEndsAtMs: Long? = null,
    sleepTimerMinutes: Int = 0,
    onSetSleepTimerMinutes: ((Int) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val activeProfile = NarrationProfile.fromId(settings.ttsNarrationProfile)
    val phononInstalled = modelState.installedModels[TtsModelVariant.PHONON_31M_CPU]
    val kokoroGpuInstalled = modelState.installedModels[TtsModelVariant.KOKORO_82M_GPU]
    val kokoroCpuInstalled = modelState.installedModels[TtsModelVariant.KOKORO_82M_CPU]
    val activeKokoroInstalled =
        kokoroGpuInstalled ?: kokoroCpuInstalled?.takeIf { settings.ttsAllowKokoroCpuAdvanced }
    val validSamples = previewSamples.filter { it.isNotBlank() }
    var sampleIdx by remember(validSamples) {
        mutableIntStateOf(if (validSamples.size > 1) validSamples.indices.random() else 0)
    }
    var previewOnVoiceTap by remember(validSamples) { mutableStateOf(validSamples.isNotEmpty()) }
    val activeSample = validSamples.getOrNull(sampleIdx % validSamples.size.coerceAtLeast(1))
    val canPreviewVoiceSwitch = !ttsState.active || ttsState.passageId == "voice-preview"
    val initialTab =
        when {
            modelState.activeDownload?.variant == TtsModelVariant.KOKORO_82M_GPU ||
                modelState.activeDownload?.variant == TtsModelVariant.KOKORO_82M_CPU ||
                settings.ttsEnginePreference == SpeechEngineKind.KOKORO_82M.id ||
                (settings.ttsAllowKokoroCpuAdvanced && phononInstalled == null && activeKokoroInstalled == null) ->
                SpeechEngineKind.KOKORO_82M
            settings.ttsEnginePreference == SpeechEngineKind.SYSTEM.id -> SpeechEngineKind.SYSTEM
            settings.ttsEnginePreference == SpeechEngineKind.PHONON_31M.id -> SpeechEngineKind.PHONON_31M
            activeKokoroInstalled != null -> SpeechEngineKind.KOKORO_82M
            else -> SpeechEngineKind.PHONON_31M
        }
    var activeTab by remember(initialTab) { mutableStateOf(initialTab) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag("ttsSettingsSheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.tts_settings_title), style = MaterialTheme.typography.titleLarge)
            Text(
                "Choose a voice pack, reading style, and pace.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(stringResource(R.string.tts_reading_style), style = MaterialTheme.typography.titleSmall)
            EntangleConnectedToggleGroup(
                items = listOf(NarrationProfile.NATURAL_READING, NarrationProfile.AUDIOBOOK_READING),
                selected = { it == activeProfile },
                label = { it.label },
                itemTag = { "ttsProfile-${it.id}" },
                onSelect = onSelectNarrationProfile,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                if (activeProfile == NarrationProfile.NATURAL_READING) {
                    "Balanced, steady pacing suited for everyday reading."
                } else {
                    "Deliberate pacing with fuller pauses between sentences."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                stringResource(R.string.tts_speaking_speed, formatSpeedLabel(settings.ttsSpeed)),
                style = MaterialTheme.typography.titleSmall,
            )
            Slider(
                value = settings.ttsSpeed.coerceIn(ReadingSettings.TTS_SPEED_RANGE),
                onValueChange = onChangeSpeed,
                valueRange = ReadingSettings.TTS_SPEED_RANGE,
                steps = 4,
            )

            if (onSetSleepTimerMinutes != null) {
                val remainingMinutes =
                    sleepTimerEndsAtMs?.let { ends ->
                        val remainingMs = ends - System.currentTimeMillis()
                        if (remainingMs > 0L) ((remainingMs + 59_999L) / 60_000L).toInt() else null
                    }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.tts_sleep_timer),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (remainingMinutes != null) {
                        Text(
                            stringResource(R.string.tts_sleep_remaining, remainingMinutes),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val sleepOptions =
                        listOf(0, 15, 30, 45, 60).map { minutes ->
                            minutes to
                                if (minutes == 0) {
                                    stringResource(R.string.tts_sleep_off)
                                } else {
                                    stringResource(R.string.tts_sleep_minutes, minutes)
                                }
                        }
                    sleepOptions.forEach { (mins, label) ->
                        val selected = sleepTimerMinutes == mins
                        EntangleExpressiveFilterPill(
                            selected = selected,
                            label = label,
                            onClick = { onSetSleepTimerMinutes(mins) },
                            modifier = Modifier.testTag("sleepTimer-$mins"),
                        )
                    }
                }
            }

            HorizontalDivider()

            Text(stringResource(R.string.tts_voice_pack), style = MaterialTheme.typography.titleSmall)
            EntangleConnectedToggleGroup(
                items =
                    listOf(
                        SpeechEngineKind.PHONON_31M,
                        SpeechEngineKind.KOKORO_82M,
                        SpeechEngineKind.SYSTEM,
                    ),
                selected = { it == activeTab },
                label = { kind ->
                    when (kind) {
                        SpeechEngineKind.PHONON_31M -> if (phononInstalled != null) "Everyday" else "Everyday*"
                        SpeechEngineKind.KOKORO_82M -> if (activeKokoroInstalled != null) "Studio" else "Studio*"
                        SpeechEngineKind.SYSTEM -> "Device"
                    }
                },
                itemTag = { "ttsTab-${it.id}" },
                onSelect = { chosen ->
                    activeTab = chosen
                    val canActivate =
                        when (chosen) {
                            SpeechEngineKind.SYSTEM -> true
                            SpeechEngineKind.PHONON_31M -> phononInstalled != null
                            SpeechEngineKind.KOKORO_82M -> activeKokoroInstalled != null
                        }
                    if (canActivate) {
                        onSelectEnginePreference(chosen.id)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            modelState.lastError?.let { err ->
                Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            modelState.statusNotice?.let { notice ->
                Text(notice.resolve(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }

            when (activeTab) {
                SpeechEngineKind.PHONON_31M -> {
                    TtsPackCard(
                        title = stringResource(R.string.tts_phonon_pack_title),
                        subtitle =
                            "~${formatBinarySize(
                                TtsModelVariant.PHONON_31M_CPU.sizeBytes,
                            )} download · English (Freya, Claire, Lukas, Sofia, Lucas)",
                        installed = phononInstalled != null,
                        downloadProgress = modelState.activeDownload?.takeIf { it.variant == TtsModelVariant.PHONON_31M_CPU },
                        busy = modelState.busyVariant != null,
                        tagPrefix = "phonon",
                        onDownload = { onDownloadVariant(TtsModelVariant.PHONON_31M_CPU) },
                        onCancel = onCancelDownload,
                        onVerify = { onVerifyVariant(TtsModelVariant.PHONON_31M_CPU) },
                        onRemove = { onRemoveVariant(TtsModelVariant.PHONON_31M_CPU) },
                    )
                    val phononVoices =
                        phononInstalled?.availableVoices?.takeIf { it.isNotEmpty() } ?: PHONON_VOICES
                    Text(stringResource(R.string.tts_voices), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        phononVoices.forEach { voice ->
                            EntangleExpressiveFilterPill(
                                selected = settings.ttsPhononVoiceId == voice.id,
                                label = voice.displayName,
                                onClick = {
                                    onSelectVoice(SpeechEngineKind.PHONON_31M, voice.id)
                                    if (phononInstalled != null && previewOnVoiceTap && canPreviewVoiceSwitch) {
                                        if (activeSample != null && onPreviewSample != null) {
                                            onPreviewSample(activeSample)
                                        } else {
                                            onPreviewVoice()
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("ttsVoice-${voice.id}"),
                            )
                        }
                    }
                }

                SpeechEngineKind.KOKORO_82M -> {
                    val gpuProbeNote =
                        modelState.gpuProbe?.let { probe ->
                            if (probe.supported) {
                                "Enhanced voice playback ready."
                            } else {
                                "Your device works best with Everyday voices, or try Compatibility mode below."
                            }
                        }
                    TtsPackCard(
                        title = stringResource(R.string.tts_kokoro_pack_title),
                        subtitle =
                            listOfNotNull(
                                "~${formatBinarySize(TtsModelVariant.KOKORO_82M_GPU.sizeBytes)} download · US & UK English voices",
                                gpuProbeNote,
                            ).joinToString("\n"),
                        installed = kokoroGpuInstalled != null,
                        downloadProgress = modelState.activeDownload?.takeIf { it.variant == TtsModelVariant.KOKORO_82M_GPU },
                        busy = modelState.busyVariant != null,
                        tagPrefix = "kokoroGpu",
                        onDownload = { onDownloadVariant(TtsModelVariant.KOKORO_82M_GPU) },
                        onCancel = onCancelDownload,
                        onVerify = { onVerifyVariant(TtsModelVariant.KOKORO_82M_GPU) },
                        onRemove = { onRemoveVariant(TtsModelVariant.KOKORO_82M_GPU) },
                    )
                    if (activeKokoroInstalled != null) {
                        val kokoroVoices =
                            (
                                activeKokoroInstalled
                                    .availableVoices
                                    .filter { it.locale.startsWith("en", ignoreCase = true) }
                                    .takeIf { it.isNotEmpty() }
                                    ?: KOKORO_VOICES
                            ).sortedWith(
                                compareBy<SpeechVoice> { featuredKokoroVoiceOrder[it.id] ?: Int.MAX_VALUE }
                                    .thenBy { it.displayName },
                            )
                        Text(stringResource(R.string.tts_voices_count, kokoroVoices.size), style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            kokoroVoices.take(16).forEach { voice ->
                                EntangleExpressiveFilterPill(
                                    selected = settings.ttsKokoroVoiceId == voice.id,
                                    label = voice.displayName,
                                    onClick = {
                                        onSelectVoice(SpeechEngineKind.KOKORO_82M, voice.id)
                                        if (previewOnVoiceTap && canPreviewVoiceSwitch) {
                                            if (activeSample != null && onPreviewSample != null) {
                                                onPreviewSample(activeSample)
                                            } else {
                                                onPreviewVoice()
                                            }
                                        }
                                    },
                                    modifier = Modifier.testTag("ttsVoice-${voice.id}"),
                                )
                            }
                        }
                    } else {
                        Text(
                            "Download Studio voices above to browse and preview US and UK voices.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.tts_cpu_compat), style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Uses more memory and may respond slower on some phones.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.ttsAllowKokoroCpuAdvanced,
                            onCheckedChange = onToggleAllowKokoroCpu,
                            modifier = Modifier.testTag("allowKokoroCpuSwitch"),
                        )
                    }
                    if (settings.ttsAllowKokoroCpuAdvanced || kokoroCpuInstalled != null) {
                        TtsPackCard(
                            title = stringResource(R.string.tts_kokoro_cpu_pack_title),
                            subtitle =
                                stringResource(
                                    R.string.tts_kokoro_cpu_pack_subtitle,
                                    formatBinarySize(TtsModelVariant.KOKORO_82M_CPU.sizeBytes),
                                ),
                            installed = kokoroCpuInstalled != null,
                            downloadProgress = modelState.activeDownload?.takeIf { it.variant == TtsModelVariant.KOKORO_82M_CPU },
                            busy = modelState.busyVariant != null,
                            tagPrefix = "kokoroCpu",
                            onDownload = { onDownloadVariant(TtsModelVariant.KOKORO_82M_CPU) },
                            onCancel = onCancelDownload,
                            onVerify = { onVerifyVariant(TtsModelVariant.KOKORO_82M_CPU) },
                            onRemove = { onRemoveVariant(TtsModelVariant.KOKORO_82M_CPU) },
                        )
                    }
                }

                SpeechEngineKind.SYSTEM -> {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.tts_device_voice), style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Uses your phone's built-in text-to-speech voice with no extra download.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            HorizontalDivider()

            if (activeSample != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Sample from current page",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            if (validSamples.size > 1) {
                                TextButton(
                                    onClick = {
                                        sampleIdx =
                                            (sampleIdx + 1 + (0 until validSamples.size - 1).random()) % validSamples.size
                                    },
                                ) {
                                    Text(stringResource(R.string.tts_another_sample))
                                }
                            }
                        }
                        Text(
                            "\"$activeSample\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                "Auto-preview when switching voice",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = previewOnVoiceTap,
                                onCheckedChange = { previewOnVoiceTap = it },
                            )
                        }
                    }
                }
            }

            if (ttsState.active || ttsState.fallbackNotice != null || ttsState.error != null) {
                val liveSummary =
                    ttsState.error
                        ?: ttsState.fallbackNotice
                        ?: if (ttsState.preparing) {
                            "Loading ${ttsState.activeEngineLabel}…"
                        } else {
                            "Speaking with ${ttsState.activeEngineLabel}" +
                                (
                                    ttsState.activeVoiceLabel
                                        .takeIf { it.isNotBlank() }
                                        ?.let { " · $it" }
                                        .orEmpty()
                                )
                        }
                Text(
                    liveSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ttsState.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        if (ttsState.active && ttsState.playing) {
                            onStopPreview()
                        } else if (activeSample != null && onPreviewSample != null) {
                            onPreviewSample(activeSample)
                        } else {
                            onPreviewVoice()
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (ttsState.active && ttsState.playing) "Stop preview" else "Preview voice")
                }
                Button(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.action_done))
                }
            }
        }
    }
}

@Composable
private fun TtsPackCard(
    title: String,
    subtitle: String,
    installed: Boolean,
    downloadProgress: dev.entangle.app.tts.TtsDownloadProgress?,
    busy: Boolean,
    tagPrefix: String,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onVerify: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (downloadProgress != null) {
                Text(
                    "${downloadProgress.phase} · ${formatBinarySize(
                        downloadProgress.downloadedBytes,
                    )} / ${formatBinarySize(downloadProgress.totalBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                LinearProgressIndicator(progress = { downloadProgress.fraction }, modifier = Modifier.fillMaxWidth())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (downloadProgress != null) {
                    OutlinedButton(onClick = onCancel, modifier = Modifier.testTag("${tagPrefix}CancelButton")) {
                        Text(stringResource(R.string.tts_pause))
                    }
                } else if (!installed) {
                    Button(
                        onClick = onDownload,
                        enabled = !busy,
                        modifier = Modifier.testTag("${tagPrefix}DownloadButton"),
                    ) {
                        Text(stringResource(R.string.tts_download))
                    }
                } else {
                    OutlinedButton(
                        onClick = onVerify,
                        enabled = !busy,
                        modifier = Modifier.testTag("${tagPrefix}VerifyButton"),
                    ) {
                        Text(stringResource(R.string.tts_verify))
                    }
                    TextButton(
                        onClick = onRemove,
                        enabled = !busy,
                        modifier = Modifier.testTag("${tagPrefix}RemoveButton"),
                    ) {
                        Text(stringResource(R.string.action_remove))
                    }
                }
            }
        }
    }
}
