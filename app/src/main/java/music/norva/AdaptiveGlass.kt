package music.norva

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal fun thermalMode(requested: GraphicsMode, status: Int) = when {
    status >= PowerManager.THERMAL_STATUS_SEVERE -> GraphicsMode.Eco
    status >= PowerManager.THERMAL_STATUS_MODERATE -> minOf(requested, GraphicsMode.Balanced)
    else -> requested
}

@Composable
internal fun adaptiveOptions(request: GlassOptions, active: Boolean): GlassOptions {
    val power = LocalContext.current.getSystemService(PowerManager::class.java) ?: return request
    var status by remember { mutableIntStateOf(power.currentThermalStatus) }
    var limit by remember { mutableIntStateOf(status) }
    DisposableEffect(power, active) {
        val listener = PowerManager.OnThermalStatusChangedListener { status = it }
        if (active) {
            status = power.currentThermalStatus
            power.addThermalStatusListener(listener)
        }
        onDispose { if (active) power.removeThermalStatusListener(listener) }
    }
    LaunchedEffect(status, active) {
        if (active) {
            if (status < limit) delay(30000)
            limit = status
        }
    }
    return request.copy(graphics = thermalMode(request.graphics, maxOf(limit, status)))
}

internal val LocalLens = staticCompositionLocalOf<Bitmap?> { null }

// One small, prefiltered texture for all panels. Avoid copying the window every frame.
@Composable
internal fun lensTexture(cover: Bitmap?, mode: GraphicsMode): Bitmap? {
    if (Build.VERSION.SDK_INT < 33 || mode < GraphicsMode.Ultra) return null
    val resources = LocalContext.current.resources
    val texture by produceState<Bitmap?>(null, cover) {
        value = withContext(Dispatchers.Default) {
            val src = cover ?: BitmapFactory.decodeResource(resources, R.drawable.norva_cover,
                BitmapFactory.Options().apply { inSampleSize = 4 })
            // Progressive 2x reduction averages neighbouring texels before each decimation.
            var result = src
            while (maxOf(result.width, result.height) > 48) {
                val factor = maxOf(.5f, 48f / maxOf(result.width, result.height))
                result = Bitmap.createScaledBitmap(result, (result.width * factor).toInt().coerceAtLeast(1),
                    (result.height * factor).toInt().coerceAtLeast(1), true)
            }
            result
        }
    }
    return texture
}

@Composable
internal fun Modifier.liquidPanel(radius: Int): Modifier {
    val scene = LocalGlass.current
    val image = LocalLens.current
    val moving = scene.motion && scene.options.graphics != GraphicsMode.Eco
    val strength = if (moving) scene.options.intensity * .01f else 0f
    val body = if (strength == 0f) this else graphicsLayer {
        val s = scene.spectrum.value
        scaleX = 1f - .009f * strength * s.bass
        scaleY = 1f + strength * (.027f * s.bass - .012f * s.mid)
    }
    return if (Build.VERSION.SDK_INT >= 33 && image != null)
        body.then(lensLayer(scene, image, radius, strength)) else body
}

@RequiresApi(33)
@Composable
private fun lensLayer(scene: GlassScene, image: Bitmap, radius: Int, strength: Float): Modifier {
    val shader = remember(image) {
        RuntimeShader(LENS).apply {
            setInputShader("art", BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            })
            setFloatUniform("tex", image.width.toFloat(), image.height.toFloat())
        }
    }
    val brush = remember(shader) { ShaderBrush(shader) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var screen by remember { mutableStateOf(Offset(1f, 1f)) }
    return Modifier.onGloballyPositioned {
        origin = it.positionInRoot()
        var root = it
        while (root.parentLayoutCoordinates != null) root = root.parentLayoutCoordinates!!
        screen = Offset(root.size.width.toFloat(), root.size.height.toFloat())
    }.drawBehind {
        val s = scene.spectrum.value
        shader.setFloatUniform("panel", size.width, size.height)
        shader.setFloatUniform("screen", screen.x, screen.y)
        shader.setFloatUniform("origin", origin.x, origin.y)
        shader.setFloatUniform("radius", radius.dp.toPx())
        shader.setFloatUniform("audio", s.bass * strength, s.mid * strength, s.treble * strength)
        shader.setFloatUniform("time", if (scene.playing) scene.phase.value * 6.283185f else 0f)
        drawRect(brush)
    }
}

// Rounded bevel normal, air-to-glass Snell refraction and Schlick reflectance.
private const val LENS = """
uniform shader art;
uniform float2 tex, panel, screen, origin;
uniform float3 audio;
uniform float radius, time;
half4 main(float2 p) {
    float2 h = panel * 0.5;
    float r = min(radius, min(h.x,h.y));
    float2 q = abs(p-h) - h + r;
    float2 corner = max(q, float2(0.0));
    float d = r - length(corner) - min(max(q.x,q.y),0.0);
    float2 dir = length(corner)>0.001 ? normalize(corner) :
        (q.x>q.y ? float2(1,0) : float2(0,1));
    float rim = 1.0-smoothstep(0.0,max(1.0,r*(0.62+audio.x*0.34)),d);
    float2 ripple = sin(p.yx*0.034 + float2(time,-time)*2.0);
    float2 slope = sign(p-h)*dir*rim*2.4 + ripple*audio.xy*0.32;
    float3 n = normalize(float3(slope,1.0));
    float3 ray = refract(float3(0,0,-1),n,0.66667);
    float2 offset = ray.xy * (r*(0.65+audio.x*0.5)) / max(0.25,-ray.z);
    float scale = max(screen.x/tex.x,screen.y/tex.y);
    float2 uv = (p+origin-screen*0.5+offset)/scale+tex*0.5;
    half3 tint = art.eval(uv).rgb;
    float3 light = normalize(float3(cos(time),sin(time),0.7));
    float spec = pow(max(0.0,dot(reflect(float3(0,0,-1),n),light)),14.0);
    float fresnel = 0.04+0.96*pow(1.0-n.z,5.0);
    float shine = rim*(fresnel+spec*(0.36+audio.z*0.48));
    return half4(mix(tint,half3(1.0),min(shine,1.0))*0.38,0.38);
}
"""
