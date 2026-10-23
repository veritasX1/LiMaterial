/*
 * Copyright 2026, LiSoftware
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Enthält Shader und Werte aus Kyant0/AndroidLiquidGlass „backdrop“ 2.0.1 (Stand 65ab177),
 * Copyright 2025 Kyant, Apache License 2.0 (siehe NOTICE): internal/Shaders.kt (RoundedRectSDF,
 * RoundedRectRefractionShaderString, DefaultHighlightShaderString), effects/ColorFilter.kt (vibrancy),
 * effects/Lens.kt, effects/Blur.kt, highlight/Highlight*.kt, shadow/Shadow.kt. Geändert: in eine Klasse ohne Compose
 * zusammengezogen (auch für Views), Namen deutsch, Polster und Verkettung wie DrawBackdropNode.
 */

package li.material

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Liquid Glass mit Kyants Optik (Olaf 23.10.: „ich glaube kyant ist näher am original“, auch mit Sättigung lag Kyant
 * vorn → Werte und Shaderlogik vollständig übernehmen, keine Bibliothek). Reihenfolge wie Kyants drawBackdrop:
 * Schatten außen → Ausschnitt mit Sättigung → Unschärfe → Brechung (RenderEffect) → Tönung → Inhalt → Glanz.
 *
 * Gebrauch: [polsterPx] um die Fläche herum mit aufnehmen, [effekt] als RenderEffect auf diese Aufnahme,
 * [schattenZeichnen] davor, [glanzZeichnen] nach dem Inhalt. Alle Längen in px.
 */
class LiGlasKyant(private val dichte: Float) {

    /**
     * Werte einer Glasfläche in dp, ab Werk wie Kyants Katalog ([KLEIN], [GROSS_DUNKEL], [GROSS_HELL]).
     * [glanzAlpha] ist die Deckkraft der Glanzebene (Kyant Highlight.alpha), [glanzStaerke] die Farbe (Weiß 0,5).
     */
    data class Werte(
        val saettigung: Float = 1.5f,
        val unschaerfeDp: Float = 2f,
        val brechHoeheDp: Float = 12f,
        val brechWegDp: Float = 24f,
        val tiefe: Boolean = false,
        val glanzDp: Float = 0.5f,
        val glanzAlpha: Float = 1f,
        val glanzStaerke: Float = 0.5f,
        val glanzWinkel: Float = 45f,
        val glanzAbfall: Float = 1f,
        val schattenDp: Float = 24f,
        val schattenAlpha: Float = 0.1f,
    )

    private val linse by lazy { if (Build.VERSION.SDK_INT >= 33) RuntimeShader(BRECHUNG) else null }
    private val glanzShader by lazy { if (Build.VERSION.SDK_INT >= 33) RuntimeShader(GLANZ) else null }
    private val glanzPinsel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glanzEbene = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val schattenPinsel = Paint(Paint.ANTI_ALIAS_FLAG)
    private val schattenMaske = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

    private fun px(dp: Float) = dp * dichte

    /**
     * Rand, den die Aufnahme um die Fläche braucht (Kyant: Unschärfe hinter der Sättigung verlangt ihr Maß, die
     * Brechung zieht ihre Höhe davon ab).
     */
    fun polsterPx(w: Werte): Float {
        var polster = 0f
        val sat = w.saettigung != 1f
        if (w.unschaerfeDp > 0f && sat) polster = max(polster, px(w.unschaerfeDp))
        if (w.brechHoeheDp > 0f && w.brechWegDp > 0f && polster > 0f) polster = max(polster - px(w.brechHoeheDp), 0f)
        return polster
    }

