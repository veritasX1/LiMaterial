/*
 * Copyright 2026, LiSoftware
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public
 * License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
 * version.
 */
package li.aktualisierung

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Updates with one tap on a notification, like Signal's own APK (LiChat 9f07ed48, Olaf 18.12.2026) – one building
 * block for every Li app that has its own downloads on lisoftware.de.
 *
 * The app's download folder ([quelle], e.g. `https://lisoftware.de/lichat/download/`) holds `version.json`:
 * `{"version":"1.0.7","code":9,"datei":"LiChat-1.0.7.apk","sha256":"…","groesse":123,"neu":["…"]}`.
 * Nothing but that file and the APK is fetched; no identifier, no device data goes out.
 *
 * Before installing: the APK's SHA-256 must be the one in version.json, its package the app's own, its version newer
 * and its signing certificate the installed one's – a changed server can't slip in another app.
 * Installed through [PackageInstaller]; from Android 12 without a further question once the app itself is the
 * installer of record (the very first update after an install from the browser still asks Android's question once).
 *
 * One tap is all there is to it (LiChat 04a000e4: „so einfach wie möglich“): over Wi-Fi a new version is fetched
 * beforehand and the notification says „<App> 1.0.x ist bereit“; otherwise it is fetched after the tap. A connection that breaks is
 * picked up where it was. It goes on while the app is left, and never installs while the app is [belegt].
 *
 * An app needs: `REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION` (else Android 12+ asks every time),
 * `POST_NOTIFICATIONS`, the receiver
 * `<receiver android:name="li.aktualisierung.LiUpdateEmpfaenger" android:exported="false" />`, [einrichten] once per process, and an
 * activity that calls [los] when it gets an intent with [AKTION] (the tap must open the app: Android does not let a notification start
 * the installer's question from the background), and again in onResume when [wartet]; it shows [zustand]. Its background service calls
 * [imHintergrund] now and then, its MY_PACKAGE_REPLACED receiver [nachAktualisierung].
 */
object LiUpdate {
    const val AKTION = "li.aktualisierung.INSTALLIEREN"
    /** Also the notifications' group: thrown together with others of the app, a tap would only open the app (LiChat 04a000e4). */
    private const val KANAL = "li-aktualisierung"
    private const val MITTEILUNG = 7301
    private const val MITTEILUNG_LAEDT = 7302
    private const val KANAL_LAEDT = "li-aktualisierung-laedt"
    private const val ABSTAND_MS = 6L * 3600 * 1000
    private const val VERSIONSDATEI = "version.json"
    private const val VORSCHAUDATEI = "vorschau.json"
    const val STABIL = "stabil"
    const val VORSCHAU = "vorschau"
    /** In the manifest of an app that has previews: <meta-data android:name="li.reife" android:value="stabil|vorschau"/>. Without it: stable. */
    private const val REIFE = "li.reife"
    internal const val NICHT_INSTALLIERT = "Das Update konnte nicht installiert werden. Bitte versuche es noch einmal."
    private const val NICHT_GELADEN = "Das Update konnte nicht geladen werden. Bitte versuche es noch einmal."

    class Stand(val version: String, val code: Long, val datei: String, val sha256: String, val groesse: Long, val neu: List<String>, val reife: String = STABIL)

    /** The parts of „1.0.75“, also of „1.0.75-test“. */
    private fun teile(version: String) = Regex("^\\d+(\\.\\d+)*").find(version)?.value.orEmpty().split('.').map { it.toIntOrNull() ?: 0 }
    /** Below 0: [a] is the older one. What is missing counts as 0. */
    fun vergleiche(a: String, b: String): Int {
        val x = teile(a); val y = teile(b)
        for (i in 0 until maxOf(x.size, y.size)) x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 }).let { if (it != 0) return it }
        return 0
    }
    /** What kind of update it is (LiChat 486923f5): „gross“, „funktion“, „korrektur“, or „gleich“. */
    fun art(von: String, auf: String): String {
        val x = teile(von); val y = teile(auf)
        return if (x.getOrElse(0) { 0 } != y.getOrElse(0) { 0 }) "gross" else if (x.getOrElse(1) { 0 } != y.getOrElse(1) { 0 }) "funktion" else if (vergleiche(von, auf) != 0) "korrektur" else "gleich"
    }
    /** The same for the person: „Funktionsupdate · Vorschau“, „Fertige Version“. */
    fun artWorte(von: String, stand: Stand): String {
        val vorschau = stand.reife == VORSCHAU
        return when (art(von, stand.version)) {
            "gross" -> "Großes Update"; "funktion" -> "Funktionsupdate"; "korrektur" -> "Korrekturupdate"
            else -> return if (vorschau) "Neue Vorschau" else "Fertige Version"
        } + if (vorschau) " · Vorschau" else ""
    }
    /** Which of the two is offered to who has [version] with [code]. Never a lower version: a correction for everybody may be built after a preview
     *  of the next one. [vorschau] is only given when previews are wanted. */
    fun auswahl(version: String, code: Long, stabil: Stand?, vorschau: Stand?): Stand? =
        listOfNotNull(stabil?.takeIf { it.reife == STABIL }, vorschau?.takeIf { it.reife == VORSCHAU })
            .filter { it.code > code && vergleiche(it.version, version) >= 0 }.maxWithOrNull { a, b -> vergleiche(a.version, b.version).let { if (it != 0) it else a.code.compareTo(b.code) } }

    enum class Phase { RUHE, LAEDT, KEIN_NETZ, SERVER_WEG, APP_BELEGT, INSTALLIERT }

    /** What the screen shows. [stand]: the newer version, if one is known; [bereit]: it is fetched already. */
    data class Zustand(val stand: Stand? = null, val bereit: Boolean = false, val phase: Phase = Phase.RUHE, val geladen: Long = 0, val gesamt: Long = 0, val fehler: String? = null)

    @Volatile var zustand = Zustand()
        private set
    /** Told on any thread, whenever [zustand] has changed. */
    @Volatile var beobachter: (Zustand) -> Unit = {}
    private fun setze(wie: (Zustand) -> Zustand) { synchronized(sperre) { zustand = wie(zustand) }; beobachter(zustand); laedtMitteilung() }

    private class App(val context: Context, val quelle: String, val name: String, val symbol: Int, val oeffnen: Intent, val sichtbar: () -> Boolean,
                      val belegt: () -> Boolean, val vorher: () -> Unit, val vorschau: () -> Boolean)
    @Volatile private var app: App? = null

    /** Once per process. [oeffnen]: the app's activity; [sichtbar]: it is on the screen; [belegt]: a call, a recording, something being
     *  sent – then nothing is installed; [vorher]: right before installing, to keep the place one was at;
     *  [vorschau]: previews are wanted (their own file, vorschau.json). */
    fun einrichten(context: Context, quelle: String, name: String, symbol: Int, oeffnen: Intent, sichtbar: () -> Boolean, belegt: () -> Boolean, vorher: () -> Unit = {}, vorschau: () -> Boolean = { false }) {
        app = App(context.applicationContext, quelle, name, symbol, oeffnen, sichtbar, belegt, vorher, vorschau)
        nachgesehen = false; gewecktVon = null; wecker.drainPermits()
    }

    /** How long to wait after each break before the next try; a byte more, or the network coming back, begins anew. [laden]: over after
     *  the last – but only with a network, without one it just waits (in a train or a cellar). */
    var pausen = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000, 30_000, 60_000, 60_000, 60_000, 120_000, 120_000)

    private fun prefs(context: Context) = context.getSharedPreferences("li-aktualisierung", Context.MODE_PRIVATE)
    private fun ordner(context: Context) = File(context.cacheDir, "aktualisierung").apply { mkdirs() }

    fun installiert(context: Context): Long = paket(context).let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong() }

    @Suppress("DEPRECATION")
    private fun paket(context: Context): PackageInfo = context.packageManager.getPackageInfo(context.packageName,
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)

    /** The newest version on the server that fits, or null when there is none. Network: call off the main thread. [vorschau]: previews too – when that
     *  file is missing or broken, there is just none. */
    fun pruefen(context: Context, quelle: String, vorschau: Boolean = false): Stand? {
        val fuerAlle = lies(quelle, VERSIONSDATEI)
        val frueher = if (vorschau) runCatching { lies(quelle, VORSCHAUDATEI) }.getOrNull()?.takeIf { it.datei.endsWith("-vorschau.apk") } else null
        return auswahl(paket(context).versionName.orEmpty(), installiert(context), fuerAlle, frueher)
    }

    private fun lies(quelle: String, datei: String): Stand {
        val json = JSONObject(String(holen(URL(URL(quelle), datei), 64 * 1024)))
        val stand = Stand(json.getString("version"), json.getLong("code"), json.getString("datei"), json.getString("sha256").lowercase(),
            json.optLong("groesse"), json.optJSONArray("neu")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(), if (json.has("reife")) json.getString("reife") else STABIL)
        require(Regex("[A-Za-z0-9._-]+\\.apk").matches(stand.datei)) { "Ungültiger Dateiname" }
        return stand
    }

    /** Why it did not work, in words for the person – never a path or a technical message. */
    class Fehler(text: String, grund: Throwable? = null) : Exception(text, grund)

    /** A download under way: whoever asks for the same meanwhile waits for it and sees how far it is. */
    private class Lauf(val sha256: String) {
        val fertig = CountDownLatch(1)
        val hoerer = CopyOnWriteArrayList<(Weit) -> Unit>()
        @Volatile var ergebnis: Result<File>? = null
    }
    /** [wartet]: it does not go on at the moment, and will by itself; [server]: that is the server's fault, not the network's. */
    class Weit(val geladen: Long, val gesamt: Long, val wartet: Boolean, val server: Boolean = false)
    /** The server is there and says no. */
    private class Antwort(code: Int) : IOException("Server antwortet $code")
    private class NurWlan : IOException("kein WLAN mehr")
    /** The switch for previews was turned off while one was being fetched. */
    private class Abgeschaltet : RuntimeException("Vorschau ausgeschaltet")
    private fun nochGewollt(a: App, stand: Stand) { if (stand.reife == VORSCHAU && !a.vorschau()) throw Abgeschaltet() }

    /** The network in use, if it really leads to the internet. */
    private fun netz(context: Context): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return cm.activeNetwork?.takeIf { fuehrtHinaus(cm.getNetworkCapabilities(it)) }
    }
    private fun fuehrtHinaus(was: NetworkCapabilities?) = was != null && was.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && was.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    /** Waits between two tries, and no longer than until the network is back. */
    private class Geduld(val context: Context, val hoechstens: Int) {
        private var versuch = 0          // for the length of the pause
        private var mitNetz = 0          // for giving up
        fun vonVorn() { versuch = 0; mitNetz = 0 }

        /** false: enough. [sagen]: whether it is the server's fault. */
        fun warte(warum: Exception, sagen: (Boolean) -> Unit): Boolean {
            val jetzt = netz(context)
            // fetched beforehand (little patience) nobody waits for it: the next look goes on
            if (jetzt != null || hoechstens < pausen.size) { if (mitNetz >= minOf(hoechstens, pausen.size)) return false; mitNetz++ }
            sagen(warum is Antwort || jetzt != null && warum is java.net.ConnectException)
            if (schlafe(context, pausen[minOf(versuch++, pausen.size - 1)], jetzt)) vonVorn()
            return true
        }
    }

    /** true: a network came meanwhile, or another one than [vorher]. */
    private fun schlafe(context: Context, ms: Long, vorher: Network?, da: Semaphore = Semaphore(0), kommt: (Network) -> Unit = {}): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val ruf = object : ConnectivityManager.NetworkCallback() {
            @Volatile private var bisher = vorher
            override fun onLost(network: Network) { bisher = null }
            override fun onCapabilitiesChanged(network: Network, was: NetworkCapabilities) {
                if (!fuehrtHinaus(was)) bisher = null else if (network != bisher) { bisher = network; kommt(network); da.release() }
            }
        }
        val hoert = runCatching { cm!!.registerDefaultNetworkCallback(ruf) }.isSuccess
        try { return da.tryAcquire(ms, TimeUnit.MILLISECONDS) } finally { if (hoert) runCatching { cm!!.unregisterNetworkCallback(ruf) } }
    }

    private val sperre = Any()
    private var lauf: Lauf? = null

    /**
     * The APK of [stand], fetched once into the app's cache and checked (SHA-256, package, version, certificate).
     * Only one download at a time (LiChat 6a849621: a second tap broke the first one); after a break it goes on where it
     * was, also in a later call. [geduld]: how many of [pausen] it waits. [nurWlan]: never over a metered network, also not when the
     * Wi-Fi goes away in the middle. Off the main thread; throws [Fehler].
     */
    fun laden(context: Context, quelle: String, stand: Stand, geduld: Int = Int.MAX_VALUE, nurWlan: Boolean = false, fortschritt: (Weit) -> Unit = {}): File {
        while (true) {
            var meiner = false
            val jetzt = synchronized(sperre) { lauf ?: Lauf(stand.sha256).also { lauf = it; meiner = true } }
            jetzt.hoerer.add(fortschritt)
            if (meiner) {
                jetzt.ergebnis = runCatching { holeUndPruefe(context, quelle, stand, geduld, nurWlan) { wie -> jetzt.hoerer.forEach { it(wie) } } }
                synchronized(sperre) { lauf = null }
                jetzt.fertig.countDown()
            } else jetzt.fertig.await()
            // else an older version was under way, or somebody with less patience
            if (jetzt.sha256 == stand.sha256 && (meiner || jetzt.ergebnis!!.isSuccess)) return jetzt.ergebnis!!.getOrThrow()
        }
    }

    private fun geladen(context: Context, stand: Stand) = File(ordner(context), stand.datei).takeIf { it.exists() && runCatching { pruefeDatei(context, it, stand) }.isSuccess }

    private fun holeUndPruefe(context: Context, quelle: String, stand: Stand, geduld: Int, nurWlan: Boolean, fortschritt: (Weit) -> Unit): File {
        geladen(context, stand)?.let { return it }
        val ziel = File(ordner(context), stand.datei)
        val teil = File(ordner(context), stand.sha256 + ".teil")
        ordner(context).listFiles()?.forEach { if (it != teil) it.delete() }      // older downloads go
        var vonVorn = teil.length() == 0L
        while (true) {
            holeGanz(context, URL(URL(quelle), stand.datei), teil, stand.groesse, geduld, nurWlan, fortschritt)
            ziel.delete()
            if (!teil.renameTo(ziel)) throw Fehler(NICHT_GELADEN)
            val warum = runCatching { pruefeDatei(context, ziel, stand) }.exceptionOrNull() ?: return ziel
            ziel.delete()
            // put together out of two pieces: once more in one
            if (vonVorn) throw Fehler("Das Update ist beschädigt angekommen. Es wurde nichts verändert.", warum)
            vonVorn = true
        }
    }

    private fun holeGanz(context: Context, url: URL, teil: File, groesse: Long, geduld: Int, nurWlan: Boolean, fortschritt: (Weit) -> Unit) {
        val warten = Geduld(context, geduld)
        while (true) {
            val vorher = teil.length()
            try { if (nurWlan && !unbegrenztesNetz(context)) throw NurWlan(); hole(url, teil, groesse, fortschritt); return } catch (e: IOException) {
                val da = teil.length()
                if (groesse > 0 && teil.parentFile!!.usableSpace < groesse - da + 1_000_000) throw Fehler("Für das Update ist nicht genug Speicher frei.", e)
                if (da > vorher) warten.vonVorn()
                if (e is NurWlan || !warten.warte(e) { fortschritt(Weit(da, groesse, true, it)) }) throw Fehler(NICHT_GELADEN, e)
            }
        }
    }

    private fun hole(url: URL, teil: File, groesse: Long, fortschritt: (Weit) -> Unit) {
        var da = teil.length()
        if (groesse in 1 until da) { teil.delete(); da = 0 }
        if (groesse > 0 && da == groesse) return
        val verbindung = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 20_000; setRequestProperty("User-Agent", "LiUpdate")
            setRequestProperty("Accept-Encoding", "identity")
            if (da > 0) setRequestProperty("Range", "bytes=$da-")
        }
        try {
            val antwort = verbindung.responseCode
            val weiter = antwort == 206 && verbindung.getHeaderField("Content-Range")?.startsWith("bytes $da-") == true
            if (antwort != 200 && !weiter) {
                if (antwort == 416 || antwort == 206) teil.delete()          // what is there does not fit; a 503 says nothing about it
                throw Antwort(antwort)
            }
            if (!weiter) da = 0
            val gesamt = groesse.takeIf { it > 0 } ?: verbindung.contentLengthLong.let { if (it > 0) it + da else 0 }
            verbindung.inputStream.use { ein -> java.io.FileOutputStream(teil, weiter).use { aus ->
                val puffer = ByteArray(64 * 1024)
                while (true) {
                    val n = ein.read(puffer); if (n < 0) break
                    aus.write(puffer, 0, n); da += n
                    if (gesamt in 1 until da) { teil.delete(); throw IOException("mehr als $gesamt Byte") }
                    fortschritt(Weit(da, gesamt, false))
                }
            } }
            if (gesamt > 0 && da != gesamt) throw IOException("$da von $gesamt Byte")
        } finally { verbindung.disconnect() }
    }

    private fun pruefeDatei(context: Context, apk: File, stand: Stand) {
        val summe = MessageDigest.getInstance("SHA-256").let { md ->
            apk.inputStream().use { ein -> val p = ByteArray(64 * 1024); while (true) { val n = ein.read(p); if (n < 0) break; md.update(p, 0, n) } }
            md.digest().joinToString("") { "%02x".format(it) }
        }
        check(summe == stand.sha256) { "Prüfsumme stimmt nicht" }
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val archiv = pm.getPackageArchiveInfo(apk.path,
            PackageManager.GET_META_DATA or if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
            ?: error("Keine gültige App")
        check(archiv.packageName == context.packageName) { "Falsche App" }
        // version.json is not signed, the APK is: what it says about itself counts
        check((archiv.applicationInfo?.metaData?.getString(REIFE) ?: STABIL) == stand.reife) { "Anderer Reifegrad" }
        val code = if (Build.VERSION.SDK_INT >= 28) archiv.longVersionCode else @Suppress("DEPRECATION") archiv.versionCode.toLong()
        check(code > installiert(context)) { "Nicht neuer als die installierte Fassung" }
        val neu = zertifikate(archiv); val alt = zertifikate(paket(context))
        check(neu.isNotEmpty() && neu == alt) { "Anderes Signaturzertifikat" }
    }

    @Suppress("DEPRECATION")
    private fun zertifikate(info: PackageInfo): Set<String> {
        val roh = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.let { s -> if (s.hasMultipleSigners()) s.apkContentsSigners else s.signingCertificateHistory }
                  else info.signatures
        return roh.orEmpty().map { sig -> MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    /** May the app install at all („Unbekannte Apps installieren“ for it)? Android 8+ asks once per app. */
    fun darfInstallieren(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /**
     * The system page where the user allows it (Michelle 18.12.: after „Dieser Quelle vertrauen“ the session did not go
     * on by itself). The app opens it first, remembers that an update waits and calls [installierenAusMitteilung] again
     * in onResume once [darfInstallieren] – see [wartet].
     */
    fun erlaubnisOeffnen(context: Context) {
        prefs(context).edit().putBoolean("wartet", true).apply()
        context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            android.net.Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** An update waited for the permission and it is given now: true once (then forgotten). */
    fun wartet(context: Context): Boolean {
        val p = prefs(context)
        if (!p.getBoolean("wartet", false) || !darfInstallieren(context)) return false
        p.edit().putBoolean("wartet", false).apply()
        return true
    }

    /**
     * After the app was replaced (MY_PACKAGE_REPLACED, e.g. from a boot receiver): when this was our own update,
     * „<App> wurde aktualisiert“ – a tap opens it again (Michelle 18.12.: one landed on the home screen).
     */
    fun nachAktualisierung(context: Context, appName: String, symbol: Int, oeffnen: Intent) {
        val p = prefs(context)
        val ziel = p.getLong("installiert_ziel", 0)
        if (ziel == 0L || installiert(context) < ziel) return
        p.edit().remove("installiert_ziel").apply()
        ordner(context).deleteRecursively()
        kanal(context)
        val version = paket(context).versionName ?: ""
        val tippen = PendingIntent.getActivity(context, MITTEILUNG, Intent(oeffnen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val mitteilung = Notification.Builder(context, KANAL).setGroup(KANAL).setSmallIcon(symbol).setContentTitle("$appName wurde aktualisiert")
            .setContentText("Version $version. Tippen zum Öffnen.").setContentIntent(tippen).setAutoCancel(true).build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(MITTEILUNG, mitteilung) }
    }

    /** Hands [apk] to Android's installer; the result comes to [LiUpdateEmpfaenger]. Call from the visible app. */
    fun installieren(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val werte = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(werte)
        installer.openSession(id).use { sitzung ->
            sitzung.openWrite("update.apk", 0, apk.length()).use { aus -> apk.inputStream().use { it.copyTo(aus) }; sitzung.fsync(aus) }
            val zurueck = Intent(context, LiUpdateEmpfaenger::class.java).setAction(LiUpdateEmpfaenger.STATUS)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            sitzung.commit(PendingIntent.getBroadcast(context, id, zurueck, flags).intentSender)
        }
    }

    /** Looks on the server and says in [zustand] what there is. Off the main thread; throws [Fehler]. null: nothing newer. */
    fun suchen(): Stand? {
        val a = app ?: return null
        val stand = try { pruefen(a.context, a.quelle, a.vorschau()) } catch (e: Exception) { throw Fehler("Der Server für Updates ist nicht erreichbar.", e) }
        if (stand?.reife == VORSCHAU && !a.vorschau()) return null          // switched off while it was asking
        val da = stand?.let { geladen(a.context, it) } != null
        setze { if (it.phase == Phase.RUHE) it.copy(stand = stand, bereit = da, fehler = null) else it }
        return stand
    }

    private val laeuft = AtomicBoolean()
    /** When this process looked last; -1: not yet. */
    private var gesucht = -1L
    @Volatile private var neuSuchen = false
    /** The network when [imHintergrund] looked last. */
    @Volatile private var netzDabei: Network? = null
    @Volatile private var nachgesehen = false          // [netzDabei] is from the look right before this wait
    @Volatile private var gewecktVon: Network? = null
    private val wecker = Semaphore(0)

    /** The one tap: fetched if need be, checked, installed – all by itself, seen in [zustand]. Another tap meanwhile does nothing. */
    fun los() {
        val a = app ?: return
        if (!laeuft.compareAndSet(false, true)) return
        val nm = a.context.getSystemService(NotificationManager::class.java)
        nm?.cancel(MITTEILUNG)
        setze { it.copy(phase = Phase.LAEDT, fehler = null, geladen = 0, gesamt = it.stand?.groesse ?: 0) }
        Thread({
            var vorschau = false
            try {
                val warten = Geduld(a.context, Int.MAX_VALUE)
                var stand: Stand?
                while (true) try { stand = pruefen(a.context, a.quelle, a.vorschau()); break } catch (e: Exception) {
                    // the version known from before will do
                    stand = zustand.stand?.takeIf { geladen(a.context, it) != null }
                    if (stand != null) break
                    if (!warten.warte(e) { server -> setze { it.copy(phase = if (server) Phase.SERVER_WEG else Phase.KEIN_NETZ) } }) throw Fehler(NICHT_GELADEN, e)
                }
                if (stand == null) { setze { Zustand() }; return@Thread }
                vorschau = stand.reife == VORSCHAU; nochGewollt(a, stand)
                setze { it.copy(stand = stand, phase = Phase.LAEDT, gesamt = stand.groesse) }
                var zuletzt = -1L
                val apk = laden(a.context, a.quelle, stand) { weit ->
                    nochGewollt(a, stand)
                    val prozent = if (weit.gesamt > 0) weit.geladen * 200 / weit.gesamt else weit.geladen / 100_000
                    if (weit.wartet || prozent != zuletzt || zustand.phase != Phase.LAEDT) {
                        zuletzt = prozent
                        setze { it.copy(phase = if (!weit.wartet) Phase.LAEDT else if (weit.server) Phase.SERVER_WEG else Phase.KEIN_NETZ, geladen = weit.geladen, gesamt = weit.gesamt) }
                    }
                }
                nochGewollt(a, stand)
                setze { it.copy(bereit = true) }
                if (!darfInstallieren(a.context)) {
                    setze { it.copy(phase = Phase.RUHE) }
                    if (a.sichtbar()) erlaubnisOeffnen(a.context) else melden(stand, true)
                    return@Thread
                }
                while (a.belegt()) { if (zustand.phase != Phase.APP_BELEGT) setze { it.copy(phase = Phase.APP_BELEGT) }; Thread.sleep(500) }
                nochGewollt(a, stand)
                setze { it.copy(phase = Phase.INSTALLIERT) }
                runCatching { a.vorher() }
                prefs(a.context).edit().putLong("installiert_ziel", stand.code).commit()          // the process may end any moment
                try { installieren(a.context, apk) } catch (e: Exception) { throw Fehler(NICHT_INSTALLIERT, e) }
            } catch (e: Exception) {
                if (vorschau && !a.vorschau()) { vergissVorschau(a); return@Thread }          // called off, nothing failed
                android.util.Log.w("LiUpdate", "Gescheitert: ${e.cause ?: e}")
                gescheitert(if (e is Fehler) e.message!! else NICHT_INSTALLIERT)
            } finally { laeuft.set(false) }
        }, "LiUpdate").start()
    }

    /** The switch for previews was turned. Off: whatever was offered or fetched of one is gone at once. The next [imHintergrund] looks again, and so does
     *  [suchen]; what is being fetched
     *  is called off. Off the main thread. */
    fun umgeschaltet() {
        val a = app ?: return
        neuSuchen = true
        if (!a.vorschau()) vergissVorschau(a)
    }

    private fun vergissVorschau(a: App) {
        val stand = zustand.stand?.takeIf { it.reife == VORSCHAU }
        ordner(a.context).listFiles { f -> f.name.endsWith("-vorschau.apk") || f.name == "${stand?.sha256}.teil" }?.forEach { it.delete() }
        if (stand == null) return
        a.context.getSystemService(NotificationManager::class.java)?.cancel(MITTEILUNG)
        setze { if (it.phase == Phase.INSTALLIERT) it else Zustand() }
    }

    fun fehlerGesehen() = setze { it.copy(fehler = null) }

    internal fun gescheitert(text: String) {
        val a = app ?: return
        setze { it.copy(phase = Phase.RUHE, fehler = text) }
        if (!a.sichtbar()) mitteilung(a, "Update nicht installiert", text + " Tippen für einen neuen Versuch.")
    }

    /** The installer's answers that are not a failure: its question is open, or it was called off. */
    internal fun wiederRuhe() = setze { it.copy(phase = Phase.RUHE) }

    /** The installer has a question. On the screen at once, else behind a notification: Android starts no activity from the background. */
    internal fun frage(context: Context, frage: Intent) {
        wiederRuhe()
        val a = app
        if (a == null || a.sichtbar()) { runCatching { context.startActivity(frage.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }; return }
        zustand.stand?.let { melden(it, true) }
    }

    /**
     * From the app's background (a service, every hour is fine, with [warten] in between): when it starts and every 6 h a look at version.json; something newer →
     * fetched at once over Wi-Fi, so the tap installs at once. Says so once per version; quietly again when it is ready after all, and
     * after a restart of the phone, which takes notifications away.
     */
    fun imHintergrund() {
        val a = app ?: return
        if (laeuft.get()) return
        netzDabei = netz(a.context); nachgesehen = true
        val p = prefs(a.context)
        val jetzt = android.os.SystemClock.elapsedRealtime()
        val neuGestartet = gesucht < 0
        if (neuGestartet || neuSuchen || jetzt - gesucht >= ABSTAND_MS) {
            neuSuchen = false          // before: turned while it asks, it looks once more
            runCatching { suchen() }.onFailure { neuSuchen = true; android.util.Log.w("LiUpdate", "Suche: ${it.cause}"); return }
            gesucht = jetzt
        }
        val stand = zustand.stand ?: return
        val bereit = zustand.bereit || unbegrenztesNetz(a.context) && runCatching { laden(a.context, a.quelle, stand, 2, nurWlan = true) { nochGewollt(a, stand) } }.isSuccess
        if (bereit && !zustand.bereit) setze { it.copy(bereit = true) }
        if (laeuft.get()) return
        if (stand.reife == VORSCHAU && !a.vorschau()) return vergissVorschau(a)
        // said per kind: a stable version may have the lower number of a build
        val gemeldet = if (stand.reife == VORSCHAU) "gemeldet_vorschau" else "gemeldet"; val gemeldetBereit = if (stand.reife == VORSCHAU) "gemeldet_vorschau_bereit" else "gemeldet_bereit"
        if (bereit && (p.getLong(gemeldetBereit, 0) < stand.code || neuGestartet)) {
            melden(stand, true, still = p.getLong(gemeldet, 0) >= stand.code)
            p.edit().putLong(gemeldet, stand.code).putLong(gemeldetBereit, stand.code).apply()
        } else if (!bereit && p.getLong(gemeldet, 0) < stand.code && !unbegrenztesNetz(a.context)) {
            melden(stand, false)
            p.edit().putLong(gemeldet, stand.code).apply()
        }
    }

    /** Between two [imHintergrund]: [ms], or until there is a network again or another one – what failed without it goes on at once
     *  (looked only an hour later). Not [aufNetz]: updates are off, no network matters. Or until [weiter]. */
    fun warten(ms: Long, aufNetz: Boolean = true) {
        val a = app ?: return Thread.sleep(ms)
        if (!aufNetz) { wecker.tryAcquire(ms, TimeUnit.MILLISECONDS); wecker.drainPermits(); return }
        // The same network ends it only once, unless it was gone in between (LiChat 3b320b05). Nothing was looked for (an update is under way): the one
        // there is now counts. And Android may say there is none, to an app that may not use it just now, and still tell the callback about it.
        val vorher = (if (nachgesehen) netzDabei else netz(a.context)) ?: gewecktVon
        nachgesehen = false
        schlafe(a.context, ms, vorher, wecker) { gewecktVon = it }
        wecker.drainPermits()
    }

    /** Ends [warten] now: the switch was turned on. */
    fun weiter() = wecker.release()

    private fun unbegrenztesNetz(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    private fun kanal(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(KANAL, "Updates", NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(false) })
        nm.createNotificationChannel(NotificationChannel(KANAL_LAEDT, "Update wird geladen", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    }

    private fun tippen(a: App, los: Boolean) = PendingIntent.getActivity(a.context, if (los) MITTEILUNG else MITTEILUNG_LAEDT, Intent(a.oeffnen).apply { if (los) action = AKTION }
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun mitteilung(a: App, titel: String, text: String, lang: String = text, still: Boolean = false) {
        kanal(a.context)
        val m = Notification.Builder(a.context, if (still) KANAL_LAEDT else KANAL).setGroup(KANAL).setSmallIcon(a.symbol).setContentTitle(titel).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(lang)).setContentIntent(tippen(a, true)).setAutoCancel(true).build()
        runCatching { a.context.getSystemService(NotificationManager::class.java)?.notify(MITTEILUNG, m) }
    }

    /** „LiChat 1.0.x ist bereit“ – a tap installs it; not [bereit]: a tap fetches it first, and it says how much that is. */
    fun melden(stand: Stand, bereit: Boolean, still: Boolean = false) {
        val a = app ?: return
        val text = if (bereit) "Tippen zum Installieren." else "Tippen zum Laden und Installieren${if (stand.groesse > 0) " (${mb(stand.groesse)})" else ""}."
        mitteilung(a, "${a.name} ${stand.version}${if (stand.reife == VORSCHAU) " Vorschau" else ""} ist ${if (bereit) "bereit" else "da"}", text, (listOf(text) + stand.neu.map { "• $it" }).joinToString("\n"), still)
    }

    fun mb(byte: Long) = "${(byte + 500_000) / 1_000_000} MB"

    private var gezeigt = -1
    /** While it loads and the app is not on the screen. */
    private fun laedtMitteilung() {
        val a = app ?: return
        val z = zustand
        val nm = a.context.getSystemService(NotificationManager::class.java) ?: return
        val zeigen = z.phase != Phase.RUHE && z.phase != Phase.INSTALLIERT && !a.sichtbar()
        val prozent = if (!zeigen) -1 else z.phase.ordinal * 1000 + if (z.gesamt > 0) (z.geladen * 50 / z.gesamt).toInt() * 2 else 0
        synchronized(sperre) { if (prozent == gezeigt) return; gezeigt = prozent }
        if (!zeigen) { nm.cancel(MITTEILUNG_LAEDT); return }
        kanal(a.context)
        val m = Notification.Builder(a.context, KANAL_LAEDT).setGroup(KANAL).setSmallIcon(a.symbol).setContentTitle(worte(z)).setProgress(100, prozent % 1000, z.gesamt <= 0)
            .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(tippen(a, false)).build()
        runCatching { nm.notify(MITTEILUNG_LAEDT, m) }
    }

    /** What is going on, the same words everywhere. */
    fun worte(z: Zustand) = when (z.phase) {
        Phase.RUHE -> ""
        Phase.LAEDT -> if (z.gesamt > 0 && z.geladen > 0) "Update wird geladen, ${z.geladen / 1_000_000} von ${mb(z.gesamt)}" else "Update wird geladen …"
        Phase.KEIN_NETZ -> "Wartet auf das Netz. Es geht von selbst weiter."
        Phase.SERVER_WEG -> "Der Server ist gerade nicht erreichbar. Es geht von selbst weiter."
        Phase.APP_BELEGT -> "Wird installiert, sobald du hier fertig bist."
        Phase.INSTALLIERT -> "Wird installiert …"
    }

    private fun holen(url: URL, hoechstens: Int): ByteArray {
        val v = (url.openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 15_000; useCaches = false
            setRequestProperty("User-Agent", "LiUpdate") }
        try {
            if (v.responseCode != 200) throw Antwort(v.responseCode)
            return v.inputStream.use { it.readBytes() }.also { require(it.size <= hoechstens) { "Antwort zu groß" } }
        } finally { v.disconnect() }
    }
}

/** The installer's answer: its question when Android wants one (the app is visible – the tap opened it), else done or a failure. */
class LiUpdateEmpfaenger : BroadcastReceiver() {
    companion object { const val STATUS = "li.aktualisierung.STATUS" }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val frage = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                            else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                frage?.let { LiUpdate.frage(context, it) }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit      // the app is replaced and starts again on the next tap
            PackageInstaller.STATUS_FAILURE_ABORTED -> LiUpdate.wiederRuhe()   // „Abbrechen“ in Android's question
            PackageInstaller.STATUS_FAILURE_STORAGE -> LiUpdate.gescheitert("Für das Update ist nicht genug Speicher frei.")
            else -> {
                android.util.Log.w("LiUpdate", "Installation: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                LiUpdate.gescheitert(LiUpdate.NICHT_INSTALLIERT)
            }
        }
    }
}
