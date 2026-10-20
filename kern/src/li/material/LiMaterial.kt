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

import android.content.Context
import android.content.res.Configuration
import android.util.TypedValue

/**
 * Materialstufen wie iOS 18 (ultraThin … chrome). Ein Element nennt nur seine Stufe, alle Werte
 * stehen hier (Karte 54abdfce). Wie gezeichnet wird, entscheidet die App: vorab unscharfes Bild
 * (LiLaunch), [LiMaterialEffekt.renderEffect] oder [LiMaterialEffekt.fensterUnschaerfe] (LiBoard).
 *
 * Werte vorläufig = heutige LiLaunch-Farben, damit der Umbau im Bildvergleich nichts verändert.
 * Michelles Messung an iOS 18 ersetzt sie 1:1 (Tabelle auf der Karte).
 */
enum class LiMaterial(
    /** Unschärferadius in dp (Sigma). */
    val radiusDp: Float,
    /** Sättigung des Hintergrunds unter der Fläche, 1 = unverändert. */
    val saettigung: Float,
    /** Tönung über dem unscharfen Hintergrund, hell / dunkel (ARGB). */
    val toenungHell: Int,
    val toenungDunkel: Int,
    /** Deckende oder durchscheinende Fläche, wenn keine Unschärfe möglich ist, hell / dunkel. */
    val ersatzHell: Int,
    val ersatzDunkel: Int,
) {
    /** Suchkapsel, geschlossene Ordnerplatte. Ersatz deckend wie iOS bei „Transparenz reduzieren“. */
    ULTRA_THIN(18f, 1f, 0x4DFFFFFF, 0x59000000, 0xFFEDEDF0.toInt(), 0xFF3C3C3E.toInt()),

    /** Dock, Kacheln in „Heute“ und App-Mediathek. */
    THIN(18f, 1f, 0x59FFFFFF, 0x803A3A3C.toInt(), 0xFFEDEDF0.toInt(), 0xFF3C3C3E.toInt()),

    /** Kontextmenüs, offene Ordnerplatte, gezogenes Symbol. */
    REGULAR(18f, 1f, 0xB3F0F0F0.toInt(), 0xB32C2C2E.toInt(), 0xFFF0F0F0.toInt(), 0xFF2C2C2E.toInt()),

    /** Blätter (Anpassen, Widget-Galerie). */
    THICK(18f, 1f, 0xD9F2F2F7.toInt(), 0xD91C1C1E.toInt(), 0xFFF2F2F7.toInt(), 0xFF1C1C1E.toInt()),

    /** Leisten in Vollbildseiten, Tastatur. */
    CHROME(18f, 1f, 0xE6F9F9F9.toInt(), 0xE6121212.toInt(), 0xFFF9F9F9.toInt(), 0xFF121212.toInt());

    /** Tönung für das aktuelle Erscheinungsbild, ohne Zuteilung (zum Zeichnen in onDraw). */
    fun toenung(context: Context): Int = if (istDunkel(context)) toenungDunkel else toenungHell

    /** Ersatzfläche für das aktuelle Erscheinungsbild, ohne Zuteilung. */
    fun ersatz(context: Context): Int = if (istDunkel(context)) ersatzDunkel else ersatzHell

    /** Werte für das aktuelle Erscheinungsbild und den Zustand der Systemunschärfe. */
    fun aufloesen(context: Context, dunkel: Boolean = istDunkel(context)): Aussehen {
        val unschaerfe = LiMaterialRegel.unschaerfeMoeglich(context)
        return Aussehen(
            stufe = this,
            unschaerfe = unschaerfe,
            radiusPx = dp(context, radiusDp),
            saettigung = saettigung,
            toenung = if (dunkel) toenungDunkel else toenungHell,
            ersatz = if (dunkel) ersatzDunkel else ersatzHell,
        )
    }

    /**
     * Ergebnis von [aufloesen]. Mit [unschaerfe] zeichnet die Fläche den unscharfen Hintergrund
     * plus [toenung], sonst nur [ersatz].
     */
    data class Aussehen(
        val stufe: LiMaterial,
        val unschaerfe: Boolean,
        val radiusPx: Float,
        val saettigung: Float,
        val toenung: Int,
        val ersatz: Int,
    ) {
        /** Die Farbe, die über (bzw. statt) dem Hintergrund liegt. */
        val flaeche: Int get() = if (unschaerfe) toenung else ersatz
    }

    /**
     * Unschärfe des ganzen Bildschirms hinter offenem Ordner, Menü, Seitenübersicht – bei iOS kein
     * Material, sondern Unschärfe plus Abdunkeln. Ohne Unschärfe stärker abgedunkelt (Michelle 0.2.45).
     */
    object Hintergrund {
        const val RADIUS_DP = 18f
        const val ABDUNKELN_HELL = 0.25f
        const val ABDUNKELN_DUNKEL = 0.4f
        const val ERSATZ_ABDUNKELN_HELL = 0.45f
        const val ERSATZ_ABDUNKELN_DUNKEL = 0.6f

        /** Deckkraft (0–1) der schwarzen Abdunklung. */
        fun abdunkeln(context: Context, dunkel: Boolean = istDunkel(context)): Float =
            if (LiMaterialRegel.unschaerfeMoeglich(context)) {
                if (dunkel) ABDUNKELN_DUNKEL else ABDUNKELN_HELL
            } else {
                if (dunkel) ERSATZ_ABDUNKELN_DUNKEL else ERSATZ_ABDUNKELN_HELL
            }
    }

    companion object {
        fun istDunkel(context: Context): Boolean =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES

        internal fun dp(context: Context, value: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics)
    }
}