    /** RenderEffect für die Aufnahme (Fläche [breite]×[hoehe] plus [polsterPx] je Seite), null unter Android 12. */
    fun effekt(breite: Float, hoehe: Float, ecke: Float, w: Werte): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        var e: RenderEffect? = null
        if (w.saettigung != 1f) {
            e = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(saettigungsMatrix(w.saettigung)))
        }
        if (w.unschaerfeDp > 0f) {
            val r = px(w.unschaerfeDp)
            e = if (e != null) RenderEffect.createBlurEffect(r, r, e, Shader.TileMode.CLAMP)
            else RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
        }
        if (Build.VERSION.SDK_INT >= 33 && w.brechHoeheDp > 0f && w.brechWegDp > 0f) {
            e = verketten(e, brechung(breite, hoehe, ecke, polsterPx(w), w))
        }
        return e
    }

    @RequiresApi(33)
    private fun brechung(breite: Float, hoehe: Float, ecke: Float, polster: Float, w: Werte): RenderEffect {
        val s = linse!!
        val r = min(ecke, min(breite, hoehe) / 2f)
        s.setFloatUniform("size", breite, hoehe)
        s.setFloatUniform("offset", -polster, -polster)
        s.setFloatUniform("cornerRadii", r, r, r, r)
        s.setFloatUniform("refractionHeight", px(w.brechHoeheDp))
        s.setFloatUniform("refractionAmount", -px(w.brechWegDp))
        s.setFloatUniform("depthEffect", if (w.tiefe) 1f else 0f)
        return RenderEffect.createRuntimeShaderEffect(s, "content")
    }

    /**
     * Kyants Schatten (24 dp, Versatz radius/6 nach unten, Schwarz 10 %), nur außerhalb der Fläche. Mit
     * [eigeneEbene] = false auf eine schon eigene, zwischengespeicherte Ebene (so ist es am günstigsten: einmal
     * aufnehmen, dann nur noch zeichnen).
     */
    fun schattenZeichnen(canvas: Canvas, umriss: Path, breite: Float, hoehe: Float, w: Werte, eigeneEbene: Boolean = true) {
        if (w.schattenDp <= 0f || w.schattenAlpha <= 0f) return
        val r = px(w.schattenDp)
        val dy = r / 6f
        schattenPinsel.color = android.graphics.Color.argb((w.schattenAlpha * 255).toInt(), 0, 0, 0)
        schattenPinsel.maskFilter = BlurMaskFilter(r, BlurMaskFilter.Blur.NORMAL)
        val n = if (eigeneEbene) canvas.saveLayer(-r * 2f, -r * 2f, breite + r * 2f, hoehe + r * 2f + dy, null) else canvas.save()
        canvas.translate(0f, dy)
        canvas.drawPath(umriss, schattenPinsel)
        canvas.translate(0f, -dy)
        canvas.drawPath(umriss, schattenMaske)
        canvas.restoreToCount(n)
    }

    /** Kyants Glanz (Highlight.Default): Rand 0,5 dp, weich 0,25 dp, Weiß 0,5 additiv, Licht unter 45°. */
    fun glanzZeichnen(canvas: Canvas, umriss: Path, breite: Float, hoehe: Float, ecke: Float, w: Werte) {
        if (w.glanzDp <= 0f || w.glanzAlpha <= 0f) return
        glanzEbene.alpha = (w.glanzAlpha * 255).toInt().coerceIn(0, 255)
        val n = canvas.saveLayer(-1f, -1f, breite + 1f, hoehe + 1f, glanzEbene)
        glanzLinieZeichnen(canvas, umriss, breite, hoehe, ecke, w)
        canvas.restoreToCount(n)
    }

    /**
     * Nur die Glanzlinie, an [umriss] beschnitten, ohne Ebene: der Aufrufer legt sie in eine eigene Ebene mit
     * additiver Mischung und Deckkraft [Werte.glanzAlpha] (zwischengespeichert, wie Kyants highlightLayer).
     */
    fun glanzLinieZeichnen(canvas: Canvas, umriss: Path, breite: Float, hoehe: Float, ecke: Float, w: Werte) {
        if (w.glanzDp <= 0f) return
        val breiteGlanz = px(w.glanzDp)
        glanzPinsel.strokeWidth = ceil(min(breiteGlanz, min(breite, hoehe) / 2f)) * 2f
        glanzPinsel.maskFilter = if (breiteGlanz / 2f > 0f) BlurMaskFilter(breiteGlanz / 2f, BlurMaskFilter.Blur.NORMAL) else null
        glanzPinsel.color = android.graphics.Color.argb((w.glanzStaerke * 255).toInt(), 255, 255, 255)
        if (Build.VERSION.SDK_INT >= 33) {
            val s = glanzShader!!
            val r = min(ecke, min(breite, hoehe) / 2f)
            s.setFloatUniform("size", breite, hoehe)
            s.setFloatUniform("cornerRadii", r, r, r, r)
            s.setColorUniform("color", android.graphics.Color.WHITE)
            s.setFloatUniform("angle", Math.toRadians(w.glanzWinkel.toDouble()).toFloat())
            s.setFloatUniform("falloff", w.glanzAbfall)
            glanzPinsel.shader = s
        }
        val n = canvas.save()
        canvas.clipPath(umriss)
        canvas.drawPath(umriss, glanzPinsel)
        canvas.restoreToCount(n)
    }

    companion object {
        /** Kyant-Katalog: Knöpfe (vibrancy, blur 2 dp, lens 12/24 dp). */
        @JvmField val KLEIN = Werte()

        /** Kyant-Katalog: große Flächen dunkel (DialogContent: blur 8 dp, lens 24/48 dp mit depthEffect). */
        @JvmField val GROSS_DUNKEL = Werte(unschaerfeDp = 8f, brechHoeheDp = 24f, brechWegDp = 48f, tiefe = true)

        /** Wie [GROSS_DUNKEL], hell mit blur 16 dp. */
        @JvmField val GROSS_HELL = GROSS_DUNKEL.copy(unschaerfeDp = 16f)

        /** Kyants colorControls(saturation): Luma-Gewichte 0,213/0,715/0,072. */
        fun saettigungsMatrix(s: Float): ColorMatrix {
            val i = 1f - s
            val r = 0.213f * i
            val g = 0.715f * i
            val b = 0.072f * i
            return ColorMatrix(
                floatArrayOf(
                    r + s, g, b, 0f, 0f,
                    r, g + s, b, 0f, 0f,
                    r, g, b + s, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun verketten(innen: RenderEffect?, aussen: RenderEffect): RenderEffect =
            if (innen != null) RenderEffect.createChainEffect(aussen, innen) else aussen

        // Copyright 2025 Kyant, Apache 2.0 – unverändert aus backdrop internal/Shaders.kt
        private const val SDF = """
float radiusAt(float2 coord, float4 radii) {
    if (coord.x >= 0.0) {
        if (coord.y <= 0.0) return radii.y;
        else return radii.z;
    } else {
        if (coord.y <= 0.0) return radii.x;
        else return radii.w;
    }
}

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        return sign(coord) * normalize(max(cornerCoord, 0.0));
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}"""

        private const val BRECHUNG = """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
$SDF

float circleMap(float x) {
    return 1.0 - sqrt(1.0 - x * x);
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = radiusAt(coord, cornerRadii);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return content.eval(coord);
    }
    sd = min(sd, 0.0);

    float d = circleMap(1.0 - -sd / refractionHeight) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = normalize(gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * normalize(centeredCoord));

    float2 refractedCoord = coord + d * grad;
    return content.eval(refractedCoord);
}"""

        private const val GLANZ = """
uniform float2 size;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float angle;
uniform float falloff;
$SDF

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(coord, cornerRadii);

    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float2 normal = float2(cos(angle), sin(angle));
    float d = dot(grad, normal);
    float intensity = pow(abs(d), falloff);
    return color * intensity;
}"""
    }
}
