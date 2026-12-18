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
import android.net.NetworkCapabilities
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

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
 * An app needs: `REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION` (else Android 12+ asks every time),
 * `POST_NOTIFICATIONS`, the receiver
 * `<receiver android:name="li.aktualisierung.LiUpdateEmpfaenger" android:exported="false" />`, and an activity that
 * calls [installierenAusMitteilung] when it gets an intent with [AKTION] (the tap must open the app: Android does not
 * let a notification start the installer's question from the background), and again in onResume when [wartet];
 * its MY_PACKAGE_REPLACED receiver calls [nachAktualisierung].
 */
object LiUpdate {
    const val AKTION = "li.aktualisierung.INSTALLIEREN"
    private const val KANAL = "li-aktualisierung"
    private const val MITTEILUNG = 7301
    private const val ABSTAND_MS = 12L * 3600 * 1000
    private const val VERSIONSDATEI = "version.json"

    class Stand(val version: String, val code: Long, val datei: String, val sha256: String, val groesse: Long, val neu: List<String>)

    private fun prefs(context: Context) = context.getSharedPreferences("li-aktualisierung", Context.MODE_PRIVATE)
    private fun ordner(context: Context) = File(context.cacheDir, "aktualisierung").apply { mkdirs() }

    fun installiert(context: Context): Long = paket(context).let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong() }

    @Suppress("DEPRECATION")
    private fun paket(context: Context): PackageInfo = context.packageManager.getPackageInfo(context.packageName,
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)

    /** The newest version on the server, or null when it is not newer than the installed one. Network: call off the main thread. */
    fun pruefen(context: Context, quelle: String): Stand? {
        val json = JSONObject(String(holen(URL(URL(quelle), VERSIONSDATEI), 64 * 1024)))
        val stand = Stand(json.getString("version"), json.getLong("code"), json.getString("datei"), json.getString("sha256").lowercase(),
            json.optLong("groesse"), json.optJSONArray("neu")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList())
        require(Regex("[A-Za-z0-9._-]+\\.apk").matches(stand.datei)) { "Ungültiger Dateiname" }
        return stand.takeIf { it.code > installiert(context) }
    }

    /** The APK of [stand], fetched once into the app's cache and checked (SHA-256, package, version, certificate). */
    fun laden(context: Context, quelle: String, stand: Stand, fortschritt: (Float) -> Unit = {}): File {
        val ziel = File(ordner(context), stand.datei)
        if (ziel.exists() && runCatching { pruefeDatei(context, ziel, stand) }.isSuccess) return ziel
        ordner(context).listFiles()?.forEach { it.delete() }      // older downloads go
        val teil = File(ordner(context), stand.datei + ".teil")
        val verbindung = (URL(URL(quelle), stand.datei).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000; setRequestProperty("User-Agent", "LiUpdate")
        }
        try {
            if (verbindung.responseCode != 200) error("Server antwortet ${verbindung.responseCode}")
            val gesamt = verbindung.contentLengthLong.takeIf { it > 0 } ?: stand.groesse
            verbindung.inputStream.use { ein -> teil.outputStream().use { aus ->
                val puffer = ByteArray(64 * 1024); var gelesen = 0L
                while (true) {
                    val n = ein.read(puffer); if (n < 0) break
                    aus.write(puffer, 0, n); gelesen += n
                    if (gesamt > 0) fortschritt((gelesen.toFloat() / gesamt).coerceAtMost(1f))
                }
            } }
        } finally { verbindung.disconnect() }
        teil.renameTo(ziel)
        try { pruefeDatei(context, ziel, stand) } catch (e: Exception) { ziel.delete(); throw e }
        return ziel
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
            if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
            ?: error("Keine gültige App")
        check(archiv.packageName == context.packageName) { "Falsche App" }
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
        kanal(context)
        val version = paket(context).versionName ?: ""
        val tippen = PendingIntent.getActivity(context, MITTEILUNG, Intent(oeffnen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val mitteilung = Notification.Builder(context, KANAL).setSmallIcon(symbol).setContentTitle("$appName wurde aktualisiert")
            .setContentText("Version $version – tippen zum Öffnen.").setContentIntent(tippen).setAutoCancel(true).build()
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

    /** The tap on „Update verfügbar“ (or „Jetzt aktualisieren“): newest version, fetched if need be, installed. Off the main thread. */
    fun installierenAusMitteilung(context: Context, quelle: String, fortschritt: (Float) -> Unit = {}): Boolean {
        context.getSystemService(NotificationManager::class.java)?.cancel(MITTEILUNG)
        val stand = pruefen(context, quelle) ?: return false
        val apk = laden(context, quelle, stand, fortschritt)
        if (!darfInstallieren(context)) { erlaubnisOeffnen(context); return true }
        prefs(context).edit().putLong("installiert_ziel", stand.code).apply()
        installieren(context, apk)
        return true
    }

    /**
     * From the app's background (a service, every hour is fine): at most every 12 h a look at version.json; something
     * newer → fetched at once over Wi-Fi (so the tap installs at once), then „Update verfügbar“ – once per version.
     * [oeffnen] is the app's own activity; it gets [AKTION] on the tap. [symbol] is the app's notification icon.
     */
    fun imHintergrund(context: Context, quelle: String, appName: String, symbol: Int, oeffnen: Intent) {
        val p = prefs(context)
        val jetzt = System.currentTimeMillis()
        if (jetzt - p.getLong("zuletzt", 0) < ABSTAND_MS) return
        p.edit().putLong("zuletzt", jetzt).apply()
        val stand = runCatching { pruefen(context, quelle) }.getOrNull() ?: return
        if (p.getLong("gemeldet", 0) >= stand.code) return
        if (unbegrenztesNetz(context)) runCatching { laden(context, quelle, stand) }
        melden(context, stand, appName, symbol, oeffnen)
        p.edit().putLong("gemeldet", stand.code).apply()
    }

    /** „Jetzt suchen“ in the settings: forgets the 12-hour pause. */
    fun sofortPruefen(context: Context) = prefs(context).edit().putLong("zuletzt", 0).putLong("gemeldet", 0).apply()

    private fun unbegrenztesNetz(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    private fun kanal(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(KANAL, "Updates", NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(false) })
    }

    fun melden(context: Context, stand: Stand, appName: String, symbol: Int, oeffnen: Intent) {
        kanal(context)
        val tippen = PendingIntent.getActivity(context, MITTEILUNG, Intent(oeffnen).setAction(AKTION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = "$appName ${stand.version} ist da – tippen zum Installieren."
        val lang = (listOf(text) + stand.neu.map { "• $it" }).joinToString("\n")
        val mitteilung = Notification.Builder(context, KANAL).setSmallIcon(symbol).setContentTitle("Update verfügbar")
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(lang)).setContentIntent(tippen).setAutoCancel(true).build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(MITTEILUNG, mitteilung) }
    }

    internal fun fehler(context: Context, text: String) {
        kanal(context)
        val symbol = context.applicationInfo.icon
        val mitteilung = Notification.Builder(context, KANAL).setSmallIcon(symbol).setContentTitle("Update nicht installiert")
            .setContentText(text).setAutoCancel(true).build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(MITTEILUNG, mitteilung) }
    }

    private fun holen(url: URL, hoechstens: Int): ByteArray {
        val v = (url.openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 15_000; useCaches = false
            setRequestProperty("User-Agent", "LiUpdate") }
        try {
            if (v.responseCode != 200) error("Server antwortet ${v.responseCode}")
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
                frage?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit      // the app is replaced and starts again on the next tap
            PackageInstaller.STATUS_FAILURE_ABORTED -> Unit   // „Abbrechen“ in Android's question
            else -> LiUpdate.fehler(context, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Unbekannter Fehler")
        }
    }
}
