package com.voyagersquare.rkfilm.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.voyagersquare.rkfilm.camera.FlashMode

val Orange = Color(0xFFF2A900)

/** Jednostavne ikone nacrtane u kodu (u stilu tankih linija kao u sistemskoj kameri). */
@Composable
private fun LineIcon(size: Dp, modifier: Modifier = Modifier, draw: DrawScope.(Stroke, Float) -> Unit) {
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 24f
        draw(Stroke(width = 1.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round), u)
    }
}

@Composable
fun FlashIcon(mode: FlashMode, modifier: Modifier = Modifier, color: Color = Color.White) =
    LineIcon(26.dp, modifier) { stroke, u ->
        val bolt = Path().apply {
            moveTo(13f * u, 2.5f * u); lineTo(5.5f * u, 13.5f * u); lineTo(11f * u, 13.5f * u)
            lineTo(10f * u, 21.5f * u); lineTo(18f * u, 10f * u); lineTo(12.5f * u, 10f * u); close()
        }
        drawPath(bolt, if (mode == FlashMode.ON) Orange else color, style = stroke)
        when (mode) {
            FlashMode.OFF -> drawLine(color, Offset(4f * u, 3.5f * u), Offset(20f * u, 20.5f * u), stroke.width, StrokeCap.Round)
            FlashMode.AUTO -> {
                // malo slovo A
                val a = Path().apply {
                    moveTo(17f * u, 22f * u); lineTo(19.5f * u, 15f * u); lineTo(22f * u, 22f * u)
                    moveTo(18f * u, 19.5f * u); lineTo(21f * u, 19.5f * u)
                }
                drawPath(a, color, style = Stroke(1.4f * u, cap = StrokeCap.Round))
            }
            FlashMode.ON -> Unit
        }
    }

@Composable
fun ChevronIcon(up: Boolean, modifier: Modifier = Modifier) = LineIcon(28.dp, modifier) { stroke, u ->
    val p = Path().apply {
        if (up) { moveTo(5f * u, 15f * u); lineTo(12f * u, 10f * u); lineTo(19f * u, 15f * u) }
        else { moveTo(5f * u, 10f * u); lineTo(12f * u, 15f * u); lineTo(19f * u, 10f * u) }
    }
    drawPath(p, Color.White, style = stroke)
}

@Composable
fun GridIcon(active: Boolean, modifier: Modifier = Modifier) = LineIcon(24.dp, modifier) { stroke, u ->
    val c = if (active) Orange else Color.White
    drawRoundRect(c, Offset(3f * u, 3f * u), Size(18f * u, 18f * u), CornerRadius(2f * u), style = stroke)
    for (k in listOf(9f, 15f)) {
        drawLine(c, Offset(k * u, 3f * u), Offset(k * u, 21f * u), stroke.width * 0.7f)
        drawLine(c, Offset(3f * u, k * u), Offset(21f * u, k * u), stroke.width * 0.7f)
    }
}

@Composable
fun GalleryIcon(modifier: Modifier = Modifier) = LineIcon(30.dp, modifier) { stroke, u ->
    drawRoundRect(Color.White, Offset(3f * u, 4f * u), Size(18f * u, 16f * u), CornerRadius(2.5f * u), style = stroke)
    val m = Path().apply {
        moveTo(5f * u, 18f * u); lineTo(10f * u, 12f * u); lineTo(13.5f * u, 15.5f * u)
        lineTo(15.5f * u, 13.5f * u); lineTo(19f * u, 18f * u); close()
    }
    drawPath(m, Color.White)
    drawCircle(Color.White, 1.6f * u, Offset(16f * u, 8.5f * u))
}

@Composable
fun SwitchCameraIcon(modifier: Modifier = Modifier) = LineIcon(32.dp, modifier) { stroke, u ->
    val body = Path().apply {
        moveTo(3f * u, 8f * u); lineTo(7f * u, 8f * u); lineTo(8.5f * u, 5.5f * u); lineTo(15.5f * u, 5.5f * u)
        lineTo(17f * u, 8f * u); lineTo(21f * u, 8f * u); lineTo(21f * u, 19.5f * u); lineTo(3f * u, 19.5f * u); close()
    }
    drawPath(body, Color.White, style = stroke)
    drawArc(Color.White, 200f, 140f, false, Offset(8.5f * u, 9.5f * u), Size(7f * u, 7f * u), style = stroke)
    drawArc(Color.White, 20f, 140f, false, Offset(8.5f * u, 9.5f * u), Size(7f * u, 7f * u), style = stroke)
    // strelice
    drawLine(Color.White, Offset(15.3f * u, 11.3f * u), Offset(15.6f * u, 9.4f * u), stroke.width)
    drawLine(Color.White, Offset(8.7f * u, 14.7f * u), Offset(8.4f * u, 16.6f * u), stroke.width)
}

@Composable
fun ResetIcon(modifier: Modifier = Modifier) = LineIcon(26.dp, modifier) { stroke, u ->
    drawArc(Color.White, -60f, 300f, false, Offset(5f * u, 5f * u), Size(14f * u, 14f * u), style = stroke)
    val head = Path().apply {
        moveTo(15.5f * u, 3.5f * u); lineTo(15.8f * u, 7.2f * u); lineTo(12f * u, 7.5f * u)
    }
    drawPath(head, Color.White, style = stroke)
}

@Composable
fun ImportIcon(modifier: Modifier = Modifier) = LineIcon(26.dp, modifier) { stroke, u ->
    // tri preklopljena kruga (kao "filteri") – uvoz i primjena filma
    drawCircle(Color.White, 5f * u, Offset(12f * u, 8.5f * u), style = stroke)
    drawCircle(Color.White, 5f * u, Offset(8.5f * u, 14.5f * u), style = stroke)
    drawCircle(Color.White, 5f * u, Offset(15.5f * u, 14.5f * u), style = stroke)
}
