package com.buno.freespace

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Verifica sozinho, 1x por dia, se saiu versao nova em
 * https://github.com/Buno-o/Free-space/releases e avisa com uma notificacao.
 */
object Updater {

    const val REPO = "Buno-o/Free-space"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    const val PAGE = "https://github.com/$REPO/releases/latest"
    private const val DAY = 24L * 60 * 60 * 1000
    private const val CHANNEL = "updates"
    const val ACTION_CHECK = "com.buno.freespace.CHECK_UPDATE"

    data class Release(val tag: String, val apkUrl: String?, val page: String, val notes: String) {
        val version: String get() = tag.trimStart('v', 'V')
        val downloadUrl: String get() = apkUrl ?: page
    }

    fun currentVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"
    } catch (e: Exception) { "0" }

    /** Compara "1.0.12" com "1.0.9" numero por numero. */
    fun isNewer(remote: String, local: String): Boolean {
        val r = remote.trimStart('v', 'V').split('.', '-').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val l = local.trimStart('v', 'V').split('.', '-').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Agenda a checagem diaria (sobrevive com o BootReceiver abaixo). */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(ctx, 10, Intent(ctx, UpdateReceiver::class.java).setAction(ACTION_CHECK), piFlags())
        am.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + 60 * 60 * 1000,
            AlarmManager.INTERVAL_DAY,
            pi
        )
    }

    private fun piFlags(): Int {
        var f = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= 23) f = f or PendingIntent.FLAG_IMMUTABLE
        return f
    }

    /**
     * Checa se ja passou 1 dia desde a ultima vez (ou se force = true).
     * Roda em segundo plano; onResult volta na mesma thread de fundo.
     */
    fun checkIfDue(ctx: Context, force: Boolean = false, onResult: ((Release?) -> Unit)? = null) {
        val app = ctx.applicationContext
        val p = Prefs(app)
        val now = System.currentTimeMillis()
        if (!force && now - p.lastUpdateCheck < DAY) { onResult?.invoke(null); return }
        p.lastUpdateCheck = now
        Thread {
            var found: Release? = null
            try {
                val rel = fetch()
                if (rel != null && isNewer(rel.version, currentVersion(app))) {
                    found = rel
                    p.updateTag = rel.tag
                    p.updateUrl = rel.downloadUrl
                    if (p.notifiedTag != rel.tag) {
                        notify(app, rel)
                        p.notifiedTag = rel.tag
                    }
                } else if (rel != null) {
                    p.updateTag = ""
                }
            } catch (e: Exception) {
                // sem internet: tenta de novo na proxima
                if (!force) p.lastUpdateCheck = now - DAY + 3 * 60 * 60 * 1000
            }
            onResult?.invoke(found)
        }.start()
    }

    /** Ha versao nova ja encontrada (para o aviso dentro do app). */
    fun pending(ctx: Context): Pair<String, String>? {
        val p = Prefs(ctx)
        val tag = p.updateTag
        if (tag.isEmpty() || !isNewer(tag, currentVersion(ctx))) return null
        return tag.trimStart('v', 'V') to p.updateUrl.ifEmpty { PAGE }
    }

    private fun fetch(): Release? {
        val c = URL(API).openConnection() as HttpURLConnection
        if (c is HttpsURLConnection && Build.VERSION.SDK_INT < 21) {
            c.sslSocketFactory = Tls12SocketFactory()
        }
        c.connectTimeout = 15000
        c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "FreeSpace-Android")
        try {
            if (c.responseCode != 200) return null
            val body = BufferedReader(InputStreamReader(c.inputStream, "UTF-8")).use { it.readText() }
            val j = JSONObject(body)
            val tag = j.optString("tag_name")
            if (tag.isEmpty()) return null
            var apk: String? = null
            val assets = j.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk", true)) { apk = a.optString("browser_download_url"); break }
                }
            }
            return Release(tag, apk, j.optString("html_url", PAGE), j.optString("body"))
        } finally {
            c.disconnect()
        }
    }

    fun openDownload(ctx: Context, url: String) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {}
    }

    private fun notify(ctx: Context, rel: Release) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Atualizações", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(rel.downloadUrl))
        val pi = PendingIntent.getActivity(ctx, 11, open, piFlags())
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CHANNEL) else Notification.Builder(ctx)
        b.setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Free Space ${rel.version} disponível")
            .setContentText("Toque para baixar a nova versão")
            .setContentIntent(pi)
            .setAutoCancel(true)
        try { nm.notify(1001, b.build()) } catch (e: Exception) {}
    }

    /** Android 4.1 a 4.4 tem TLS 1.2 mas vem desligado; o GitHub exige. */
    private class Tls12SocketFactory : SSLSocketFactory() {
        private val base: SSLSocketFactory = SSLContext.getInstance("TLSv1.2").apply { init(null, null, null) }.socketFactory
        private fun Socket.tls(): Socket {
            if (this is SSLSocket) enabledProtocols = supportedProtocols.filter { it.startsWith("TLSv1") }.toTypedArray()
            return this
        }
        override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites
        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
            base.createSocket(s, host, port, autoClose).tls()
        override fun createSocket(host: String?, port: Int): Socket = base.createSocket(host, port).tls()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            base.createSocket(host, port, localHost, localPort).tls()
        override fun createSocket(host: InetAddress?, port: Int): Socket = base.createSocket(host, port).tls()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            base.createSocket(address, port, localAddress, localPort).tls()
    }
}

/** Dispara a checagem diaria e reagenda depois de reiniciar ou atualizar o app. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Updater.ACTION_CHECK -> {
                val pending = goAsync()
                Updater.checkIfDue(context) { pending.finish() }
            }
            Intent.ACTION_BOOT_COMPLETED, "android.intent.action.MY_PACKAGE_REPLACED" -> Updater.schedule(context)
        }
    }
}
