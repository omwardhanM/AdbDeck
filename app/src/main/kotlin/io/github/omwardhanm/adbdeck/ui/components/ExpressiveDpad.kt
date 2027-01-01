package io.github.omwardhanm.adbdeck.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.omwardhanm.adbdeck.ui.theme.LocalHapticsEnabled
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.RemoteKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Material 3 Expressive circular D-pad with spring-driven directional highlights,
 * shape-morphing central OK dome (circle → rounded squircle), polar hit detection,
 * true press-and-hold repeat (`keyDown`/`keyUp`), OK long-press, and TalkBack actions.
 */
@Composable
fun ExpressiveDpad(
    onKeyDown: (RemoteKey) -> Unit,
    onKeyUp: (RemoteKey) -> Unit,
    onKeyTap: (RemoteKey, PressMode) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 248.dp,
    enabled: Boolean = true
) {
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val haptics = LocalHapticsEnabled.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val curDown by rememberUpdatedState(onKeyDown)
    val curUp by rememberUpdatedState(onKeyUp)
    val curTap by rememberUpdatedState(onKeyTap)
    val curHaptics by rememberUpdatedState(haptics)

    var pressedKey by remember { mutableStateOf<RemoteKey?>(null) }

    val okDiameter = size * 0.39f
    val okPressed = pressedKey == RemoteKey.DPAD_CENTER
    val okCorner by animateDpAsState(
        targetValue = if (okPressed) okDiameter * 0.28f else okDiameter * 0.50f,
        animationSpec = motion.fastSpatialSpec(),
        label = "okCorner"
    )
    val okScale by animateFloatAsState(
        targetValue = if (okPressed) 0.91f else 1f,
        animationSpec = motion.fastSpatialSpec(),
        label = "okScale"
    )
    val okBg by animateColorAsState(
        targetValue = if (okPressed) cs.tertiary else cs.primary,
        animationSpec = motion.fastEffectsSpec(),
        label = "okBg"
    )
    val okFg by animateColorAsState(
        targetValue = if (okPressed) cs.onTertiary else cs.onPrimary,
        animationSpec = motion.fastEffectsSpec(),
        label = "okFg"
    )
    val discScale by animateFloatAsState(
        targetValue = if (pressedKey != null && !okPressed) 0.978f else 1f,
        animationSpec = motion.fastSpatialSpec(),
        label = "discScale"
    )

    Box(
        modifier = modifier
            .size(size)
            .alpha(if (enabled) 1f else 0.45f)
            .clearAndSetSemantics {
                contentDescription = "Navigation D-Pad"
                if (enabled) {
                    customActions = listOf(
                        CustomAccessibilityAction("Up") { curTap(RemoteKey.DPAD_UP, PressMode.TAP); true },
                        CustomAccessibilityAction("Down") { curTap(RemoteKey.DPAD_DOWN, PressMode.TAP); true },
                        CustomAccessibilityAction("Left") { curTap(RemoteKey.DPAD_LEFT, PressMode.TAP); true },
                        CustomAccessibilityAction("Right") { curTap(RemoteKey.DPAD_RIGHT, PressMode.TAP); true },
                        CustomAccessibilityAction("OK") { curTap(RemoteKey.DPAD_CENTER, PressMode.TAP); true }
                    )
                } else {
                    disabled()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val cx = this.size.width / 2f
                    val cy = this.size.height / 2f
                    val dx = down.position.x - cx
                    val dy = down.position.y - cy
                    val radius = minOf(this.size.width, this.size.height) / 2f
                    val dist = hypot(dx, dy)
                    if (dist > radius) return@awaitEachGesture

                    val target = when {
                        dist <= radius * 0.39f -> RemoteKey.DPAD_CENTER
                        abs(dx) > abs(dy) -> if (dx > 0f) RemoteKey.DPAD_RIGHT else RemoteKey.DPAD_LEFT
                        else -> if (dy > 0f) RemoteKey.DPAD_DOWN else RemoteKey.DPAD_UP
                    }

                    pressedKey = target
                    if (curHaptics) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }

                    var longFired = false
                    val longJob = if (target == RemoteKey.DPAD_CENTER) {
                        scope.launch {
                            delay(480L)
                            longFired = true
                            if (curHaptics) {
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            }
                            curTap(RemoteKey.DPAD_CENTER, PressMode.LONG_PRESS)
                        }
                    } else {
                        curDown(target)
                        null
                    }

                    val up = try {
                        waitForUpOrCancellation()
                    } finally {
                        longJob?.cancel()
                        if (target != RemoteKey.DPAD_CENTER) {
                            curUp(target)
                        }
                        pressedKey = null
                    }
                    if (up != null && target == RemoteKey.DPAD_CENTER && !longFired) {
                        curTap(RemoteKey.DPAD_CENTER, PressMode.TAP)
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = CircleShape,
            color = cs.surfaceContainerHigh,
            tonalElevation = 2.dp,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = discScale
                    scaleY = discScale
                    when (pressedKey) {
                        RemoteKey.DPAD_UP -> translationY = (-2.5).dp.toPx()
                        RemoteKey.DPAD_DOWN -> translationY = 2.5.dp.toPx()
                        RemoteKey.DPAD_LEFT -> translationX = (-2.5).dp.toPx()
                        RemoteKey.DPAD_RIGHT -> translationX = 2.5.dp.toPx()
                        else -> Unit
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = minOf(this.size.width, this.size.height) / 2f
                val cx = this.size.width / 2f
                val cy = this.size.height / 2f

                // Active quadrant arc wedge in primaryContainer
                val startAngle = when (pressedKey) {
                    RemoteKey.DPAD_RIGHT -> -45f
                    RemoteKey.DPAD_DOWN -> 45f
                    RemoteKey.DPAD_LEFT -> 135f
                    RemoteKey.DPAD_UP -> 225f
                    else -> null
                }
                if (startAngle != null) {
                    drawArc(
                        color = cs.primaryContainer,
                        startAngle = startAngle,
                        sweepAngle = 90f,
                        useCenter = true
                    )
                }

                // Directional rounded chevrons (zero Path allocations per draw frame)
                val notch = r * 0.71f
                val wing = r * 0.088f
                val tip = r * 0.068f
                val sw = 2.8.dp.toPx()
                fun chevronColor(key: RemoteKey) =
                    if (pressedKey == key) cs.onPrimaryContainer else cs.onSurfaceVariant

                val upColor = chevronColor(RemoteKey.DPAD_UP)
                val upApex = Offset(cx, cy - notch - tip * 0.6f)
                drawLine(upColor, Offset(cx - wing, cy - notch + tip), upApex, sw, StrokeCap.Round)
                drawLine(upColor, upApex, Offset(cx + wing, cy - notch + tip), sw, StrokeCap.Round)

                val downColor = chevronColor(RemoteKey.DPAD_DOWN)
                val downApex = Offset(cx, cy + notch + tip * 0.6f)
                drawLine(downColor, Offset(cx - wing, cy + notch - tip), downApex, sw, StrokeCap.Round)
                drawLine(downColor, downApex, Offset(cx + wing, cy + notch - tip), sw, StrokeCap.Round)

                val leftColor = chevronColor(RemoteKey.DPAD_LEFT)
                val leftApex = Offset(cx - notch - tip * 0.6f, cy)
                drawLine(leftColor, Offset(cx - notch + tip, cy - wing), leftApex, sw, StrokeCap.Round)
                drawLine(leftColor, leftApex, Offset(cx - notch + tip, cy + wing), sw, StrokeCap.Round)

                val rightColor = chevronColor(RemoteKey.DPAD_RIGHT)
                val rightApex = Offset(cx + notch + tip * 0.6f, cy)
                drawLine(rightColor, Offset(cx + notch - tip, cy - wing), rightApex, sw, StrokeCap.Round)
                drawLine(rightColor, rightApex, Offset(cx + notch - tip, cy + wing), sw, StrokeCap.Round)
            }
        }

        // Expressive shape-morphing central OK button
        Surface(
            shape = RoundedCornerShape(okCorner),
            color = okBg,
            contentColor = okFg,
            tonalElevation = 4.dp,
            modifier = Modifier
                .size(okDiameter)
                .graphicsLayer {
                    scaleX = okScale
                    scaleY = okScale
                }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "OK",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
            }
        }
    }
}
