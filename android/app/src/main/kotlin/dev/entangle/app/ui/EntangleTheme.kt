package dev.entangle.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TonalToggleButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val LocalEntangleBottomBarPadding = compositionLocalOf { 0.dp }

internal fun entangleLightColorScheme(
    crispWhitePaper: Boolean = false,
    sepia: Boolean = false,
): ColorScheme {
    val paper =
        when {
            sepia -> Color(0xFFEDD8BA)
            crispWhitePaper -> Color(0xFFFAFAF8)
            else -> Color(0xFFFBF9F6)
        }
    val low =
        when {
            sepia -> Color(0xFFE5CEAE)
            else -> Color(0xFFF5F3F0)
        }
    val surface =
        when {
            sepia -> Color(0xFFDEC5A2)
            else -> Color(0xFFEFEEEA)
        }
    val ink = if (sepia) Color(0xFF2B2015) else Color(0xFF1B1C1A)
    return lightColorScheme(
        primary = if (sepia) Color(0xFF4B3522) else Color(0xFF203222),
        onPrimary = Color.White,
        primaryContainer = if (sepia) Color(0xFF664930) else Color(0xFF364937),
        onPrimaryContainer = if (sepia) Color(0xFFFFEFE0) else Color(0xFFE0F7DE),
        secondary = Color(0xFF586157),
        onSecondary = Color.White,
        secondaryContainer = if (sepia) Color(0xFFE0C8A7) else Color(0xFFDAE2D6),
        onSecondaryContainer = if (sepia) Color(0xFF332416) else Color(0xFF223524),
        tertiary = Color(0xFF41262E),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFF5A3C44),
        onTertiaryContainer = Color(0xFFFFECEF),
        error = Color(0xFFBA1A1A),
        onError = Color.White,
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF93000A),
        background = paper,
        onBackground = ink,
        surface = paper,
        surfaceDim = Color(0xFFDBDAD7),
        surfaceBright = paper,
        surfaceContainerLowest = if (sepia) Color(0xFFF3E4CE) else Color.White,
        surfaceContainerLow = low,
        surfaceContainer = surface,
        surfaceContainerHigh = if (sepia) Color(0xFFD7BC98) else Color(0xFFE9E8E5),
        surfaceContainerHighest = if (sepia) Color(0xFFCDB08A) else Color(0xFFE4E2DF),
        onSurface = ink,
        surfaceVariant = if (sepia) Color(0xFFE2CCA9) else Color(0xFFDFE4DB),
        onSurfaceVariant = if (sepia) Color(0xFF574432) else Color(0xFF434842),
        outline = Color(0xFF747871),
        outlineVariant = if (sepia) Color(0xFFBA9E7B) else Color(0xFFC3C8C0),
        inverseSurface = Color(0xFF30312F),
        inverseOnSurface = Color(0xFFF2F0ED),
        inversePrimary = Color(0xFFB6CCB5),
    )
}

internal fun entangleDarkColorScheme(amoled: Boolean = false): ColorScheme =
    darkColorScheme(
        primary = Color(0xFFB6CCB5),
        onPrimary = Color(0xFF223524),
        primaryContainer = Color(0xFF364937),
        onPrimaryContainer = Color(0xFFE0F7DE),
        secondary = Color(0xFFC1C9BD),
        onSecondary = Color(0xFF2B322A),
        secondaryContainer = Color(0xFF414940),
        onSecondaryContainer = Color(0xFFDDE5D9),
        tertiary = Color(0xFFE6BCC5),
        onTertiary = Color(0xFF442830),
        tertiaryContainer = Color(0xFF5A3C44),
        onTertiaryContainer = Color(0xFFFFD9E1),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        background = if (amoled) Color.Black else Color(0xFF131412),
        onBackground = Color(0xFFE4E2DF),
        surface = if (amoled) Color.Black else Color(0xFF131412),
        surfaceDim = if (amoled) Color.Black else Color(0xFF131412),
        surfaceBright = Color(0xFF393937),
        surfaceContainerLowest = if (amoled) Color.Black else Color(0xFF0D0E0D),
        surfaceContainerLow = if (amoled) Color(0xFF0B0B0B) else Color(0xFF1B1C1A),
        surfaceContainer = if (amoled) Color(0xFF121212) else Color(0xFF1F201E),
        surfaceContainerHigh = if (amoled) Color(0xFF1B1B1B) else Color(0xFF292A28),
        surfaceContainerHighest = if (amoled) Color(0xFF252525) else Color(0xFF343533),
        onSurface = Color(0xFFE4E2DF),
        surfaceVariant = Color(0xFF434842),
        onSurfaceVariant = Color(0xFFC3C8C0),
        outline = Color(0xFF8D928B),
        outlineVariant = Color(0xFF434842),
        inverseSurface = Color(0xFFE4E2DF),
        inverseOnSurface = Color(0xFF30312F),
        inversePrimary = Color(0xFF506350),
    )

internal val EntangleTypography =
    Typography(
        displayLarge =
            TextStyle(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 30.sp,
                lineHeight = 36.sp,
                letterSpacing = (-0.25).sp,
            ),
        headlineLarge =
            TextStyle(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                letterSpacing = (-0.15).sp,
            ),
        headlineMedium =
            TextStyle(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 22.sp,
                lineHeight = 28.sp,
            ),
        headlineSmall =
            TextStyle(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 20.sp,
                lineHeight = 26.sp,
            ),
        titleLarge =
            TextStyle(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 20.sp,
                lineHeight = 26.sp,
            ),
        titleMedium =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                lineHeight = 22.sp,
            ),
        titleSmall =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
        bodyLarge =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 15.sp,
                lineHeight = 22.sp,
            ),
        bodyMedium =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
        bodySmall =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                letterSpacing = 0.1.sp,
            ),
        labelLarge =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                letterSpacing = 0.1.sp,
            ),
        labelMedium =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                letterSpacing = 0.2.sp,
            ),
        labelSmall =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                letterSpacing = 0.2.sp,
            ),
    )

