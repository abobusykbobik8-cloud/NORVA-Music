package music.norva

import android.content.SharedPreferences
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.*

enum class LightMode(val title: String) {
    Rainbow("Rainbow"), Neon("Neon"), Cyberpunk("Cyberpunk"), Red("Red"),
    Ice("Ice"), Music("Music Reactive"), Custom("Custom")
}

enum class GraphicsMode(val title: String, val blur: Int, val interval: Long) {
    Eco("Eco", 0, 100), Balanced("Balanced", 34, 40),
    Ultra("Ultra", 48, 24), Extreme("Extreme Liquid Glass", 60, 16)
}

data class GlassOptions(
    val light: LightMode = LightMode.Rainbow,
    val graphics: GraphicsMode = GraphicsMode.Balanced,
    val brightness: Int = 76,
    val speed: Int = 45,
    val intensity: Int = 64,
    val hue: Int = 335,
    val haptics: Boolean = true
) {
    fun save(prefs: SharedPreferences) {
        prefs.edit().putString("lightMode", light.name).putString("graphicsMode", graphics.name)
            .putInt("lightBrightness", brightness).putInt("lightSpeed", speed).putInt("reactivity", intensity)
            .putInt("customHue", hue).putBoolean("glassHaptics", haptics).apply()
    }

    companion object {
        fun load(prefs: SharedPreferences) = GlassOptions(
            LightMode.entries.firstOrNull { it.name == prefs.getString("lightMode", "") } ?: LightMode.Rainbow,
            GraphicsMode.entries.firstOrNull { it.name == prefs.getString("graphicsMode", "") } ?: GraphicsMode.Balanced,
            prefs.getInt("lightBrightness", 76).coerceIn(0, 100), prefs.getInt("lightSpeed", 45).coerceIn(0, 100),
            prefs.getInt("reactivity", 64).coerceIn(0, 100), prefs.getInt("customHue", 335).coerceIn(0, 359),
            prefs.getBoolean("glassHaptics", true)
        )
    }
}

internal data class GlassScene(
    val options: GlassOptions, val enabled: Boolean, val motion: Boolean, val playing: Boolean,
    val phase: State<Float>, val spectrum: State<Spectrum>
) {
    val border = derivedStateOf { brush(Offset.Unspecified, 1f) }
}

internal val LocalGlass = staticCompositionLocalOf {
    GlassScene(GlassOptions(), true, false, false, mutableFloatStateOf(0f), mutableStateOf(Waveform.silence))
}

@Composable
internal fun rememberGlassScene(options: GlassOptions, enabled: Boolean, motion: Boolean,
    playing: Boolean, visualization: Boolean, foreground: Boolean): GlassScene {
    val animate = enabled && motion && foreground && options.graphics != GraphicsMode.Eco && options.speed > 0
    val phase = produceState(0f, animate, options.speed, options.graphics) {
        if (animate) {
            var start = 0L
            while (true) {
                val now = withFrameNanos { it }
                if (start == 0L) start = now
                value = ((now - start) / 1e9f * (.075f + options.speed * .007f)) % 1f
                if (options.graphics == GraphicsMode.Balanced) delay(9)
            }
        }
    }
    val analyze = foreground && playing && (visualization || (motion && options.intensity > 0 && options.graphics != GraphicsMode.Eco))
    DisposableEffect(analyze, options.graphics) {
        Waveform.eco = options.graphics == GraphicsMode.Eco
        Waveform.visible = analyze
        onDispose { Waveform.visible = false }
    }
    val spectrum = produceState(Waveform.silence, analyze, options.graphics) {
        if (analyze) while (true) {
            value = Waveform.spectrum
            delay(options.graphics.interval)
        } else value = Waveform.silence
    }
    return remember(options, enabled, motion, foreground, playing, phase, spectrum) {
        GlassScene(options, enabled, motion && foreground, playing, phase, spectrum)
    }
}

private fun GlassScene.brush(center: Offset, alpha: Float): Brush {
    val value = if (motion && options.intensity > 0 && options.graphics != GraphicsMode.Eco) spectrum.value else Waveform.silence
    val reactive = if (motion) options.intensity / 100f else 0f
    val head = phase.value * 360f
    val colors = when (options.light) {
        LightMode.Rainbow -> List(6) { (head + it * 60f) % 360f }
        LightMode.Neon -> listOf(172f, 142f, 65f, 172f, 225f)
        LightMode.Cyberpunk -> listOf(330f, 278f, 195f, 48f, 302f)
        LightMode.Red -> listOf(354f, 14f, 340f, 3f, 350f)
        LightMode.Ice -> listOf(195f, 210f, 165f, 225f, 190f)
        LightMode.Music -> listOf(356f + value.bass * 95f, 185f + value.mid * 87f,
            250f + value.treble * 95f, 52f + value.mid * 120f)
        LightMode.Custom -> List(5) { (options.hue + it * 7f) % 360f }
    }.mapIndexed { i, hue ->
        val gleam = .79f + .21f * sin((phase.value + i * .2f) * 2f * PI.toFloat())
        Color.hsv(hue % 360f, if (options.light == LightMode.Ice) .47f else .80f, gleam,
            (alpha * options.brightness / 100f * (.78f + value.bass * reactive * .95f)).coerceIn(0f, 1f))
    }
    return Brush.sweepGradient(colors + colors.first(), center)
}

