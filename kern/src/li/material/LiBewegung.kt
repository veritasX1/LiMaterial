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
 */

package li.material

import android.animation.ValueAnimator
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Bewegungen von Liquid Glass, gemeinsam für alle Li-Apps (LiLaunch 64408216, Olaf 23.10.: „die animationen ziehen
 * sich durch das ganze system“). Wie bei [LiMaterial] nennt ein Element nur, was es tut (z. B. [ANSCHWELLEN]); die
 * Werte stehen hier, an einer Stelle. Quelle: Michelles Bericht `~/Team/Michelle/licam-animationen.md` –
 * SwiftUI-Federvorgaben aus Apples Doku und die Liquidum-Messung der UIKit-Tableistenlinse iOS 26.5 (MIT). Längen in
 * pt = dp. Ohne Compose, damit auch View-Apps (LiLaunch, LiBoard) die Werte und [FederWert]/[GelFlex] nutzen.
 */
object LiBewegung {

    /**
     * Feder wie Apple: [antwort] in Sekunden (SwiftUI response/duration), [daempfung] = dampingRatio (1 − bounce).
     * Masse 1: Steifigkeit (2π/antwort)², wie Compose `spring(dampingRatio, stiffness)` sie erwartet.
     */
    data class Feder(val antwort: Float, val daempfung: Float) {
        val steifigkeit: Float get() = (2.0 * PI / antwort).let { (it * it).toFloat() }
        /** Dämpfungskonstante c = 2ζ√k (für eigene Rechnung). */
        val reibung: Float get() = (2.0 * daempfung * sqrt(steifigkeit.toDouble())).toFloat()
    }

    // SwiftUI-Vorgaben (Apple-Doku)
    /** `.smooth` / `Spring()`: Rahmen, Breiten, Seitenverhältnis. */
    val GLATT = Feder(0.5f, 1f)
    /** `.snappy`: knappe Morphs, Menü auf/zu. */
    val KNAPP = Feder(0.5f, 0.85f)
    /** `.bouncy`: spielerisch, Kachel → Regler. Über ≈ 0,4 bounce wirkt es laut Apple übertrieben. */
    val FEDERND = Feder(0.5f, 0.7f)
    /** `Animation.default` seit iOS 17 (`withAnimation {}`). */
    val STANDARD = Feder(0.55f, 1f)
    /** `.interactiveSpring()`: dem Finger folgen, wenn nicht 1:1. */
    val INTERAKTIV = Feder(0.15f, 0.86f)

    // Linse (Liquidum, UIKit-Tableiste iOS 26.5)
    /** Linse hebt sich: wird klar und [LINSE_WACHSTUM_DP] größer. */
    val LINSE_HEBEN = Feder(0.25f, 1f)
    /** Gehoben halten nach kurzem Tipp ([LINSE_HALTEN_MS]). */
    val LINSE_HALTEN = Feder(0.5f, 1f)
    /** Linse läuft dem ziehenden Finger nach ([LINSE_NACHLAUF_MS]). */
    val LINSE_NACHLAUF = Feder(0.2618f, 0.75f)
    /** Linse rastet ein (Tipp, Loslassen, Wurf – mit Wurfgeschwindigkeit starten). */
    val LINSE_EINRASTEN = Feder(0.405f, 0.85f)
    /** Fläche schwillt beim Drücken auf [SCHWELLEN_FAKTOR] an (≈ 8 % Überschwingen). */
    val ANSCHWELLEN = Feder(0.27f, 0.625f)
    /** … und beim Loslassen zurück (≈ 9 % Unterschwingen). */
    val ABSCHWELLEN = Feder(0.36f, 0.6f)
    /** Fläche dehnt sich flächentreu zum Finger. */
    val DEHNEN = Feder(0.314f, 1f)
    /** Gel-Flex federt zurück; [FLEX_GLAETTUNG] glättet die Ausgabe. */
    val FLEX = Feder(0.5f, 1f)
    val FLEX_GLAETTUNG = Feder(0.314f, 1.15f)
    /** Licht unter dem Finger: an (oben nach ≤ 0,18 s), aus, Ausbreitung auf Nachbarn. */
    val LICHT_AN = Feder(0.181f, 0.865f)
    val LICHT_AUS = Feder(0.499f, 1f)
    val LICHT_AUSBREITEN = Feder(0.53f, 0.96f)
    /** Glas hell ↔ dunkel je nach Untergrund; Ruhepille. */
    val HELL_DUNKEL = Feder(0.5f, 1f)
    val RUHEPILLE = Feder(0.24f, 1f)
    /** Schatten und Versatz. */
    val SCHATTEN = Feder(0.5f, 0.75f)

