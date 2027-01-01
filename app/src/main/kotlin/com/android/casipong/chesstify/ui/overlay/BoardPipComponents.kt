package com.android.casipong.chesstify.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private const val INITIAL_HOLD_MS = 0L
private const val SWITCH_HOLD_MS = 120L

@Composable
internal fun PipIconButton(
    icon: ImageVector,
    description: String,
    small: Boolean,
    onClick: () -> Unit
) {
    Icon(
        imageVector = icon,
        contentDescription = description,
        tint = Color(0xCCE2E8F0),
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(Color(0x331E293B))
            .clickable(onClick = onClick)
            .padding(if (small) 1.dp else 3.dp)
            .size(if (small) 9.dp else 13.dp)
    )
}

/**
 * Shows the first candidate quickly, but only replaces an already displayed value once a new
 * candidate has stayed stable long enough. Stockfish streams shallow-depth updates every few
 * milliseconds during iterative deepening; hysteresis prevents arrow/badge flicker without
 * leaving the PiP empty while a search is running.
 */
@Composable
internal fun <T> rememberStablePipValue(
    candidate: T?,
    positionKey: String,
    immediate: Boolean
): T? {
    var stable by remember { mutableStateOf<T?>(null) }
    LaunchedEffect(positionKey) {
        stable = null
    }
    LaunchedEffect(candidate, positionKey, immediate) {
        if (candidate == null) {
            stable = null
            return@LaunchedEffect
        }
        if (candidate == stable) return@LaunchedEffect
        if (immediate) {
            stable = candidate
            return@LaunchedEffect
        }
        delay(if (stable == null) INITIAL_HOLD_MS else SWITCH_HOLD_MS)
        stable = candidate
    }
    return stable
}
