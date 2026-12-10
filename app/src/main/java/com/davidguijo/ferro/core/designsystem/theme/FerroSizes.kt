package com.davidguijo.ferro.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Tamaños mínimos e iconos de Ferro (tokens size.* de tokens.json). */
@Immutable
data class FerroSizes(
    val touchMin: Dp = 48.dp,
    val rowHeight: Dp = 52.dp,
    val buttonHeight: Dp = 48.dp,
    val iconSm: Dp = 16.dp,
    val iconMd: Dp = 20.dp,
    val iconLg: Dp = 24.dp,
    val borderThin: Dp = 1.dp,
    val progressBarHeight: Dp = 3.dp,
    val indicatorDot: Dp = 4.dp,
    val setColWidth: Dp = 40.dp,
    val setWeightColWidth: Dp = 72.dp,
    val setRepsColWidth: Dp = 56.dp,
    val setSingleFieldColWidth: Dp = 104.dp,
    val setRpeColWidth: Dp = 44.dp,
    val checkboxVisualSize: Dp = 28.dp,
    val inputFieldWidth: Dp = 104.dp,
    val unitLabelWidth: Dp = 28.dp,
    val chartHeight: Dp = 220.dp,
    val chartColumnWidth: Dp = 14.dp,
    val chartPointSize: Dp = 8.dp,
    val chartPointSpacing: Dp = 32.dp,
    val chartStrokeWidth: Dp = 2.dp,
    val recoveryIndicator: Dp = 10.dp
)

internal val LocalFerroSizes = staticCompositionLocalOf { FerroSizes() }
