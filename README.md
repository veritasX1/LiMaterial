# LiMaterial

Materialstufen für Unschärfe und Transparenz wie iOS 18 (ultraThin, thin, regular, thick, chrome), gemeinsam für die Li-Apps. Board-Karte: LiLaunch 54abdfce. Lizenz: GPLv3+.

Ein Element nennt nur seine Stufe. Alle Werte (Radius, Sättigung, Tönung hell und dunkel, Ersatzfläche) und die Regel für „keine Unschärfe“ stehen hier, an einer Stelle.

## Aufbau

- `kern/src`: nur Android-SDK und `androidx.annotation`, ohne Compose und ohne App-Teile.
  - `LiMaterial`: Stufen, `aufloesen(context)` → `Aussehen`, dazu `LiMaterial.Hintergrund` für die Vollbild-Unschärfe hinter Ordner und Menü.
  - `LiMaterialRegel`: Unschärfe möglich ja oder nein (`isCrossWindowBlurEnabled`: Energiesparen, Bedienungshilfe, Systemschalter), Beobachter, Messschalter `erzwingeErsatz`.
  - `LiMaterialEffekt`: `renderEffect` (Bewegtes dahinter), `fensterUnschaerfe` (Tastatur), `hinterFensterUnschaerfe` (Dialogfenster).
- `compose/src`: `Modifier.liMaterial(stufe, shape, hintergrund)`.

Das vorab unscharfe Hintergrundbild bleibt in LiLaunch (`LiWallpaper`, `BackdropPainter`), weil es den Launcher braucht.

## Einbinden

Als gemeinsamer Quellordner, ohne eigenes Gradle-Modul. LiLaunch nutzt AGP 9 mit eingebautem Kotlin, LiBoard AGP 8 mit dem Kotlin-Plugin, und ein gemeinsames Modul passt nicht zu beidem.

```groovy
android { sourceSets { main { java.srcDirs += ['../LiMaterial/kern/src', '../LiMaterial/compose/src'] } } }
```

LiBoard ohne Compose nimmt nur `kern/src`.

## Werte

Vorläufig gelten die LiLaunch-Farben vom 20.10.2026. Michelle misst die Zielwerte je Stufe an iOS 18 (Tabelle auf Karte 54abdfce), sie werden 1:1 in `LiMaterial.kt` eingetragen.