@Composable
internal fun Modifier.lightFrame(radius: Int, strong: Boolean = false): Modifier {
    val scene = LocalGlass.current
    if (!scene.enabled) return this
    return drawWithContent {
        drawContent()
        val pulse = if (scene.motion && scene.options.graphics != GraphicsMode.Eco)
            scene.spectrum.value.bass * scene.options.intensity * .01f else 0f
        val width = (if (strong) 2.dp else 1.dp).toPx() * (1f + .56f * pulse)
        val inset = width / 2
        if (size.width > width && size.height > width) {
            val brush = scene.border.value
            if (strong && scene.options.graphics != GraphicsMode.Eco) {
                drawRoundRect(brush, Offset(inset * 3, inset * 3),
                    Size(size.width - inset * 6, size.height - inset * 6), CornerRadius(radius.dp.toPx()),
                    alpha = .20f, style = Stroke(width * 3))
            }
            drawRoundRect(brush, Offset(inset, inset), Size(size.width - width, size.height - width),
                CornerRadius(radius.dp.toPx()), style = Stroke(width))
        }
    }
}

@Composable
internal fun Modifier.glassTouch(haptic: Boolean = false): Modifier {
    val scene = LocalGlass.current
    val feedback = LocalHapticFeedback.current
    if (!scene.motion && !haptic) return this
    var point by remember { mutableStateOf(Offset.Unspecified) }
    var held by remember { mutableStateOf(false) }
    val wave = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val scale by animateFloatAsState(if (held && scene.motion) .975f else 1f,
        spring(dampingRatio = .58f, stiffness = 520f), label = "Пружина стекла")
    return pointerInput(scene.motion, scene.options.haptics, haptic) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            point = down.position
            held = true
            if (haptic && scene.options.haptics) feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            if (scene.motion) scope.launch {
                wave.snapTo(0f)
                wave.animateTo(1f, tween(540, easing = FastOutSlowInEasing))
            }
            do {
                val current = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                if (current?.pressed == true) point = current.position
            } while (current?.pressed == true)
            held = false
        }
    }.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }.drawWithContent {
        drawContent()
        if (scene.motion && point != Offset.Unspecified) {
            val progress = wave.value
            if (held) drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = .23f), Color.Transparent),
                point, size.minDimension * .7f), size.minDimension * .7f, point)
            if (progress < 1f) {
                val radius = size.maxDimension * (.06f + progress * .72f)
                drawCircle(scene.brush(point, (1f - progress) * .75f), radius, point,
                    style = Stroke((3f - progress * 2f).dp.toPx()))
            }
        }
    }
}

@Composable
internal fun Modifier.reactiveBackdrop(): Modifier {
    val scene = LocalGlass.current
    val high = scene.options.graphics == GraphicsMode.Ultra || scene.options.graphics == GraphicsMode.Extreme
    return if (Build.VERSION.SDK_INT >= 33 && high && scene.motion && scene.playing && scene.options.intensity > 0) this.then(shaderLayer(scene)) else this
}

@RequiresApi(33)
@Composable
private fun shaderLayer(scene: GlassScene): Modifier {
    val shader = remember {
        RuntimeShader("""
            uniform shader layer;
            uniform float2 bounds;
            uniform float phase, low, middle, high;
            half4 main(float2 p) {
                float2 uv = p / max(bounds, float2(1.0));
                float a = sin(uv.y * 19.0 - phase * 6.28318 + uv.x * 5.0);
                float b = cos(uv.x * 17.0 + phase * 6.28318 + uv.y * 3.0);
                float2 bend = float2(a * (4.0 + low * 29.0), b * (3.0 + middle * 18.0));
                half4 c = layer.eval(clamp(p + bend, float2(0.0), bounds - 1.0));
                return c + half4(half3((a + 1.0) * high * 0.045), 0.0);
            }
        """.trimIndent())
    }
    return Modifier.graphicsLayer {
        if (size.width > 0 && size.height > 0) {
            val sample = scene.spectrum.value
            val strength = scene.options.intensity / 100f
            shader.setFloatUniform("bounds", size.width, size.height)
            shader.setFloatUniform("phase", scene.phase.value)
            shader.setFloatUniform("low", sample.bass * strength)
            shader.setFloatUniform("middle", sample.mid * strength)
            shader.setFloatUniform("high", sample.treble * strength)
            renderEffect = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "layer").asComposeRenderEffect()
        }
    }
}

@Composable
internal fun Modifier.lightParticles(): Modifier {
    val scene = LocalGlass.current
    if (!scene.motion || scene.options.graphics == GraphicsMode.Eco || scene.options.intensity == 0) return this
    return drawWithContent {
        drawContent()
        val spectrum = scene.spectrum.value
        val strength = scene.options.intensity / 100f
        if (spectrum.bass + spectrum.mid + spectrum.treble < .02f) return@drawWithContent
        val phase = scene.phase.value * 2f * PI.toFloat()
        val count = if (scene.options.graphics == GraphicsMode.Extreme) 38 else 18
        repeat(count) { i ->
            val t = (i + 1).toFloat() / count
            val x = (.5f + .43f * sin(i * 2.159f + phase + spectrum.mid * strength)) * size.width
            val y = (t + .045f * sin(i + phase * 2 + spectrum.bass * 4)) * size.height
            val hue = (185 + 110 * t + spectrum.treble * 52) % 360
            drawCircle(Color.hsv(hue, .38f, 1f, (.10f + spectrum.treble * .23f) * strength),
                (1 + spectrum.bass * strength * 3.7f).dp.toPx(), Offset(x, y))
        }
    }
}
