package music.norva

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp

internal enum class Season(val label: String, val light: Color, val dark: Color, val glow: Color) {
    Default("Обычная", Color.Transparent, Color.Transparent, Color.Transparent),
    Spring("Весна", Color(0xff972659), Color(0xffffacd1), Color(0xff8aeaaf)),
    Summer("Лето", Color(0xff006857), Color(0xff66f5da), Color(0xffffbe42)),
    Autumn("Осень", Color(0xff933806), Color(0xffffb779), Color(0xffe25437)),
    Winter("Зима", Color(0xff15569d), Color(0xff8de2ff), Color(0xff968cff))
}

@Composable
internal fun SeasonalLight(season: Season, white: Boolean) {
    if (season == Season.Default) return
    Canvas(Modifier.fillMaxSize()) {
        val tone = if (white) season.light else season.dark
        drawRect(Brush.radialGradient(listOf(season.glow.copy(alpha = .33f), Color.Transparent),
            Offset(size.width * .87f, size.height * .1f), size.width * .86f))
        drawRect(Brush.radialGradient(listOf(tone.copy(alpha = .21f), Color.Transparent),
            Offset(0f, size.height * .81f), size.width))
        repeat(13) { i ->
            val x = if (i % 2 == 0) .91f else .08f
            val radius = (8 + (i * 13) % 17).dp.toPx()
            val ink = tone.copy(alpha = if (i == 0) .55f else .14f)
            translate(size.width * x, size.height * (.085f + i * .071f)) {
                rotate(i * 37f, Offset.Zero) {
                    when (season) {
                        Season.Spring -> {
                            repeat(5) { rotate(it * 72f, Offset.Zero) {
                                drawOval(ink, Offset(-radius*.34f, -radius), Size(radius*.68f, radius))
                            } }
                            drawCircle(season.glow.copy(alpha = ink.alpha), radius * .21f, Offset.Zero)
                        }
                        Season.Summer -> {
                            drawCircle(season.glow.copy(alpha = ink.alpha), radius*.57f, Offset.Zero)
                            repeat(10) { rotate(it * 36f, Offset.Zero) {
                                drawLine(ink, Offset(0f, radius*.75f), Offset(0f, radius), radius*.11f, StrokeCap.Round)
                            } }
                        }
                        Season.Autumn -> {
                            drawPath(Path().apply {
                                moveTo(0f, -radius)
                                cubicTo(radius,0f,radius*.35f,radius,0f,radius)
                                cubicTo(-radius,radius*.42f,-radius*.4f,0f,0f,-radius)
                            }, ink)
                            drawLine(ink, Offset.Zero, Offset(0f, radius*1.35f), radius*.09f)
                        }
                        Season.Winter -> repeat(6) { rotate(it * 60f, Offset.Zero) {
                            drawLine(ink, Offset.Zero, Offset(0f, radius), radius*.09f, StrokeCap.Round)
                            for (side in listOf(-1,1)) drawLine(ink, Offset(0f,radius*.53f),
                                Offset(side*radius*.24f,radius*.76f), radius*.08f)
                        } }
                        Season.Default -> Unit
                    }
                }
            }
        }
    }
}