    const val SCHWELLEN_FAKTOR = 1.0355f
    const val LINSE_WACHSTUM_DP = 8f
    const val LINSE_VERGROESSERUNG = 1.16f
    const val LINSE_HUB_VERZUG_MS = 15L
    const val LINSE_HALTEN_MS = 220L
    const val LINSE_NACHLAUF_MS = 8L
    const val LINSE_EINRASTEN_VERZUG_MS = 24L
    /** Material blendet beim Heben mit 4-facher Geschwindigkeit ein. */
    const val LINSE_MATERIAL_TEMPO = 4f
    /** Dehnung zum Finger je dp Fingerweg, je dp außerhalb der Fläche; Drift = 1,075 · k · Länge. */
    const val DEHNEN_JE_DP = 2.77e-5f
    const val DEHNEN_AUSSEN_JE_DP = 8.2e-5f
    const val DEHNEN_DRIFT = 1.075f

    /** Licht unter dem Finger: weiße Scheibe, weichgezeichnet. */
    const val LICHT_SCHEIBE_DP = 93f
    const val LICHT_UNSCHAERFE_DP = 46.5f
    const val LICHT_ALPHA = 0.2845f
    /** Beim Ausblenden wächst das Licht auf das Vierfache. */
    const val LICHT_AUS_WACHSTUM = 4f

    /** Gel-Flex: Zustand m begrenzt, Breite × (1 + 0,6 m), Höhe höchstens 40 % flacher / 28 % bauchiger. */
    const val FLEX_GRENZE = 0.46f
    const val FLEX_BREITE = 0.6f
    const val FLEX_FLACHER = 0.40f
    const val FLEX_BAUCHIGER = 0.28f
    const val FLEX_DRIFT_DP = -14.8f
    const val FLEX_MITTELUNG_MS = 20L

    /**
     * Bewegung reduzieren: Android kennt nur „Animationen entfernen“ (Animator-Dauer 0). Dann kein Heben, Anschwellen,
     * Dehnen, Flex und Licht – Flächen gleiten nur, Morphs werden zu Überblendungen.
     */
    fun reduziert(): Boolean = !ValueAnimator.areAnimatorsEnabled()

    /**
     * Ein Wert an einer Feder, ohne Framework: [schritt] je Bild (für View-Apps; Compose nimmt `spring()`).
     * Rechnet die geschlossene Lösung der gedämpften Schwingung, daher bildratenunabhängig und stabil.
     */
    class FederWert(var feder: Feder, start: Float = 0f) {
        var wert = start
            private set
        var tempo = 0f
            private set
        var ziel = start

        fun setze(w: Float) {
            wert = w
            ziel = w
            tempo = 0f
        }

        /** Stoß: übernimmt z. B. die Fingergeschwindigkeit (Apple: „picks up right where the gesture ends“). */
        fun stoss(geschwindigkeit: Float) {
            tempo += geschwindigkeit
        }

        val ruht: Boolean get() = kotlin.math.abs(wert - ziel) < 1e-3f && kotlin.math.abs(tempo) < 1e-2f

