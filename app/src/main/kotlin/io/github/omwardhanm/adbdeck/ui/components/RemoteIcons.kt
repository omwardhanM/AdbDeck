package io.github.omwardhanm.adbdeck.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class RemoteGlyph {
    POWER,
    BACK,
    HOME,
    MENU,
    VOL_ON,
    VOL_MUTE,
    PLUS,
    MINUS,
    PLAY_PAUSE,
    STOP,
    REWIND,
    FAST_FORWARD,
    PREV,
    NEXT,
    KEYBOARD,
    APPS,
    DEVICES,
    CAST,
    BROADCAST,
    CAPTION,
    GUIDE,
    INFO,
    LAST_CH,
    APP_SWITCH,
    ALL_APPS,
    PIN,
    PIN_FILLED,
    SCAN,
    CODE,
    FEEDBACK,
    DOWNLOAD
}

/**
 * Lightweight rounded-stroke geometric icons for TV/STB controls absent from
 * `material-icons-core` (keeps APK tiny without pulling `material-icons-extended`).
 */
@Composable
fun RemoteIcon(
    glyph: RemoteGlyph,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    size: Dp = 22.dp,
    strokeWidth: Dp = 2.dp,
    contentDescription: String? = null
) {
    val semanticsModifier = if (contentDescription != null) {
        modifier.semantics { this.contentDescription = contentDescription }
    } else {
        modifier
    }
    Canvas(modifier = semanticsModifier.size(size)) {
        val sw = strokeWidth.toPx()
        val s = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f

        when (glyph) {
            RemoteGlyph.POWER -> {
                drawArc(
                    color = tint,
                    startAngle = -52f,
                    sweepAngle = 284f,
                    useCenter = false,
                    topLeft = Offset(w * 0.17f, h * 0.21f),
                    size = Size(w * 0.66f, h * 0.66f),
                    style = s
                )
                drawLine(tint, Offset(cx, h * 0.12f), Offset(cx, h * 0.45f), sw, StrokeCap.Round)
            }
            RemoteGlyph.BACK -> {
                val p = Path().apply {
                    moveTo(w * 0.64f, h * 0.22f)
                    lineTo(w * 0.34f, cy)
                    lineTo(w * 0.64f, h * 0.78f)
                }
                drawPath(p, tint, style = s)
            }
            RemoteGlyph.HOME -> {
                val roof = Path().apply {
                    moveTo(w * 0.16f, h * 0.49f)
                    lineTo(cx, h * 0.19f)
                    lineTo(w * 0.84f, h * 0.49f)
                }
                drawPath(roof, tint, style = s)
                val body = Path().apply {
                    moveTo(w * 0.26f, h * 0.44f)
                    lineTo(w * 0.26f, h * 0.81f)
                    lineTo(w * 0.74f, h * 0.81f)
                    lineTo(w * 0.74f, h * 0.44f)
                }
                drawPath(body, tint, style = s)
            }
            RemoteGlyph.MENU -> {
                for (y in listOf(0.27f, 0.50f, 0.73f)) {
                    drawLine(tint, Offset(w * 0.18f, h * y), Offset(w * 0.82f, h * y), sw, StrokeCap.Round)
                }
            }
            RemoteGlyph.VOL_ON -> {
                drawSpeaker(tint, s, w, h)
                drawArc(tint, -42f, 84f, false, Offset(w * 0.44f, h * 0.31f), Size(w * 0.30f, h * 0.38f), style = s)
                drawArc(tint, -46f, 92f, false, Offset(w * 0.46f, h * 0.20f), Size(w * 0.42f, h * 0.60f), style = s)
            }
            RemoteGlyph.VOL_MUTE -> {
                drawSpeaker(tint, s, w, h)
                drawLine(tint, Offset(w * 0.62f, h * 0.37f), Offset(w * 0.86f, h * 0.63f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.86f, h * 0.37f), Offset(w * 0.62f, h * 0.63f), sw, StrokeCap.Round)
            }
            RemoteGlyph.PLUS -> {
                drawLine(tint, Offset(cx, h * 0.21f), Offset(cx, h * 0.79f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.21f, cy), Offset(w * 0.79f, cy), sw, StrokeCap.Round)
            }
            RemoteGlyph.MINUS -> {
                drawLine(tint, Offset(w * 0.23f, cy), Offset(w * 0.77f, cy), sw, StrokeCap.Round)
            }
            RemoteGlyph.PLAY_PAUSE -> {
                val play = Path().apply {
                    moveTo(w * 0.15f, h * 0.24f)
                    lineTo(w * 0.49f, cy)
                    lineTo(w * 0.15f, h * 0.76f)
                    close()
                }
                drawPath(play, tint)
                drawLine(tint, Offset(w * 0.64f, h * 0.25f), Offset(w * 0.64f, h * 0.75f), sw * 1.25f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.83f, h * 0.25f), Offset(w * 0.83f, h * 0.75f), sw * 1.25f, StrokeCap.Round)
            }
            RemoteGlyph.STOP -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.25f, h * 0.25f),
                    size = Size(w * 0.50f, h * 0.50f),
                    cornerRadius = CornerRadius(3.dp.toPx())
                )
            }
            RemoteGlyph.REWIND -> {
                drawTri(tint, w * 0.52f, h * 0.26f, w * 0.16f, cy, w * 0.52f, h * 0.74f)
                drawTri(tint, w * 0.85f, h * 0.26f, w * 0.49f, cy, w * 0.85f, h * 0.74f)
            }
            RemoteGlyph.FAST_FORWARD -> {
                drawTri(tint, w * 0.15f, h * 0.26f, w * 0.51f, cy, w * 0.15f, h * 0.74f)
                drawTri(tint, w * 0.48f, h * 0.26f, w * 0.84f, cy, w * 0.48f, h * 0.74f)
            }
            RemoteGlyph.PREV -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), sw, StrokeCap.Round)
                drawTri(tint, w * 0.77f, h * 0.24f, w * 0.35f, cy, w * 0.77f, h * 0.76f)
            }
            RemoteGlyph.NEXT -> {
                drawTri(tint, w * 0.23f, h * 0.24f, w * 0.65f, cy, w * 0.23f, h * 0.76f)
                drawLine(tint, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), sw, StrokeCap.Round)
            }
            RemoteGlyph.KEYBOARD -> {
                drawRoundRect(tint, Offset(w * 0.11f, h * 0.24f), Size(w * 0.78f, h * 0.52f), CornerRadius(3.dp.toPx()), style = s)
                for (x in listOf(0.28f, 0.43f, 0.57f, 0.72f)) {
                    drawCircle(tint, sw * 0.55f, Offset(w * x, h * 0.42f))
                }
                drawLine(tint, Offset(w * 0.29f, h * 0.61f), Offset(w * 0.71f, h * 0.61f), sw, StrokeCap.Round)
            }
            RemoteGlyph.APPS, RemoteGlyph.ALL_APPS -> {
                val box = w * 0.26f
                for (row in 0..1) {
                    for (col in 0..1) {
                        drawRoundRect(
                            color = tint,
                            topLeft = Offset(w * (0.19f + col * 0.36f), h * (0.19f + row * 0.36f)),
                            size = Size(box, box),
                            cornerRadius = CornerRadius(2.5.dp.toPx()),
                            style = s
                        )
                    }
                }
            }
            RemoteGlyph.DEVICES -> {
                drawRoundRect(tint, Offset(w * 0.13f, h * 0.20f), Size(w * 0.74f, h * 0.50f), CornerRadius(3.dp.toPx()), style = s)
                drawLine(tint, Offset(w * 0.35f, h * 0.81f), Offset(w * 0.65f, h * 0.81f), sw, StrokeCap.Round)
                drawLine(tint, Offset(cx, h * 0.70f), Offset(cx, h * 0.81f), sw, StrokeCap.Round)
            }
            RemoteGlyph.CAST -> {
                val frame = Path().apply {
                    moveTo(w * 0.13f, h * 0.37f)
                    lineTo(w * 0.13f, h * 0.27f)
                    quadraticTo(w * 0.13f, h * 0.19f, w * 0.21f, h * 0.19f)
                    lineTo(w * 0.79f, h * 0.19f)
                    quadraticTo(w * 0.87f, h * 0.19f, w * 0.87f, h * 0.27f)
                    lineTo(w * 0.87f, h * 0.73f)
                    quadraticTo(w * 0.87f, h * 0.81f, w * 0.79f, h * 0.81f)
                    lineTo(w * 0.57f, h * 0.81f)
                }
                drawPath(frame, tint, style = s)
                val ox = w * 0.13f
                val oy = h * 0.81f
                val r0 = w * 0.08f
                val r1 = w * 0.17f
                val r2 = w * 0.33f
                drawArc(
                    color = tint,
                    startAngle = -90f,
                    sweepAngle = 90f,
                    useCenter = true,
                    topLeft = Offset(ox - r0, oy - r0),
                    size = Size(r0 * 2f, r0 * 2f)
                )
                drawArc(
                    color = tint,
                    startAngle = -90f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(ox - r1, oy - r1),
                    size = Size(r1 * 2f, r1 * 2f),
                    style = s
                )
                drawArc(
                    color = tint,
                    startAngle = -90f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(ox - r2, oy - r2),
                    size = Size(r2 * 2f, r2 * 2f),
                    style = s
                )
            }
            RemoteGlyph.BROADCAST -> {
                drawCircle(tint, sw * 1.1f, Offset(cx, cy))
                drawArc(tint, -45f, 90f, false, Offset(w * 0.24f, h * 0.24f), Size(w * 0.52f, h * 0.52f), style = s)
                drawArc(tint, 135f, 90f, false, Offset(w * 0.24f, h * 0.24f), Size(w * 0.52f, h * 0.52f), style = s)
                drawArc(tint, -50f, 100f, false, Offset(w * 0.10f, h * 0.10f), Size(w * 0.80f, h * 0.80f), style = s)
                drawArc(tint, 130f, 100f, false, Offset(w * 0.10f, h * 0.10f), Size(w * 0.80f, h * 0.80f), style = s)
            }
            RemoteGlyph.CAPTION -> {
                drawRoundRect(tint, Offset(w * 0.13f, h * 0.24f), Size(w * 0.74f, h * 0.52f), CornerRadius(3.dp.toPx()), style = s)
                drawLine(tint, Offset(w * 0.27f, h * 0.45f), Offset(w * 0.45f, h * 0.45f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.55f, h * 0.45f), Offset(w * 0.73f, h * 0.45f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.27f, h * 0.60f), Offset(w * 0.57f, h * 0.60f), sw, StrokeCap.Round)
            }
            RemoteGlyph.GUIDE -> {
                for (y in listOf(0.29f, 0.50f, 0.71f)) {
                    drawCircle(tint, sw * 0.65f, Offset(w * 0.23f, h * y))
                    drawLine(tint, Offset(w * 0.39f, h * y), Offset(w * 0.80f, h * y), sw, StrokeCap.Round)
                }
            }
            RemoteGlyph.INFO -> {
                drawCircle(tint, w * 0.35f, Offset(cx, cy), style = s)
                drawCircle(tint, sw * 0.6f, Offset(cx, h * 0.33f))
                drawLine(tint, Offset(cx, h * 0.46f), Offset(cx, h * 0.67f), sw, StrokeCap.Round)
            }
            RemoteGlyph.LAST_CH -> {
                drawArc(tint, 120f, 280f, false, Offset(w * 0.20f, h * 0.20f), Size(w * 0.60f, h * 0.60f), style = s)
                val arrow = Path().apply {
                    moveTo(w * 0.22f, h * 0.19f)
                    lineTo(w * 0.20f, h * 0.40f)
                    lineTo(w * 0.39f, h * 0.36f)
                }
                drawPath(arrow, tint, style = s)
            }
            RemoteGlyph.APP_SWITCH -> {
                drawRoundRect(tint, Offset(w * 0.28f, h * 0.21f), Size(w * 0.44f, h * 0.58f), CornerRadius(3.dp.toPx()), style = s)
                drawLine(tint, Offset(w * 0.14f, h * 0.31f), Offset(w * 0.14f, h * 0.69f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.86f, h * 0.31f), Offset(w * 0.86f, h * 0.69f), sw, StrokeCap.Round)
            }
            RemoteGlyph.PIN, RemoteGlyph.PIN_FILLED -> {
                val filled = glyph == RemoteGlyph.PIN_FILLED
                val p = Path().apply {
                    moveTo(w * 0.36f, h * 0.19f)
                    lineTo(w * 0.64f, h * 0.19f)
                    lineTo(w * 0.60f, h * 0.46f)
                    lineTo(w * 0.73f, h * 0.56f)
                    lineTo(w * 0.27f, h * 0.56f)
                    lineTo(w * 0.40f, h * 0.46f)
                    close()
                }
                drawPath(p, tint, style = if (filled) Fill else s)
                drawLine(tint, Offset(cx, h * 0.56f), Offset(cx, h * 0.83f), sw, StrokeCap.Round)
            }
            RemoteGlyph.SCAN -> {
                drawCircle(tint, w * 0.10f, Offset(cx, cy))
                drawArc(tint, -40f, 80f, false, Offset(w * 0.25f, h * 0.25f), Size(w * 0.50f, h * 0.50f), style = s)
                drawArc(tint, 140f, 80f, false, Offset(w * 0.25f, h * 0.25f), Size(w * 0.50f, h * 0.50f), style = s)
                drawArc(tint, -50f, 100f, false, Offset(w * 0.11f, h * 0.11f), Size(w * 0.78f, h * 0.78f), style = s)
                drawArc(tint, 130f, 100f, false, Offset(w * 0.11f, h * 0.11f), Size(w * 0.78f, h * 0.78f), style = s)
            }
            RemoteGlyph.CODE -> {
                val left = Path().apply {
                    moveTo(w * 0.36f, h * 0.28f)
                    lineTo(w * 0.14f, cy)
                    lineTo(w * 0.36f, h * 0.72f)
                }
                val right = Path().apply {
                    moveTo(w * 0.64f, h * 0.28f)
                    lineTo(w * 0.86f, cy)
                    lineTo(w * 0.64f, h * 0.72f)
                }
                drawPath(left, tint, style = s)
                drawPath(right, tint, style = s)
                drawLine(tint, Offset(w * 0.56f, h * 0.20f), Offset(w * 0.44f, h * 0.80f), sw, StrokeCap.Round)
            }
            RemoteGlyph.FEEDBACK -> {
                val bubble = Path().apply {
                    moveTo(w * 0.22f, h * 0.20f)
                    lineTo(w * 0.78f, h * 0.20f)
                    quadraticTo(w * 0.86f, h * 0.20f, w * 0.86f, h * 0.28f)
                    lineTo(w * 0.86f, h * 0.60f)
                    quadraticTo(w * 0.86f, h * 0.68f, w * 0.78f, h * 0.68f)
                    lineTo(w * 0.44f, h * 0.68f)
                    lineTo(w * 0.24f, h * 0.82f)
                    lineTo(w * 0.24f, h * 0.68f)
                    lineTo(w * 0.22f, h * 0.68f)
                    quadraticTo(w * 0.14f, h * 0.68f, w * 0.14f, h * 0.60f)
                    lineTo(w * 0.14f, h * 0.28f)
                    quadraticTo(w * 0.14f, h * 0.20f, w * 0.22f, h * 0.20f)
                    close()
                }
                drawPath(bubble, tint, style = s)
                drawLine(tint, Offset(w * 0.31f, h * 0.38f), Offset(w * 0.69f, h * 0.38f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.31f, h * 0.52f), Offset(w * 0.55f, h * 0.52f), sw, StrokeCap.Round)
            }
            RemoteGlyph.DOWNLOAD -> {
                drawLine(tint, Offset(cx, h * 0.18f), Offset(cx, h * 0.62f), sw, StrokeCap.Round)
                val arrow = Path().apply {
                    moveTo(w * 0.32f, h * 0.45f)
                    lineTo(cx, h * 0.64f)
                    lineTo(w * 0.68f, h * 0.45f)
                }
                drawPath(arrow, tint, style = s)
                val tray = Path().apply {
                    moveTo(w * 0.18f, h * 0.66f)
                    lineTo(w * 0.18f, h * 0.78f)
                    quadraticTo(w * 0.18f, h * 0.83f, w * 0.24f, h * 0.83f)
                    lineTo(w * 0.76f, h * 0.83f)
                    quadraticTo(w * 0.82f, h * 0.83f, w * 0.82f, h * 0.78f)
                    lineTo(w * 0.82f, h * 0.66f)
                }
                drawPath(tray, tint, style = s)
            }
        }
    }
}

private fun DrawScope.drawSpeaker(tint: Color, s: Stroke, w: Float, h: Float) {
    val p = Path().apply {
        moveTo(w * 0.16f, h * 0.40f)
        lineTo(w * 0.32f, h * 0.40f)
        lineTo(w * 0.50f, h * 0.23f)
        lineTo(w * 0.50f, h * 0.77f)
        lineTo(w * 0.32f, h * 0.60f)
        lineTo(w * 0.16f, h * 0.60f)
        close()
    }
    drawPath(p, tint, style = s)
}

private fun DrawScope.drawTri(tint: Color, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
    drawPath(
        Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
            lineTo(x3, y3)
            close()
        },
        tint
    )
}
