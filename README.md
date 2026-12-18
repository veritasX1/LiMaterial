<h1 align="center">LiMaterial</h1>

<p align="center">
  <b>Die gemeinsamen Bausteine der Li-Apps: Liquid-Glass-Oberfläche, Bewegung und Updater für Android.</b><br>
  Android-SDK und Jetpack Compose · ohne eigene Abhängigkeiten · GPL-3.0<br>
  <a href="https://lisoftware.de/">lisoftware.de</a>
</p>

<p align="center">
  <img src="docs/bilder/01-lilaunch-home.jpg" width="200" alt="LiLaunch: Dock und Ordner aus Glas über dem Hintergrund">
  <img src="docs/bilder/02-lichat-leisten.png" width="200" alt="LiChat: Leisten aus Glas über dem Gespräch">
  <img src="docs/bilder/03-licam-glasknoepfe.jpg" width="200" alt="LiCam: Glasknöpfe über dem Sucher">
</p>

## Wofür

LiMaterial sorgt dafür, dass Glas, Unschärfe und Bewegung in allen Li-Apps gleich aussehen und sich gleich anfühlen –
nach dem Vorbild von iOS 27 mit Liquid Glass. Ein Element nennt nur seine Materialstufe; alle Werte (Radius, Sättigung,
Tönung hell und dunkel, Ersatzfläche) und die Regel für „keine Unschärfe“ stehen hier, an einer Stelle.

Genutzt von [LiLaunch](https://github.com/veritasX1/LiLaunch), [LiChat](https://github.com/veritasX1/LiChat),
[LiCam](https://github.com/veritasX1/LiCam), [LiMap](https://github.com/veritasX1/LiMap),
[LiMail](https://github.com/veritasX1/LiMail) und [LiBoard](https://github.com/veritasX1/LiBoard).

- **Materialstufen** (ultraThin, thin, regular, thick, chrome, dazu Dock und Ordner) mit Unschärfe, Sättigung und Tönung je Erscheinungsbild.
- **Glaslinse** über Auswahlleisten wie in iOS: heben, anschwellen, zum Finger dehnen, mit Schwung einrasten, Licht.
- **Glas folgt dem Untergrund:** hell oder dunkel nach dem, was dahinter liegt; getöntes Glas.
- **Federn und Bewegungen** von Liquid Glass, für Compose und für klassische Views.
- **Rückfall ohne Unschärfe**, wenn Energiesparen, Bedienungshilfen oder der Systemschalter sie abschalten – deckend wie iOS bei „Transparenz reduzieren“.
- **Updates per Mitteilung** (`li.aktualisierung`) für Apps außerhalb eines App-Stores.

## Aufbau

- `kern/src`: nur Android-SDK und `androidx.annotation`, ohne Compose und ohne App-Teile.
  - `LiMaterial`: Stufen, `aufloesen(context)` → `Aussehen`, dazu `LiMaterial.Hintergrund` für die Vollbild-Unschärfe hinter Ordner und Menü.
  - `LiMaterialRegel`: Unschärfe möglich ja oder nein (`isCrossWindowBlurEnabled`: Energiesparen, Bedienungshilfe, Systemschalter), Beobachter, Messschalter `erzwingeErsatz`.
  - `LiMaterialEffekt`: `renderEffect` (Bewegtes dahinter), `fensterUnschaerfe` (Tastatur), `hinterFensterUnschaerfe` (Dialogfenster).
  - `LiBewegung`: Federn und Maße der Liquid-Glass-Bewegungen, `FederWert` und `GelFlex` für View-Apps.
  - `LiLinse`: Glaslinse über einer Auswahlleiste (Tableiste, Moduskapsel).
  - `LiGlasUntergrund`: Hell/Dunkel nach Untergrund, Farbmatrix der Fläche, Ränder, Ruhepille.
  - `LiGlasToenung`: getöntes Glas (Messraster, tetraedrisch interpoliert).
  - `li.aktualisierung.LiUpdate`: Updates per Mitteilung (siehe unten).
- `compose/src`: `Modifier.liMaterial(stufe, shape, hintergrund)`, `Modifier.liDruecken()` (Anschwellen und Licht unter dem Finger), `Feder.spec()`.

## Einbinden

Als gemeinsamer Quellordner neben der App, ohne eigenes Gradle-Modul – so passt er zu AGP 8 mit Kotlin-Plugin
ebenso wie zu AGP 9 mit eingebautem Kotlin.

```kotlin
android { sourceSets["main"].java.srcDirs("../LiMaterial/kern/src", "../LiMaterial/compose/src") }
```

Apps ohne Compose nehmen nur `kern/src`.

## Updates per Mitteilung

`kern/src/li/aktualisierung/LiUpdate.kt` holt Updates aus einem eigenen Download-Ordner, mit einem Tipp auf die
Mitteilung – ähnlich wie Signals APK-Fassung. Nur Android-SDK und `org.json`.

- **Server:** eine `version.json` neben der APK (`version`, `code`, `datei`, `sha256`, `groesse`, `neu`).
- **Prüfungen vor der Installation:** SHA-256, eigener Paketname, neuerer `versionCode`, gleiches Signaturzertifikat wie die installierte App.
- **Installation** über `PackageInstaller`, ab Android 12 ohne Rückfrage, sobald die App selbst die Installationsquelle ist.
- **Einbauen:**
  - Berechtigungen `REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION` und `POST_NOTIFICATIONS`.
  - Empfänger `li.aktualisierung.LiUpdateEmpfaenger` (exported=false).
  - Ein Hintergrunddienst ruft `LiUpdate.imHintergrund(...)` auf: höchstens alle 12 h, lädt im WLAN vor, meldet einmal je Version.
  - Die Activity ruft bei `LiUpdate.AKTION` `installierenAusMitteilung` auf.
  - Die Adresse kommt nur in den Release-Build (`buildConfigField`); eine F-Droid-Fassung lässt sie leer.

## Lizenz

GNU General Public License, Version 3 oder später ([LICENSE](LICENSE)).

Werte, Formeln und Messdaten aus Liquidum (MIT, © 2026 Mohammed AL-Samarraie) und liquid-glass-studio (MIT, © 2024 Charles Yin);
die Lichtbrechung folgt der Idee von Kyants AndroidLiquidGlass (Apache 2.0).
Wortlaut und Zuordnung in [NOTICE](NOTICE). Apps, die LiMaterial einbinden, nennen sie in ihren Lizenzangaben.

---

LiMaterial ist ein privates, nichtkommerzielles Projekt von LiSoftware und steht in keiner Verbindung zu Apple Inc. oder Google.
Genannte Namen gehören ihren Inhabern. Es werden keine Grafiken oder Schriften von Apple mitgeliefert.
Alle Bilder zeigen erfundene Beispieldaten.
