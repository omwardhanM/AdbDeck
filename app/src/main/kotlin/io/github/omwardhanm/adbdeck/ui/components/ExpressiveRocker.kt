package io.github.omwardhanm.adbdeck.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.omwardhanm.adbdeck.ui.theme.LocalHapticsEnabled
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.RemoteKey
import com.adbdeck.core.model.VolumeState

/**
 * Material 3 Expressive vertical pill rocker (`VOL` / `CH`) with spring-press
 * highlight halves, hold-to-repeat support, and optional live rounded volume meter.
 */
@Composable
fun ExpressiveRocker(
    label: String,
    upKey: RemoteKey,
    downKey: RemoteKey,
    onKeyDown: (RemoteKey) -> Unit,
    onKeyUp: (RemoteKey) -> Unit,
    onKeyTap: (RemoteKey, PressMode) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 80.dp,
    height: Dp = 156.dp,
    volumeState: VolumeState? = null,
    enabled: Boolean = true
) {
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val haptics = LocalHapticsEnabled.current
    val view = LocalView.current

    val curDown by rememberUpdatedState(onKeyDown)
    val curUp by rememberUpdatedState(onKeyUp)
    val curTap by rememberUpdatedState(onKeyTap)
    val curHaptics by rememberUpdatedState(haptics)

    var activeHalf by remember { mutableIntStateOf(0) } // 1 = top, -1 = bottom
    val tiltY by animateFloatAsState(
        targetValue = when (activeHalf) {
            1 -> -2.5f
            -1 -> 2.5f
            else -> 0f
        },
        animationSpec = motion.fastSpatialSpec(),
        label = "rockerTilt"
    )
    val topBg by animateColorAsState(
        targetValue = if (activeHalf == 1) cs.primaryContainer else cs.surfaceContainerHigh,
        animationSpec = motion.fastEffectsSpec(),
        label = "rockerTopBg"
    )
    val bottomBg by animateColorAsState(
        targetValue = if (activeHalf == -1) cs.primaryContainer else cs.surfaceContainerHigh,
        animationSpec = motion.fastEffectsSpec(),
        label = "rockerBotBg"
    )

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (volumeState != null) {
            ExpressiveVolumeMeter(volumeState = volumeState, height = height - 20.dp)
        }

        Surface(
            shape = CircleShape,
            color = cs.surfaceContainerHigh,
            modifier = Modifier
                .width(width)
                .height(height)
                .alpha(if (enabled) 1f else 0.45f)
                .graphicsLayer {
                    translationY = tiltY * density
                }
                .clearAndSetSemantics {
                    contentDescription = "$label rocker"
                    if (enabled) {
                        customActions = listOf(
                            CustomAccessibilityAction("$label up") { curTap(upKey, PressMode.TAP); true },
                            CustomAccessibilityAction("$label down") { curTap(downKey, PressMode.TAP); true }
                        )
                    } else {
                        disabled()
                    }
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val isTop = down.position.y < this.size.height / 2f
                        val key = if (isTop) upKey else downKey
                        activeHalf = if (isTop) 1 else -1
                        if (curHaptics) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        curDown(key)
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            curUp(key)
                            activeHalf = 0
                        }
                    }
                }
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .background(topBg),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        RemoteIcon(
                            glyph = RemoteGlyph.PLUS,
                            tint = if (activeHalf == 1) cs.onPrimaryContainer else cs.onSurface,
                            size = 20.dp,
                            strokeWidth = 2.4.dp,
                            modifier = Modifier.padding(top = 24.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .background(bottomBg),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        RemoteIcon(
                            glyph = RemoteGlyph.MINUS,
                            tint = if (activeHalf == -1) cs.onPrimaryContainer else cs.onSurface,
                            size = 20.dp,
                            strokeWidth = 2.4.dp,
                            modifier = Modifier.padding(bottom = 24.dp)
                        )
                    }
                }
                Text(
                    text = label.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
        }
    }
}

@Composable
private fun ExpressiveVolumeMeter(
    volumeState: VolumeState,
    height: Dp
) {
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val ratio = if (volumeState.maxLevel > 0) {
        (volumeState.level.toFloat() / volumeState.maxLevel.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val animRatio by animateFloatAsState(
        targetValue = ratio,
        animationSpec = motion.defaultSpatialSpec(),
        label = "volumeRatio"
    )
    val fillColor = if (volumeState.muted) cs.error else cs.primary

    val desc = if (volumeState.muted) {
        "Muted"
    } else if (volumeState.maxLevel > 0) {
        "${volumeState.level} of ${volumeState.maxLevel}"
    } else {
        "${volumeState.level}"
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .height(height)
            .clearAndSetSemantics {
                contentDescription = "Volume level"
                stateDescription = desc
            }
    ) {
        Box(
            modifier = Modifier
                .width(8.dp)
                .weight(1f)
                .clip(CircleShape)
                .background(cs.surfaceContainerHighest)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val fillH = this.size.height * animRatio
                if (fillH > 1f) {
                    drawRoundRect(
                        color = fillColor,
                        topLeft = Offset(0f, this.size.height - fillH),
                        size = Size(this.size.width, fillH),
                        cornerRadius = CornerRadius(this.size.width / 2f)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (volumeState.muted) "M" else "${volumeState.level}",
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = if (volumeState.muted) cs.error else cs.onSurfaceVariant
        )
    }
}
