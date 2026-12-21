package com.rex.vpn

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/** Internet for the app's own requests (update check, update download, server country).
 *  The app is kept out of its own VPN (its engines must go out directly), so while ReX VPN
 *  is connected these requests go THROUGH the tunnel (the app's private loopback test proxy),
 *  never around it. With another VPN app on, Android already sends them through that VPN.
 *  Only OpenVPN configs have no loopback proxy: then the request goes the normal way. */
object Net {
    /** Hosts the app's own requests may reach through the tunnel (updates and the country lookup). */
    internal fun allowed(host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return h == "github.com" || h == "api.github.com" || h == "objects.githubusercontent.com" ||
            h == "release-assets.githubusercontent.com" || h == "github-releases.githubusercontent.com" ||
            h == "codeload.github.com" || h == "ipwho.is" || h == "cloudflare-dns.com"
    }

    fun <T> fetch(url: String, ua: String, follow: Boolean = true, block: (HttpURLConnection) -> T): T {
        val tunnel = Core.state == Core.ON && Core.testProxyPort > 0
        // ReX VPN on (or connecting) but no way through it (OpenVPN, still connecting): wait, never go around it.
        if (!tunnel && Core.state != Core.OFF)
            throw Exception(if (Core.state == Core.ON) "not possible through this VPN config right now (OpenVPN)" else "the VPN is still connecting")
        var last: Throwable? = null
        // Connected: through the tunnel only (twice), no silent fallback around the VPN.
        for (route in if (tunnel) listOf("tunnel", "tunnel") else listOf("direct")) {
            var lp: LocalConnectProxy? = null
            try {
                val h = if (route == "tunnel") {
                    lp = LocalConnectProxy(Core.testProxyPort, Core.testProxyUser, Core.testProxyPass, ::allowed)
                    val p = lp.start()
                    if (p <= 0) throw Exception("no local proxy")
                    URL(url).openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", p))) as HttpURLConnection
                } else URL(url).openConnection() as HttpURLConnection
                h.connectTimeout = 10_000; h.readTimeout = 20_000
                h.instanceFollowRedirects = follow
                h.setRequestProperty("User-Agent", ua)
                try { return block(h) } finally { h.disconnect() }
            } catch (e: Throwable) { last = e } finally { lp?.stop() }
        }
        throw last ?: Exception("no internet")
    }

    /** Reads at most [max] bytes as UTF-8 text; a longer answer is refused, never kept growing. */
    internal fun readCapped(inp: java.io.InputStream, max: Int): String {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16384)
        while (true) {
            val k = inp.read(buf); if (k < 0) break
            if (out.size() + k > max) throw Exception("answer too large")
            out.write(buf, 0, k)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}

/** Update inside the app: download, install, and the downloaded file is deleted. */
object Installer {
    /** false = the phone first needs "Install unknown apps" for this app (settings opened). */
    fun allowed(a: Activity): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, "Allow ReX VPN to install updates, then tap Update again", Toast.LENGTH_LONG).show()
            try { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName))) } catch (e: Exception) { }
            return false
        }
        return true
    }

    /** Update size limit: the real APK is about 70 MB, so anything near this is not ours. */
    const val MAX_APK_BYTES = 200L * 1024 * 1024
    /** The whole download must finish within this time (a trickling server can not hold it open for hours). */
    const val MAX_DOWNLOAD_MS = 20L * 60_000

    /** Why the download must stop now, or null to go on (pure, tested). */
    internal fun downloadProblem(got: Long, total: Long, elapsedMs: Long): String? = when {
        total > MAX_APK_BYTES -> "the file is too large"
        got > MAX_APK_BYTES -> "the file is too large"
        total > 0 && got > total -> "the file is larger than announced"
        elapsedMs > MAX_DOWNLOAD_MS -> "the download took too long"
        else -> null
    }

    /** One update download at a time (Settings and the main screen could start two). */
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Downloads [apk] (progress 0..100, -1 = unknown size) and hands it to the installer. */
    fun run(a: Activity, apk: String, cancel: () -> Boolean, progress: (Int, Long) -> Unit, done: (String?) -> Unit) {
        if (!busy.compareAndSet(false, true)) { done("An update is already downloading"); return }
        Thread {
            // Own file per download: two downloads can never write into the same file.
            val f = try { File.createTempFile("update-", ".apk", a.cacheDir) } catch (e: Exception) { File(a.cacheDir, "update-" + System.nanoTime() + ".apk") }
            var err: String? = null
            try {
                Net.fetch(apk, "ReXVPN-Updater") { h ->
                    if (h.responseCode != 200) throw Exception("HTTP " + h.responseCode)
                    val total = h.contentLengthLong
                    downloadProblem(0, total, 0)?.let { throw Exception(it) }
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    f.delete()
                    h.inputStream.use { inp -> f.outputStream().use { out ->
                        val b = ByteArray(65536); var got = 0L; var last = -2
                        while (true) {
                            if (cancel()) throw Exception("cancelled")
                            val n = inp.read(b); if (n < 0) break
                            got += n
                            downloadProblem(got, total, android.os.SystemClock.elapsedRealtime() - t0)?.let { throw Exception(it) }
                            out.write(b, 0, n)
                            val pct = if (total > 0) (got * 100 / total).toInt() else -1
                            if (pct != last) { last = pct; val g = got; Core.main.post { progress(pct, g) } }
                        }
                        if (total > 0 && got < total) throw Exception("download cut off")
                    } }
                }
                // The file must carry ReX VPN's own signature (APK v2/v3 block), checked here
                // too, before Android's own check: a swapped or v1-only file is refused.
                val want = BuildConfig.SIG.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }
                if (want.length == 64) {
                    val certs = ApkSig.certDigests(f)
                    if (certs.isEmpty() || certs.any { it != want }) throw Exception("the downloaded file is not signed by ReX VPN")
                }
                val pi = a.packageManager.packageInstaller
                val sp = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                sp.setAppPackageName(a.packageName)
                if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                val sid = pi.createSession(sp)
                pi.openSession(sid).use { s ->
                    s.openWrite("base.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out, 65536) }; s.fsync(out) }
                    val fl = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    s.commit(PendingIntent.getBroadcast(a, sid, Intent(a, Receiver::class.java), fl).intentSender)
                }
            } catch (e: Throwable) {
                err = if (e.message == "cancelled") "" else "Update failed: " + (e.message ?: "download error")
            } finally { f.delete(); busy.set(false) }   // the downloaded APK never stays on the phone
            Core.main.post { done(err) }
        }.start()
    }

    /** The installer answers here: ask the user to confirm, or say what went wrong. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); try { c.startActivity(confirm) } catch (e: Exception) { } }
                }
                PackageInstaller.STATUS_SUCCESS -> { }
                else -> if (st != PackageInstaller.STATUS_FAILURE_ABORTED)
                    Toast.makeText(c, "Update not installed" + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.let { ": $it" } ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }
}
