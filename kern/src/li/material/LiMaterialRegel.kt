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
import android.os.Build
import android.view.WindowManager
import java.util.function.Consumer

/**
 * Die eine Stelle, die entscheidet, ob Unschärfe gezeichnet wird (LI-GESTALTUNG: schaltet das
 * System sie ab – Energiesparen, Bedienungshilfe, „Unschärfe auf Fensterebene zulassen“ aus –,
 * dann abgedunkelte, durchscheinende Fläche). `isCrossWindowBlurEnabled` deckt all das ab.
 */
object LiMaterialRegel {

    /** Nur zum Messen: Unschärfe abschalten, als hätte das System sie abgeschaltet. */
    @JvmStatic
    @Volatile
    var erzwingeErsatz = false

    @JvmStatic
    fun unschaerfeMoeglich(context: Context): Boolean {
        if (erzwingeErsatz || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled ?: false
    }

    /**
     * Meldet Änderungen (Energiesparen an/aus …). Rückgabe zum Abmelden; vor Android 12 tut sie
     * nichts, dort gibt es keine Unschärfe.
     */
    @JvmStatic
    fun beobachten(context: Context, aenderung: (Boolean) -> Unit): () -> Unit {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return {}
        val wm = context.getSystemService(WindowManager::class.java) ?: return {}
        val listener = Consumer<Boolean> { aenderung(it && !erzwingeErsatz) }
        wm.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
        return { wm.removeCrossWindowBlurEnabledListener(listener) }
    }
}