        fun schritt(dtSek: Float): Float {
            if (dtSek <= 0f) return wert
            val w0 = sqrt(feder.steifigkeit.toDouble())
            val z = feder.daempfung.toDouble()
            val x0 = (wert - ziel).toDouble()
            val v0 = tempo.toDouble()
            val t = dtSek.toDouble()
            val x: Double
            val v: Double
            if (z < 1.0) {
                val wd = w0 * sqrt(1 - z * z)
                val a = x0
                val b = (v0 + z * w0 * x0) / wd
                val e = exp(-z * w0 * t)
                val c = kotlin.math.cos(wd * t)
                val s = kotlin.math.sin(wd * t)
                x = e * (a * c + b * s)
                v = e * ((-z * w0) * (a * c + b * s) + (-a * wd * s + b * wd * c))
            } else if (z == 1.0) {
                val b = v0 + w0 * x0
                val e = exp(-w0 * t)
                x = e * (x0 + b * t)
                v = e * (b - w0 * (x0 + b * t))
            } else {
                val r = w0 * sqrt(z * z - 1)
                val r1 = -z * w0 + r
                val r2 = -z * w0 - r
                val c2 = (r1 * x0 - v0) / (r1 - r2)
                val c1 = x0 - c2
                x = c1 * exp(r1 * t) + c2 * exp(r2 * t)
                v = c1 * r1 * exp(r1 * t) + c2 * r2 * exp(r2 * t)
            }
            wert = (ziel + x).toFloat()
            tempo = v.toFloat()
            if (ruht) setze(ziel)
            return wert
        }
    }

    /**
     * Gel-Flex (Apple: „gel-like flexibility … as it moves in tandem with your interaction“): Jede Änderung der
     * Geschwindigkeit stößt den Zustand m an; die Fläche dehnt sich in Bewegungsrichtung und wird flacher, beim
     * Abbremsen staucht sie sich und wölbt sich auf. [schritt] mit der aktuellen Geschwindigkeit (dp/s) je Bild.
     */
    class GelFlex(private val empfindlichkeit: Float = 1f / 400f) {
        // [empfindlichkeit]: Stoß auf m je dp/s Geschwindigkeitsänderung – noch nicht am iPhone geeicht
        private val m = FederWert(FLEX)
        private val glatt = FederWert(FLEX_GLAETTUNG)
        private var letztes = 0f
        private var gemittelt = 0f

        /** Zustand m in [−FLEX_GRENZE, FLEX_GRENZE]. */
        val wert: Float get() = glatt.wert

        fun schritt(dtSek: Float, geschwindigkeitDp: Float): Float {
            if (dtSek <= 0f) return wert
            // Geschwindigkeit über ≈ 20 ms glätten, die Änderung ist der Impuls
            val a = (dtSek * 1000f / FLEX_MITTELUNG_MS).coerceIn(0f, 1f)
            gemittelt += (geschwindigkeitDp - gemittelt) * a
            val aenderung = gemittelt - letztes
            letztes = gemittelt
            m.stoss(aenderung * empfindlichkeit)
            m.schritt(dtSek)
            if (kotlin.math.abs(m.wert) > FLEX_GRENZE) m.setze(m.wert.coerceIn(-FLEX_GRENZE, FLEX_GRENZE))
            glatt.ziel = m.wert
            return glatt.schritt(dtSek)
        }

        /** Breitenfaktor in Bewegungsrichtung. */
        val breite: Float get() = 1f + FLEX_BREITE * wert
        /** Höhenfaktor: flacher beim Beschleunigen, bauchiger beim Bremsen. */
        val hoehe: Float get() = (1f - wert).coerceIn(1f - FLEX_FLACHER, 1f + FLEX_BAUCHIGER)
        /** Versatz in Bewegungsrichtung (dp). */
        val drift: Float get() = FLEX_DRIFT_DP * wert

        fun ruhe() {
            m.setze(0f)
            glatt.setze(0f)
            letztes = 0f
            gemittelt = 0f
        }
    }
}