internal val EntangleMonoTextStyle =
    TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontFeatureSettings = "tnum",
    )

internal val EntangleShapes =
    Shapes(
        extraSmall = RoundedCornerShape(6.dp),
        small = RoundedCornerShape(10.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
        extraLarge = RoundedCornerShape(24.dp),
    )

@Composable
internal fun EntangleTheme(
    dark: Boolean,
    crispWhitePaper: Boolean = false,
    sepia: Boolean = false,
    amoled: Boolean = false,
    content: @Composable () -> Unit,
) {
    val scheme = if (dark) entangleDarkColorScheme(amoled) else entangleLightColorScheme(crispWhitePaper, sepia)
    MaterialTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = EntangleTypography,
        shapes = EntangleShapes,
        content = content,
    )
}

@Composable
internal fun rememberExpressivePressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.96f,
): Float {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "expressivePressScale",
    )
    return scale
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EntangleExpressiveFilterPill(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    TonalToggleButton(
        checked = selected,
        onCheckedChange = { onClick() },
        shapes = ToggleButtonDefaults.shapes(),
        colors =
            ToggleButtonDefaults.tonalToggleButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = MaterialTheme.colorScheme.onSurface,
                checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
        border = if (!selected) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        modifier = modifier.heightIn(min = 34.dp),
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(Modifier.width(6.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun <T> EntangleConnectedToggleGroup(
    items: List<T>,
    selected: (T) -> Boolean,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    itemTag: ((T) -> String)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    checkedContainerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    checkedContentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    expandedRatio: Float = 0.08f,
    textStyle: TextStyle = MaterialTheme.typography.labelLarge,
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
) {
    val interactionSources = items.indices.map { idx -> remember(items.size, idx) { MutableInteractionSource() } }
    ButtonGroup(
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        expandedRatio = expandedRatio,
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        modifier = modifier,
    ) {
        items.forEachIndexed { index, item ->
            val interactionSource = interactionSources[index]
            val checked = selected(item)
            val text = label(item)
            val tagModifier = itemTag?.let { Modifier.testTag(it(item)) } ?: Modifier
            customItem(
                buttonGroupContent = {
                    val shapes =
                        when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            items.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        }
                    ToggleButton(
                        checked = checked,
                        onCheckedChange = { onSelect(item) },
                        shapes = shapes,
                        colors =
                            ToggleButtonDefaults.toggleButtonColors(
                                containerColor = containerColor,
                                contentColor = contentColor,
                                checkedContainerColor = checkedContainerColor,
                                checkedContentColor = checkedContentColor,
                            ),
                        contentPadding = contentPadding,
                        interactionSource = interactionSource,
                        modifier =
                            Modifier
                                .weight(1f)
                                .animateWidth(interactionSource)
                                .then(tagModifier),
                    ) {
                        Text(text, style = textStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                menuContent = { menuState ->
                    DropdownMenuItem(
                        text = { Text(text) },
                        onClick = {
                            onSelect(item)
                            menuState.dismiss()
                        },
                    )
                },
            )
        }
    }
}

internal object EntangleFormatting {
    private val noisePrefixRegex =
        Regex("^(?:dokumen\\.pub|pdfcoffee\\.com|libgen\\.[a-z]+|z-lib\\.org|oceanofpdf\\.com)[_-]+", RegexOption.IGNORE_CASE)
    private val extensionRegex = Regex("\\.(?:pdf|epub|txt|md|fb2|cbz|zip)$", RegexOption.IGNORE_CASE)
    private val minorWords = setOf("of", "and", "in", "for", "the", "to", "on", "by", "with", "at", "from", "a", "an")
    private val preserveAcronyms = setOf("bd", "dm", "ent", "ecg", "eeg", "mri", "ct", "dna", "rna", "cns", "icu", "who")

    /**
     * Converts filename-derived document titles (e.g. `dokumen.pub_essentials-of-medical-pharmacology.pdf`)
     * into readable editorial titles for UI display without modifying underlying library records.
     */
    fun readableBookTitle(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "Untitled book"
        val withoutExt = extensionRegex.replace(trimmed, "")
        val withoutNoise = noisePrefixRegex.replace(withoutExt, "")
        val spaced =
            withoutNoise
                .replace('_', ' ')
                .replace('-', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
        if (spaced.isEmpty()) return trimmed

        // Already mixed-case prose with spaces -> normalize multiple spaces cleanly
        val hasMixedCaseSpaces = withoutNoise.contains(' ') && spaced.any { it.isUpperCase() } && spaced.any { it.isLowerCase() }
        if (hasMixedCaseSpaces) return spaced

        val tokens = spaced.split(' ')
        return tokens
            .mapIndexed { index, token ->
                val lower = token.lowercase()
                when {
                    lower in preserveAcronyms -> lower.uppercase()
                    index > 0 && lower in minorWords -> lower
                    token.length in 2..4 && token.all { it.isUpperCase() } -> token
                    else -> lower.replaceFirstChar { ch -> ch.titlecase() }
                }
            }.joinToString(" ")
    }
}
