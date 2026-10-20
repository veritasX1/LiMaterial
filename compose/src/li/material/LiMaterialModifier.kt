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

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext

/**
 * Fläche aus [stufe]: [hintergrund] zeichnet den unscharfen Ausschnitt (App-eigen, z. B. LiLaunchs
 * vorab unscharfes Bild), darüber die Schichten des Rezepts. Ohne Unschärfe oder ohne [hintergrund] nur die
 * Ersatzfläche. Folgt dem Systemschalter für Unschärfe, ohne dass der Aufrufer etwas tun muss.
 * Macht das System selbst unscharf (Fensterunschärfe), ist [hintergrund] leer (`{}`); die Helligkeit
 * des Rezepts wird dann als schwarze Schicht nachgebildet. [dunkel] für Apps mit eigenem Schalter.
 */
@Composable
fun Modifier.liMaterial(
    stufe: LiMaterial,
    shape: Shape = RectangleShape,
    hintergrund: (DrawScope.() -> Unit)? = null,
    dunkel: Boolean = isSystemInDarkTheme(),
): Modifier {
    val context = LocalContext.current
    var moeglich by remember { mutableStateOf(LiMaterialRegel.unschaerfeMoeglich(context)) }
    DisposableEffect(context) {
        val abmelden = LiMaterialRegel.beobachten(context) { moeglich = it }
        onDispose { abmelden() }
    }
    val aussehen = remember(stufe, dunkel, moeglich) { stufe.aufloesen(context, dunkel) }
    val mitHintergrund = aussehen.unschaerfe && hintergrund != null
    val ersatz = Color(aussehen.ersatz)
    val abdunkeln = Color.Black.copy(alpha = 1f - aussehen.rezept.helligkeit)
    val schichten = remember(aussehen) {
        aussehen.rezept.schichten.map { Color(it.farbe) to if (it.plus) BlendMode.Plus else BlendMode.SrcOver }
    }
    return clip(shape).drawBehind {
        if (mitHintergrund) {
            hintergrund?.invoke(this)
            if (abdunkeln.alpha > 0f) drawRect(abdunkeln)
            schichten.forEach { (farbe, modus) -> drawRect(farbe, blendMode = modus) }
        } else {
            drawRect(ersatz)
        }
    }
}
