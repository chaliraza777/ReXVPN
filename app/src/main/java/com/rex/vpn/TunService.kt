package com.rex.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.widget.RemoteViews
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Notification Switch: the new session may begin only after the old teardown
 * finished, only for the newest switch, and only if nothing else started.
 * A STOP or a newer Switch bumps the sequence and cancels a pending begin.
 */
/**
 * Reconnect tries and wait, from Settings (Ali's design): "Reconnect tries" 10 (default) or
 * Unlimited, "Wait between tries" 3 s (default), 5 s or 10 s. Pure parts unit-tested.
 */
internal object NetRule {
    /** Did the phone's connection really change? [old]/[now] = its addresses. An address that is only
     *  ADDED (IPv6 often arrives seconds after IPv4, and rotates) is not a change: it used to
     *  reconnect the VPN for nothing. A lost IPv4, or every IPv6 gone, is one. Pure, unit-tested. */
    fun changed(oldLink: String, old: Set<String>, nowLink: String, now: Set<String>): Boolean {
        if (oldLink.isEmpty()) return false
        if (oldLink != nowLink) return true
        val v4 = old.filter { !it.contains(':') }; val v6 = old.filter { it.contains(':') }
        return v4.any { it !in now } || (v6.isNotEmpty() && v6.none { it in now })
    }
}

/**
 * Battery saving while connected (pure, unit-tested): with the screen off the speed meter
 * ticks every 5 s instead of 1 s, live/game ping stops, and the "is the server still
 * answering" check runs every 2 minutes instead of 15 s. Traffic totals stay exact.
 */
/** The logo in the status bar and its colour on the card: a different one for every state. Pure, tested. */
internal enum class StatusLook(val icon: Int, val color: Int) {
    ON(R.drawable.ic_stat, 0xFF0F8F7E.toInt()), WAIT(R.drawable.ic_stat_wait, 0xFF2563C9.toInt()), AGAIN(R.drawable.ic_stat_re, 0xFF6A5AF0.toInt()),
    LOST(R.drawable.ic_stat_lost, 0xFFB45309.toInt()), GAME(R.drawable.ic_stat_game, 0xFFBE2070.toInt());
    companion object {
        fun of(on: Boolean, net: Boolean, game: Boolean, text: String): StatusLook = when {
            !net -> LOST
            on -> if (game) GAME else ON
            text.startsWith("Reconnecting") -> AGAIN
            else -> WAIT
        }
    }
}

/** The green line of the card: "SSH · Connected". [label] is the config's "(…)" label, "" for a locked one. Pure, tested. */
internal fun saySo(label: String, game: Boolean): String =
    listOf(label.trim('(', ')').removeSuffix(" · no TLS"), if (game) "Connected, game mode" else "Connected").filter { it.isNotEmpty() }.joinToString(" · ")

internal object Battery {
    fun meterSecs(screenOn: Boolean): Int = if (screenOn) 1 else 10
    /** supervise() wakes every 3 s (screen on) or 10 s (off): 5 polls = 15 s, 12 polls = 2 minutes. Each check wakes the
     *  radio. After a check without an answer the next ones come fast (20 s), so a dead line is found as soon as before. */
    fun healthEvery(screenOn: Boolean, failed: Boolean = false): Int = if (screenOn) 5 else if (failed) 2 else 12
    /** Data came in since the last check: the line lives, no question needed (screen off). */
    fun lives(screenOn: Boolean, rx: Long): Boolean = !screenOn && rx >= 2_000L
    fun phoneMs(screenOn: Boolean): Long = if (screenOn) 2_000 else 5_000
    fun pollSecs(screenOn: Boolean): Long = if (screenOn) 3 else 10
}

internal object RetryWait {
    fun waitMs(setting: String): Long = when (setting.trim()) { "5 s" -> 5_000L; "10 s" -> 10_000L; else -> 3_000L }
    /** 0 = unlimited. */
    fun maxTries(setting: String): Int = if (setting.trim().equals("Unlimited", true)) 0 else 10
    /** Out of tries? */
    fun exhausted(tries: Int, max: Int): Boolean = max > 0 && tries >= max
    fun ms(c: android.content.Context): Long = waitMs(Store.str(c, "retry_wait", "3 s"))
    fun max(c: android.content.Context): Int = maxTries(Store.str(c, "retry_max", "10"))
}

/** The "is the server answering" check failed [fails] times in a row: start the engine again? Never while data
 *  still comes in ([rx] bytes since the last check): a slow or busy line can miss the check, and a restart would
 *  cut every download, call and chat. Pure, tested. */
internal fun deadLine(fails: Int, rx: Long): Boolean = fails >= 3 && rx < 2_000L

/** The phone stopped this app for a while (its battery saver did not let it run): seconds, 0 = it did not.
 *  [slept] = how long a [want] ms wait really took. Pure, tested. */
internal fun frozenSecs(want: Long, slept: Long): Int = if (slept - want > 7_000L) ((slept - want) / 1000).toInt() else 0

/** Wait between tries when a connection that worked is being built again: it never gives up, it only gets
 *  slower (a network change or the screen going on ends the wait at once). Pure, tested. */
internal fun againWait(base: Long, tries: Int): Long = when { tries <= 10 -> base; tries <= 30 -> maxOf(base, 10_000L); else -> 30_000L }

/** OpenVPN after the phone woke up: 0 = keep watching, 1 = fine, 2 = dead. Dead means that data went out
 *  and nothing at all came back for 15 s (the server itself sends something every 10 s). Pure, unit-tested. */
internal fun ovpnAfterWake(ms: Long, rx: Long, tx: Long): Int = when {
    rx > 0L -> 1
    rx < 0L || tx < 0L -> 1        // the counters started again: it reconnected by itself
    ms < 15_000L -> 0
    tx > 0L -> 2
    ms > 40_000L -> 1              // nothing sent, nothing received: idle, leave it
    else -> 0
}

internal fun switchShouldBegin(beginToken: Int?, switchSeq: Int, on: Boolean): Boolean =
    beginToken != null && beginToken == switchSeq && !on

/**
 * The VPN. Xray configs: Android makes the TUN device, Xray reads it (its own TUN inbound). OpenVPN configs: the
 * OpenVPN engine asks for the TUN device itself (see [Ovpn]).
 *
 * Each connection is a session with its own number. Disconnect ends the session at once: anything still starting
 * for an old session notices the number changed and stops what it made, so nothing keeps running in the background.
 */
class TunService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var core: CoreController? = null
    private var helper: Helper? = null
    private var ovpn: Ovpn? = null
    @Volatile private var on = false
    @Volatile private var gen = 0
    /** Notification Switch sequence: only the newest switch may begin after teardown. */
    @Volatile private var switchSeq = 0
    private val lock = Any()
    private val events = LinkedBlockingQueue<String>()
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private var wakeLock: PowerManager.WakeLock? = null

    /** WakeLock (Settings, default ON): partial lock while a session runs,
     *  released on disconnect/stop/failure so it never drains idle battery. */
    private var wakeAt = 0L
    @Synchronized private fun acquireWakeLock() {
        if (!Store.flag(this, "wakelock", true)) { releaseWakeLock(); return }   // on by default (Settings → WakeLock off saves battery)
        try {
            val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ReXVPN:vpn").also {
                    it.setReferenceCounted(false); wakeLock = it
                }
            // it ends by itself after 12 hours (never left behind): a longer connection takes it again in time
            val now = android.os.SystemClock.elapsedRealtime()
            val held = wl.isHeld
            if (!held || now - wakeAt > 10 * 60 * 60 * 1000L) { wl.acquire(12 * 60 * 60 * 1000L); wakeAt = now }
            if (!held) Core.log("WakeLock acquired")
        } catch (e: Exception) { }
    }

    @Synchronized private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) { it.release(); Core.log("WakeLock released") } }
        } catch (e: Exception) { }
    }

    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    /** Game mode, connected, screen on: Wi-Fi does not nap between two packets (naps cost up to 100 ms each). */
    @Synchronized private fun wifiAwake(want: Boolean) {
        try {
            if (!want) { wifiLock?.let { if (it.isHeld) it.release() }; return }
            @Suppress("DEPRECATION")
            val l = wifiLock ?: (applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).createWifiLock(
                if (Build.VERSION.SDK_INT >= 34) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                "ReXVPN:game").also { it.setReferenceCounted(false); wifiLock = it }
            if (!l.isHeld) l.acquire()
        } catch (e: Exception) { }
    }

    private class Stopped : Exception("stopped")
    /** A problem that trying again will not fix (no engine, locked config, missing key…). */
    private class Fatal(m: String) : Exception(m)

    companion object {
        const val START = "com.rex.vpn.START"
        const val STOP = "com.rex.vpn.STOP"
        const val RESTART = "com.rex.vpn.RESTART"
        const val SWITCH = "com.rex.vpn.SWITCH"
        /** The notification was swiped away while the VPN runs (Android 14+ allows it): put it back. */
        const val NOTIF = "com.rex.vpn.NOTIF"
        private const val CH = "vpn_status"
        private const val OLD_CH = "vpn"

        fun start(c: Context) {
            val i = Intent(c, TunService::class.java).setAction(START)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) { try { c.startService(Intent(c, TunService::class.java).setAction(STOP)) } catch (e: Exception) { } }

        /** Another config was selected while connected: move to it now. */
        fun switchTo(c: Context) {
            val i = Intent(c, TunService::class.java).setAction(SWITCH)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        /** Settings that change the connection (Game mode): reconnect now if connected. */
        fun restart(c: Context) {
            if (Core.state == Core.OFF) return
            val i = Intent(c, TunService::class.java).setAction(RESTART)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
    }

    /** The newest start of this service: the end of an older session must not take a new one with it. */
    @Volatile private var lastStart = 0
    /** The old session closing in the background; the next one starts its engines only after it. */
    @Volatile private var closing: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        when (intent?.action) {
            NOTIF -> {
                if (!on || Core.state == Core.OFF) { stopSelf(); return START_NOT_STICKY }
                lastNotifKey = ""; foreground(if (Core.state == Core.ON) "Connected" else "Connecting…"); if (Core.state == Core.ON) notifySpeed()
                return START_STICKY
            }
            STOP -> { cancelSwitch(); shutdown("Disconnected by user", manual = true); return START_NOT_STICKY }
            RESTART -> {
                // An old notification's Reconnect button (or a late Apply) after STOP: never starts the VPN again.
                if (!on) { stopIfIdle(); return START_NOT_STICKY }
                foreground("Reconnecting…"); if (Core.state != Core.BLOCKED) events.offer("restart") else begin(); return START_STICKY
            }
            SWITCH -> {
                // Root cause of "Switch from notification does not connect":
                // shutdown() stops the old engines on a background thread, and
                // begin() used to run at once, so the old teardown (Xray
                // stopLoop / helper stop / TUN close) landed on the NEW
                // session and killed it. Now the new session begins only
                // after the old teardown has fully finished (see shutdown).
                // Switch only moves a running VPN to another config. When the VPN is off (an old
                // notification after STOP) it never starts it; a switch already under way finishes.
                if (!on && !switching) { stopIfIdle(); return START_NOT_STICKY }
                // the switch under way starts the config chosen now (begin reads the selection)
                if (!on) { foreground("Connecting…"); return START_STICKY }
                val token = ++switchSeq
                foreground("Connecting…")
                if (on) shutdown("Switching config…", manual = true, keepForeground = true, beginToken = token)
                return START_STICKY
            }
        }
        // Android brings a killed sticky service back with no intent: reconnect only if the VPN
        // was on (the user did not stop it). After STOP it stays off.
        if (intent == null && !on && !Store.flag(this, "was_on", false)) { stopIfIdle(); return START_NOT_STICKY }
        // already connecting / connected: a second tap does not start a second engine
        foreground(if (on && Core.state == Core.ON) "Connected" else "Connecting…")
        if (on && Core.state == Core.BLOCKED) { begin(); return START_STICKY }   // tap while kill-switch blocked = retry now
        if (on) return START_STICKY
        begin()
        return START_STICKY
    }

    /** STOP, or the VPN permission is gone: a switch under way must not start its new config. */
    private fun cancelSwitch() = synchronized(lock) { switchSeq++; switching = false; Core.switching = false }

    override fun onRevoke() { cancelSwitch(); shutdown("VPN permission was taken by another app", revoked = true) }

    /** App swiped away from recents: disconnected → logs cleared with it; connected → VPN (and its log) keep running. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (Core.shouldClearLogsOnTaskRemoved(Core.state)) { Core.clearLogs(); stopSelf() }
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() { cancelSwitch(); shutdown(null, manual = true); super.onDestroy() }

    private fun alive(g: Int) = on && gen == g
    /** Change what the app shows, only while this session runs: after STOP nothing of it may show "Connected" again. */
    private fun goIf(g: Int, state: Int, text: String): Boolean {
        synchronized(lock) { if (!alive(g)) return false; if (state == Core.CONNECTING) Core.tunnelPingNews = null; Core.go(state) }
        cardIf(g, text); return true
    }
    /** The notification, only while this session runs. shutdown() ends the session first and then removes the card under the same lock. */
    private fun cardIf(g: Int, text: String) = synchronized(cardLock) { if (alive(g)) postForeground(text) }

    @Volatile private var sessionNode: Node? = null

    /**
     * The config as it is saved NOW: after a subscription refresh (new address, port,
     * password…) every retry and reconnect uses the new one, never the copy from when
     * the session started. Same config id; null = it was removed meanwhile.
     */
    private fun freshNode(old: Node): Node? {
        if (profId.isEmpty()) return old
        val p = Store.profiles(this).firstOrNull { it.id == profId } ?: return if (Store.unreadable) old else null
        val n = Core.pinned(this, p) ?: return null
        if (n.locked != old.locked) return old   // locked rules were checked at start: never swap kinds mid-session
        if (n.toLink() != old.toLink()) Core.log("Using the updated config" + if (n.locked) "" else " · " + n.addr + ":" + n.port)
        setMask(n)
        sessionNode = n
        Core.runningLink = Store.profiles(this).firstOrNull { it.id == profId }?.link ?: p.link
        Core.name = n.displayName
        return n
    }

    /** What this config's log lines must not show. */
    private fun setMask(n: Node) {
        Core.mask = if (n.locked) listOf(n.addr, n.host, n.sni, n.ns, n.id, n.id.substringBefore(':'), n.id.substringAfter(':', ""), n.pbk, n.path, n.payload, n.proxyHost, n.res.substringBeforeLast(':'))
            .filter { it.length >= 3 }.plus(Core.logSecrets(n)).distinct().sortedByDescending { it.length } else Core.logSecrets(n)
    }

    /** Nothing running: end the service (and its notification) without touching anything else. */
    private fun stopIfIdle() {
        if (on || switching) return
        // Started with startForegroundService: Android wants startForeground once, even to stop at once.
        try { foreground("Disconnected") } catch (e: Throwable) { }
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Throwable) { }
        try { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(1) } catch (e: Throwable) { }
        try { stopSelf() } catch (e: Throwable) { }
    }

    /** The VPN interface of the config before, during a Switch. Only under [lock]. */
    private var held: ParcelFileDescriptor? = null
    /** The new config has its interface: the one before can go. */
    private fun dropHeld() = synchronized(lock) { val h = held; held = null; try { h?.close() } catch (e: Exception) { } }

    /** A Switch teardown is running; its new session begins when the old engines have stopped. */
    @Volatile private var switching = false

    /** [token] = the Switch that starts it: false when a STOP (or a newer Switch) came first. */
    private fun begin(token: Int? = null): Boolean {
        val g: Int
        synchronized(lock) {
            if (token != null && !switchShouldBegin(token, switchSeq, on)) return false
            on = true; g = ++gen; Core.noReply = false
            Store.setFlag(this, "was_on", true)   // the VPN is meant to be on (an app update may bring it back)
        }
        // Fresh credentials for the loopback test SOCKS inbound (leak test).
        if (Core.testProxyPort == 0) {
            Core.testProxyPort = try { java.net.ServerSocket(0).use { it.localPort } } catch (e: Exception) { 0 }
            Core.testProxyUser = "rex"
            Core.testProxyPass = java.util.UUID.randomUUID().toString().replace("-", "")
        }
        events.clear()
        Core.tunnelPingNews = null   // the ping of an earlier connection is not the ping of this one
        Core.clearLogs()   // a new connection starts with a clean log (reconnects inside it do not clear)
        acquireWakeLock()
        Thread { session(g) }.start()
        return true
    }

    // ---------------------------------------------------------------- session

    private fun session(g: Int) {
        try { closing?.join(8000) } catch (e: InterruptedException) { }   // Stop, then Start at once: never two at the same time
        if (!alive(g)) return
        Lock.arm(this)
        Core.env(this)
        Procs.reap(this)
        Core.switching = false
        synchronized(lock) { if (!alive(g)) return; Core.go(Core.CONNECTING) }
        // right after a phone start the secure storage can need some time
        val open = Store.waitReadable(this, 60_000) { alive(g) }
        if (!alive(g)) return
        val p = Store.selected(this)
        val n = p?.let { Core.pinned(this, it) }
        if (n == null) { Core.log(if (open) "No config selected" else "The phone's secure storage does not open your configs right now. They are safe: try again in a moment, or restart the phone"); if (alive(g)) shutdown(null); return }
        Core.name = n.displayName
        Core.runningLink = Store.profiles(this).firstOrNull { it.id == p.id }?.link ?: p.link   // after the pin check, which may save a new link
        Core.runningId = p.id; Core.partly = false
        Core.quiet = false
        Core.live = Store.flag(this, "live", false)
        setMask(n)
        Core.hideIps = n.locked; Core.shownIps = Core.dns(this).toSet()
        if (n.locked && n.lock == null) {   // legacy file, or this APK failed the signature gate: never decrypted
            Core.log("Locked: " + n.lockWhy.ifEmpty { Lock.ORIGINAL_WHY })
            if (alive(g)) shutdown(null); return
        }
        n.lock?.let { lk ->
            val why = Lock.check(this, lk)
            if (why != null) { Core.log("Locked: $why"); if (alive(g)) shutdown(null); return }
            if (lk.optString("note").isNotEmpty()) Core.log("Note: " + lk.optString("note"))
            Core.quiet = lk.optBoolean("log")
        }
        if (n.locked) Core.log("Starting · " + n.displayName + " · locked config " + n.label)
        else Core.log("Starting · " + n.displayName + " · " + n.addr + ":" + n.port + " " + n.label)
        Core.log("Starting service")
        Core.log(SshLog.usingConfig(n.displayName, n.addr, n.port,
            if (n.type == "ssh") "ssh" else n.type, n.locked))
        if (n.type != "ovpn") Core.log(SshLog.dnsResolution(Core.dns(this)))
        if (Core.game(this)) {
            Core.log("Game mode on: low ping settings")
            if (n.type in Node.DNS) Core.log("Game mode: SSH over DNS can not carry game traffic (UDP). For games use WireGuard, Hysteria2 or UDP Custom.")
        }
        if (Store.onlyModeEmpty(Store.str(this, "apps_mode", "off"), Store.str(this, "apps", ""), packageName)) {
            // Fail safe: tunnelling "only this app" would loop the engines into their own TUN,
            // and tunnelling everything would break the per-app promise. Refuse, with the reason.
            Core.log("Per-app proxy: 'Only selected apps' is on but no apps are selected. Choose apps in Settings, or set per-app proxy to Off.")
            if (alive(g)) shutdown(null); return
        }
        profId = p?.id ?: ""
        sessionNode = n
        if (n.type == "ovpn") { Core.testProxyPort = 0; Core.testProxyUser = ""; Core.testProxyPass = "" } // no Xray inbound to serve leak test
        watchNetwork(g)
        watchScreen(g)
        watchPhone(g)
        worked = false
        var tries = 0
        var cur: Node = n
        while (alive(g)) {
            try {
                if (restartAsked()) tries = 1
                if (tries > 0) cur = freshNode(cur) ?: run { shutdown("The config was removed (subscription refresh): choose another one", retry = false); return }
                connectOnce(g, cur)
                break
            } catch (e: Stopped) { return
            } catch (e: Throwable) {
                if (!alive(g)) return
                val em = e.message ?: e.javaClass.simpleName
                Core.log(if (AuthFail.isAuth(em)) em else "Error: " + em)
                if (e is Fatal || !Core.auto(this)) { shutdown(null, retry = e !is Fatal); return }
                // no internet yet (e.g. right after a phone start): wait for it, this try does not count
                if (!online()) { stopEngines(); if (!waitOnline(g)) return; continue }
                tries++
                if (RetryWait.exhausted(tries, RetryWait.max(this))) {
                    shutdown("Could not connect after $tries tries. Tap connect to try again (Settings → Reconnect tries).", retry = false); return
                }
                if (!goIf(g, Core.CONNECTING, "Reconnecting… (try $tries)")) return
                val wait = RetryWait.ms(this)
                Core.log("Reconnecting in ${wait / 1000} s… (try $tries)")
                stopEngines()
                if (!pause(g, wait, wakeOnNet = true)) return
                events.removeIf { it == "net" || it == "wake" }   // this pause already reacted to them
            }
        }
        if (!alive(g)) return
        acquireWakeLock()
        events.removeIf { it != "restart" }   // network news from while it was connecting is already handled
        meter(g)
        // OpenVPN has no Xray to ping through: time the way to its server instead
        val ms = if (ovpn != null) Core.tcpPing(cur).first else Core.tunnelPingBounded(this)
        val lives = ovpn != null || ms > 0 || Core.tunnelLives(this, patience(cur))
        if (!alive(g)) return
        Core.log(if (ms > 0) "Ping $ms ms" else "Ping test failed (the server may still work)")
        if (ms > 0) cardPing(profId, ms)
        if (alive(g) && hasNet) noReply(!lives)
        if (lives) Thread { try { shown().let { s -> val p = s.p; val x = s.n; if (p != null && x != null) seeExit(p, x) } } catch (e: Throwable) { } }.apply { isDaemon = true }.start()
        supervise(g, cur, lives)
    }

    /** A DNS tunnel is slow by nature: it gets more time before anybody says "no internet". */
    private fun patience(n: Node) = if (n.type in Node.TUNNELS) 15_000L else 8_000L

    /** Connected, but no website answers through this config: the screen, the card and the log say so. */
    private fun noReply(v: Boolean) {
        if (Core.noReply == v) return
        synchronized(lock) { if (v && !on) return; Core.noReply = v }
        Core.log(if (v) "No internet through this config: it is connected, but no website answers. The server may be down or have no internet, or the login / data limit of this config has ended" else "Internet works again through this config")
        Core.changed(); RexWidget.refresh(this); QuickTile.refresh(this)
        lastNotifKey = ""; try { notifySpeed() } catch (e: Throwable) { }
    }

    /** Wait up to [ms]; false if the session ended meanwhile. Network events are kept for supervise(). */
    private fun pause(g: Int, ms: Long, wakeOnNet: Boolean = false): Boolean {
        val t0 = System.currentTimeMillis()
        while (alive(g) && System.currentTimeMillis() - t0 < ms) {
            // network back / screen on: try at once instead of waiting out a long back-off
            if (wakeOnNet && events.any { it == "net" || it == "wake" || it == "restart" }) break
            Thread.sleep(100)
        }
        return alive(g)
    }

    /** Reconnect or Apply was tapped while it waited or tried: this start already takes the new settings. */
    private fun restartAsked(): Boolean { if (!events.removeIf { it == "restart" }) return false; freshTun = true; Core.pendingApply = false; return true }

    /** Set by "restart" (Apply in Settings): the next start builds a new VPN interface. */
    @Volatile private var freshTun = false

    /** One full start: VPN interface (kept across retries), local engine if the config needs one, Xray. */
    private fun connectOnce(g: Int, n: Node) {
        // never straight to the server when the config says "through a proxy": the server would see the phone's own address
        if (n.coverWhy.isNotEmpty()) throw Fatal(n.coverWhy)
        if (n.type == "ovpn") { ovpnUp(g, n); return }
        val fd = synchronized(lock) {
            if (!alive(g)) throw Stopped()
            val cur = tun
            if (cur != null && !freshTun) cur
            else {
                // New settings (MTU, DNS, app list…): a new VPN interface, then the old one closes.
                val nf = establishXray(n)
                freshTun = false
                tun = nf
                if (cur != null) try { cur.close() } catch (e: Exception) { }
                dropHeld()
                nf
            }
        }
        val c = synchronized(lock) {
            if (!alive(g)) throw Stopped()
            core ?: Libv2ray.newCoreController(object : CoreCallbackHandler {
                override fun startup(): Long { return 0 }
                override fun shutdown(): Long { return 0 }
                override fun onEmitStatus(p0: Long, p1: String?): Long {
                    if (!p1.isNullOrEmpty()) Core.log(AuthFail.clearOrNull("proxy", p1) ?: p1); return 0 }
            }).also { core = it }
        }
        if (c.isRunning && !stopCore(c)) { synchronized(lock) { if (core === c) core = null }; throw Exception("the old connection is still closing") }
        var port = 0
        if (Helper.needs(n)) port = helperUp(g, n)
        else Core.log("Connecting to server " + (if (n.locked) "•••" else SshTransport.hostPort(n.addr, n.port)) + " " + n.label)
        if (!alive(g)) throw Stopped()
        if (n.type == "wg") lookUpWg(n)
        Core.log(SshLog.customDns(Core.dns(this)))
        Core.log("Starting DNS forwarder")
        Core.tetherSkip = false
        val more = helper?.ports?.drop(1) ?: listOf()
        val share = Store.flag(this, "share", false)
        try { c.startLoop(Core.config(this, n, true, port, more), fd.fd) }
        catch (e: Throwable) { if (!share || e is Stopped) throw e; Core.log("Proxy tethering: " + (e.message ?: "could not open its ports")) }
        if (!c.isRunning && share && alive(g)) {
            // The tethering ports could not be opened (taken by another app): connect without
            // tethering instead of failing the whole VPN.
            Core.tetherSkip = true
            Core.log("Proxy tethering is off for this connection: its ports are busy. Close the other VPN/proxy app or change the ports in Settings")
            // Always clean the half-started core first (isRunning can be false while parts of it still hold ports).
            try { c.stopLoop() } catch (e: Throwable) { }
            c.startLoop(Core.config(this, n, true, port, more), fd.fd)
        }
        if (!c.isRunning) throw Exception("Xray did not start")
        if (share && !Core.tetherSkip) {
            // Proxy tethering inbounds (the only local proxy listeners in this architecture;
            // they bind 0.0.0.0 for hotspot devices, there is no 127.0.0.1 HTTP proxy).
            Core.log("HTTP proxy listening on 0.0.0.0:" + Core.tetherHttp)
            Core.log("SOCKS proxy listening on 0.0.0.0:" + Core.tetherSocks)
        }
        if (!alive(g)) { try { c.stopLoop() } catch (e: Throwable) { }; throw Stopped() }
        if (!connected(g, n, c)) { try { c.stopLoop() } catch (e: Throwable) { }; throw Stopped() }
    }

    /** WireGuard server name → IP, on the normal network, before the tunnel exists. Xray itself would
     *  ask its own DNS, whose question goes into this same tunnel: it waited for itself forever
     *  ("connected" with no internet), and could not even be stopped for a minute. */
    private fun lookUpWg(n: Node) {
        val host = n.addr.trim('[', ']')
        if (Core.isIp(host)) { n.dialIp = ""; return }
        val all = try { java.net.InetAddress.getAllByName(host).toList() } catch (e: Exception) { emptyList() }
        val ip = (all.firstOrNull { it is java.net.Inet4Address } ?: all.firstOrNull())?.hostAddress?.substringBefore('%') ?: ""
        if (ip.isEmpty()) { if (n.dialIp.isEmpty()) throw Exception("Could not find the server's address (DNS)"); return }
        n.dialIp = ip
        Core.log("Server address found")
    }

    /** Stop Xray, but never wait longer than [maxMs] for it. false = it is still closing (it goes on
     *  closing in the background; the caller must not use it again). */
    private fun stopCore(c: CoreController?, maxMs: Long = 4000): Boolean {
        c ?: return true
        val t = Thread { try { c.stopLoop() } catch (e: Throwable) { } }.apply { isDaemon = true; start() }
        try { t.join(maxMs) } catch (e: InterruptedException) { }
        return !t.isAlive
    }

    @Volatile private var expChecking = false
    @Volatile private var nextExpCheck = 0L

    /** Locked config with an end date: ask the internet for the real time (through the tunnel)
     *  right after connecting and then every 30 minutes, and disconnect once it has expired. */
    private fun watchExpiry(g: Int, n: Node) {
        val lk = n.lock ?: return
        if (lk.optLong("exp", 0) <= 0 || expChecking) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < nextExpCheck) return
        expChecking = true
        nextExpCheck = now + 30 * 60_000L
        Thread {
            try {
                if (!TrustedClock.sync(this) && alive(g)) { Thread.sleep(5000); if (alive(g)) TrustedClock.sync(this) }
                if (!alive(g)) return@Thread
                Lock.expiryWhy(this, lk)?.let { why -> Core.log("Locked: $why"); if (alive(g)) shutdown(null, retry = false) }
            } catch (e: Throwable) { } finally { expChecking = false }
        }.start()
    }

    /** false = stopped meanwhile, nothing was shown. */
    private fun connected(g: Int, n: Node, c: CoreController? = null): Boolean {
        synchronized(lock) { if (!alive(g)) return false; if (c != null) Core.running = c; quietJob = null; Core.go(Core.ON) }
        nextExpCheck = 0L; watchExpiry(g, n)
        Core.log("VPN service started")
        Core.log("Connected")
        if (Store.flag(this, "share", false) && n.type == "ovpn") Core.log("Proxy tethering works with Xray / SSH configs, not OpenVPN")
        if (Store.flag(this, "share", false) && n.type != "ovpn" && !Core.tetherSkip) {
            val ips = Core.hotspotIps()
            if (ips.isEmpty()) Core.log("Proxy tethering on: turn on the hotspot, then see Settings → Proxy tethering")
            else {
                val socksPort = Core.tetherSocks
                val httpPort = Core.tetherHttp
                Core.log("Proxy tethering enabled")
                for (ip in ips) {
                    Core.log("Proxy tethering · Type: HTTP, Address: " + ip + ":" + httpPort)
                    Core.log("Proxy tethering · Type: SOCKS, Address: " + ip + ":" + socksPort)
                }
                Core.log("Proxy tethering · no password needed on the hotspot")
            }
        }
        Core.log("Checking UDP support...")
        val h = helper
        if (h != null && (n.type == "ssh" || n.type == "socks")) {
            // Real udpgw probe off the connect path: opens 127.0.0.1:<udpgw port> on
            // the server and round-trips a DNS datagram before claiming UDP works.
            Thread {
                val line = try { h.probeUdp() } catch (e: Exception) { null }
                Core.log(line ?: SshLog.udpInfo(n.type, n.net))
            }.apply { isDaemon = true }.start()
        } else Core.log(SshLog.udpInfo(n.type, n.net))
        cardIf(g, "Connected")
        QuickTile.refresh(this)
        RexWidget.refresh(this)
        return true
    }

    /** Apps that use the VPN: all but this app (its engines go out directly), or the per-app choice. */
    private fun apps(b: Builder) {
        val mode = Store.str(this, "apps_mode", "off")
        val apps = Store.selectedApps(Store.str(this, "apps", ""), packageName)
        if (mode == "only") {
            // Empty selection is refused in session() before this; never fall back to all apps here.
            var added = 0
            for (a in apps) try { b.addAllowedApplication(a); added++ } catch (e: Exception) { }
            // None of the chosen apps is installed any more: Android would then tunnel EVERY app
            // (ReX VPN itself too, a loop). Refuse instead.
            if (added == 0) throw Fatal("Per-app proxy: none of the selected apps is installed. Choose apps in Settings, or set per-app proxy to Off.")
        }
        else {
            b.addDisallowedApplication(packageName)
            if (mode == "bypass") for (a in apps) try { b.addDisallowedApplication(a) } catch (e: Exception) { }
        }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        b.setConfigureIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
    }

    private fun establishXray(n: Node): ParcelFileDescriptor {
        Core.log("Preparing VPN routes")
        Core.log("VPN routes: 0.0.0.0/0, ::/0 · MTU " + Core.mtu(this) + " · DNS " + Core.dns(this).joinToString(", "))
        val b = Builder()
        b.setSession(n.name.ifEmpty { "ReX VPN" })
        b.setMtu(Core.mtu(this))
        b.addAddress("10.10.14.1", 30)
        b.addRoute("0.0.0.0", 0)
        // IPv6 always enters the TUN: with IPv6 on it is tunnelled, with it off Xray has no IPv6
        // outbound for it (UseIPv4), so it is blocked instead of leaking around the VPN.
        b.addAddress("fd66:6:6::1", 126); b.addRoute("::", 0)
        for (d in Core.tunDns(n.type, Core.dns(this))) try { b.addDnsServer(d) } catch (e: Exception) { }
        apps(b)
        return b.establish() ?: throw Exception("Android did not give a VPN interface")
    }

    /** Start the local helper once and return its SOCKS port. The helper is known to the session before
     *  it starts, so a disconnect in the middle stops it too. */
    private fun helperUp(g: Int, n: Node): Int {
        if (!alive(g)) throw Stopped()
        val h = Helper.of(this, n) ?: throw Fatal("unknown type")
        synchronized(lock) { if (!alive(g)) throw Stopped(); helper = h }
        try {
            h.start()
            if (!alive(g)) { h.stop(); throw Stopped() }
            return h.port
        } catch (e: Stopped) { throw e
        } catch (e: Exception) {
            h.stop()
            if (!alive(g)) throw Stopped()
            val m = e.message ?: e.javaClass.simpleName
            if (AuthFail.isAuth(m) || m.contains("missing") || m.contains("public key", true)) throw Fatal(m)
            throw e   // no extra tries in here: "Reconnect tries 10" means 10, not 30
        }
    }

    // ---------------------------------------------------------------- OpenVPN

    /** Why this app itself refused to make the VPN interface (App filter without an installed app). */
    @Volatile private var ovRefused: String? = null

    private fun ovpnUp(g: Int, n: Node) {
        val o = Ovpn(this, n, { s -> openOvpnTun(g, n, s) }, { fd -> protect(fd) }) { st ->
            when (st) {
                "CONNECTED" -> { ovDownAt = 0L; if (alive(g) && Core.state != Core.ON) connected(g, n) }
                // the VPN interface stays: shown as "Reconnecting…" only when it takes long (see supervise)
                "RECONNECTING" -> if (alive(g)) { if (ovDownAt == 0L) ovDownAt = System.currentTimeMillis(); if (Core.state != Core.ON) cardIf(g, "Reconnecting…") }
                "LOST" -> if (alive(g)) events.offer("engine")
                // Login refused although it worked before (the server still counts the old session, or the
                // password was changed): a few more tries with a pause, then it stops (see reconnect).
                "AUTHFAIL" -> if (alive(g)) events.offer("engine")
            }
        }
        ovDownAt = 0L; ovRefused = null
        synchronized(lock) { if (!alive(g)) throw Stopped(); ovpn = o }
        try { o.start() } catch (e: Exception) {
            o.stop()
            if (!alive(g)) throw Stopped()
            val m = e.message ?: "OpenVPN failed"
            if (AuthFail.isAuth(m) || m.contains("missing") || m.contains("not supported") || m.contains("Options error") || m.contains("needs a username")) throw Fatal(m)
            ovRefused?.let { throw Fatal(it) }
            throw e
        }
        if (!alive(g)) { o.stop(); throw Stopped() }
        if (Core.state != Core.ON && !connected(g, n)) { o.stop(); throw Stopped() }
    }

    /** OpenVPN asks for the VPN interface with its address, routes and DNS: make it, close the old one after. */
    private fun openOvpnTun(g: Int, n: Node, s: Ovpn.Spec): ParcelFileDescriptor? {
        if (synchronized(lock) { tun == null }) {
            // In the first moment of a new VPN Android asks its DNS server AROUND the VPN, keeps that connection and
            // then waits for it: "connected", but no website opens. So the VPN starts with a DNS address that exists
            // nowhere, and gets the real servers when Android has the VPN fully in place.
            ovpnTun(g, n, s, true) ?: return null
            waitVpnThere(g)
        }
        return ovpnTun(g, n, s, false)
    }

    /** Until Android lists the new VPN (2 s at most). */
    private fun waitVpnThere(g: Int) {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val t0 = android.os.SystemClock.elapsedRealtime()
        while (alive(g) && android.os.SystemClock.elapsedRealtime() - t0 < 2000) {
            @Suppress("DEPRECATION")
            if (try { cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true } } catch (e: Exception) { true }) break
            Thread.sleep(50)
        }
        if (alive(g)) Thread.sleep(400)   // its routes and rules come right after it
    }

    private fun ovDns(s: Ovpn.Spec) = Core.ovpnDns(s.dns, Core.dns(this), Core.dnsChosen(this), Ovpn.allTraffic(s))

    private fun ovpnTun(g: Int, n: Node, s: Ovpn.Spec, first: Boolean): ParcelFileDescriptor? = synchronized(lock) {
        if (!alive(g)) return null
        try {
            if (!first) {
                Core.log("Preparing VPN routes")
                Core.log(SshLog.customDns(ovDns(s)))
            }
            val b = Builder()
            b.setSession(n.name.ifEmpty { "ReX VPN" })
            b.setMtu(s.mtu.coerceIn(1280, 1500))
            b.addAddress(s.ip, s.prefix)
            if (s.ip6.isNotEmpty()) try { b.addAddress(s.ip6, s.prefix6) } catch (e: Exception) { }
            else try { b.addAddress("fd66:6:6::1", 126); b.addRoute("::", 0) } catch (e: Exception) { }   // no IPv6 from the server: block it, do not leak it
            val whole = s.routes.ifEmpty { listOf("0.0.0.0" to 0) }
            val cut = Ovpn.around(whole, s.beside)
            if (s.beside.isNotEmpty() && !first) Core.log(if (cut == null) "The config keeps too much out of the VPN (" + s.beside.size + " routes): all of it stays in the VPN"
                else "These addresses go out beside the VPN, as the config says: " + s.beside.take(5).joinToString(", ") { it.first + "/" + it.second } + if (s.beside.size > 5) " and " + (s.beside.size - 5) + " more" else "")
            for ((a, p) in cut ?: whole) try { b.addRoute(a, p) } catch (e: Exception) { Core.log("OpenVPN: route $a/$p skipped") }
            for ((a, p) in s.routes6) try { b.addRoute(a, p) } catch (e: Exception) { }
            val all = Ovpn.allTraffic(s); if (!first) Core.partly = !all || cut != null && Ovpn.muchBeside(s)
            if (all && s.ip6.isNotEmpty()) try { b.addRoute("::", 0) } catch (e: Exception) { }   // an IPv6 address but no way for all IPv6: it stays in the VPN, never beside it
            if (!all && !first) {
                Core.log("Note: this OpenVPN server takes only some addresses into the VPN. Everything else goes out directly")
                // its own DNS server is reached through the VPN too, also when it did not send a route for it
                for (d in ovDns(s)) if (Core.inside(d)) try { b.addRoute(d, if (d.contains(':')) 128 else 32) } catch (e: Exception) { }
                    else Core.log("Note: the server gives $d as DNS. Websites' names are asked there directly, like everything else outside the VPN")
            }
            for (d in if (first) listOf(Core.TUN_DNS) else ovDns(s)) try { b.addDnsServer(d) } catch (e: Exception) { }
            if (s.domain.isNotEmpty()) try { b.addSearchDomain(s.domain) } catch (e: Exception) { }
            apps(b)
            val fd = b.establish() ?: return null
            val old = tun
            tun = fd
            try { old?.close() } catch (e: Exception) { }
            dropHeld()
            if (!first) Core.log("VPN address " + s.ip + "/" + s.prefix + " · DNS " + ovDns(s).joinToString(", "))
            fd
        } catch (e: Fatal) { ovRefused = e.message ?: "VPN interface refused"; null
        } catch (e: Exception) { Core.log("OpenVPN: VPN interface: " + (e.message ?: "error")); null }
    }

    // ---------------------------------------------------------------- staying connected

    /**
     * Connected: every 3 s check the engine, every 15 s a small request through the tunnel. Wi-Fi ↔ mobile data and
     * a dead link are handled here: reconnect in seconds instead of hanging until the app is cleared.
     */
    private fun supervise(g: Int, n0: Node, firstPingOk: Boolean = true) {
        var n = n0
        var k = 0; var fails = 0
        // Reconnects in a row after which the server never answered once: a dead server ends
        // after "Reconnect tries" instead of reconnecting forever.
        var deadRounds = 0
        var answered = firstPingOk
        worked = firstPingOk
        var engineLost = false   // the engine itself ended
        fun again(why: String): Boolean {
            if (!answered) deadRounds++ else deadRounds = 0
            answered = false
            // "Reconnect tries" is for a server that never answered. A connection that worked goes on trying.
            if (!worked && RetryWait.exhausted(deadRounds, RetryWait.max(this))) {
                shutdown("The server did not answer after $deadRounds reconnects. Tap connect to try again (Settings → Reconnect tries).", retry = false)
                return false
            }
            n = freshNode(n) ?: run { shutdown("The config was removed (subscription refresh): choose another one", retry = false); return false }
            reconnect(g, n, why, quiet = true)
            engineLost = false
            events.removeIf { it == "engine" }
            return alive(g)
        }
        var netAt = 0L; var rxSeen = 0L
        var ovWakeAt = 0L; var ovRx = 0L; var ovTx = 0L
        while (alive(g)) {
            val ev = events.poll(Battery.pollSecs(screenOn()), TimeUnit.SECONDS)   // events still wake it at once
            if (!alive(g)) return
            if (Core.state == Core.ON && hasNet) { watchExpiry(g, n); SubSync.autoAll(this) }   // auto update: looks at most every 10 minutes
            when (ev) {
                // Without internet the VPN stays on ("Connected"), like the phone's own VPN: nothing leaks, and
                // nothing is restarted for it. It goes on by itself when the internet is back.
                "lost" -> {
                    if (hasNet) continue   // old news: already back
                    fails = 0; ovWakeAt = 0
                    if (Core.state != Core.ON) cardIf(g, "Waiting for internet…")
                    continue
                }
                "net" -> {
                    Thread.sleep(1000); events.removeIf { it == "net" }
                    if (!alive(g)) return
                    if (!hasNet) continue
                    netAt = System.currentTimeMillis(); ovWakeAt = 0; fails = 0
                    // A clean start on the new network, for every kind of config: about a second. Connections of the
                    // old network would hang in the apps until they give up by themselves.
                    val o0 = ovpn
                    if (!alive(g)) return
                    if (!hasNet) continue   // gone again meanwhile
                    if (!Core.auto(this)) { shutdown("Network changed and auto reconnect is off: disconnected"); return }
                    if (o0 != null && o0.alive && !engineLost) { Core.log("Network changed: OpenVPN moves to it"); o0.networkChange(); continue }
                    if (!again("Network changed, reconnecting…")) return; fails = 0; continue
                }
                "restart" -> { freshTun = true; Core.pendingApply = false
                    n = freshNode(n) ?: run { shutdown("The config was removed (subscription refresh): choose another one", retry = false); return }
                    reconnect(g, n, "Reconnecting with the new settings…"); fails = 0; continue }
                "wake" -> {
                    if (!Core.auto(this) || Core.state != Core.ON || !online()) continue
                    val h0 = helper; val o0 = ovpn
                    val dead = when {
                        // reconnecting by itself since a moment: let it
                        o0 != null -> !o0.alive || (!o0.connected && System.currentTimeMillis() - ovDownAt > QUIET_MS)
                        h0 != null && !h0.alive -> true
                        else -> { val rx = received(); !answers(g, 6_000L) && hasNet && received() - rx < 2_000L }
                    }
                    if (dead && alive(g)) { if (!again("Phone woke up, connection was lost: reconnecting…")) return; fails = 0 }
                    // OpenVPN says it is connected: watch it for a moment instead of restarting a good connection
                    else if (o0 != null) { ovWakeAt = System.currentTimeMillis(); ovRx = o0.rx; ovTx = o0.tx }
                    continue
                }
                "engine" -> engineLost = true   // handled below, once there is internet
            }
            if (!online()) {   // a restart could only fail and use up the tries
                fails = 0
                if (offlineLong()) releaseWakeLock()   // nothing to do until the network is back: let the phone sleep
                continue
            }
            val h = helper; val o = ovpn
            // OpenVPN has no health ping: being connected is its answer. Without this every reconnect of a
            // long session was counted, and the tenth one ended a VPN that worked.
            if (o != null && o.connected) { answered = true; worked = true; deadRounds = 0 }
            else if (Core.rxSpeed > 0) { answered = true; worked = true; deadRounds = 0; if (Core.rxSpeed > 8_000) noReply(false) }
            if (o != null && ovWakeAt > 0) when (ovpnAfterWake(System.currentTimeMillis() - ovWakeAt, o.rx - ovRx, o.tx - ovTx)) {
                1 -> ovWakeAt = 0
                2 -> { ovWakeAt = 0; Core.log("Phone woke up, OpenVPN gets no answer: reconnecting"); o.networkChange(); continue }
            }
            // OpenVPN reconnects by itself: say so only when it takes long
            if (o != null && o.alive && !o.connected && ovDownAt > 0 && Core.state == Core.ON &&
                System.currentTimeMillis() - maxOf(ovDownAt, netAt) > QUIET_MS) goIf(g, Core.CONNECTING, "Reconnecting…")
            if (engineLost || (h != null && !h.alive) || (o != null && !o.alive)) {
                if (Core.auto(this)) { h?.lineDead(); if (!again("Connection lost, reconnecting…")) return }
                else { shutdown("Connection lost and auto reconnect is off: disconnected"); return }
                fails = 0; continue
            }
            // Shown as "Connecting…" (network blip / waiting for internet) while traffic flows
            // again or the server answers: show Connected, not a stuck Connecting.
            if (Core.state == Core.CONNECTING && hasNet && alive(g) && (Core.rxSpeed > 0 || (o == null && Core.tunnelUp(this, 5000)) || (o != null && o.connected))) {
                answered = true; worked = true; deadRounds = 0
                goIf(g, Core.ON, "Connected"); QuickTile.refresh(this); RexWidget.refresh(this)
                continue
            }
            if (o == null && (Core.auto(this) || Core.noReply) && ++k >= (if (Core.noReply && screenOn()) 2 else Battery.healthEvery(screenOn(), fails > 0)) && Core.state == Core.ON && !pinging) {
                k = 0
                if (Battery.lives(screenOn(), Core.sessRx - rxSeen) || Core.tunnelUp(this, patience(n))) { fails = 0; answered = true; worked = true; deadRounds = 0; noReply(false) }
                else {
                    fails++
                    if (fails >= 2 && hasNet && Core.sessRx - rxSeen < 2_000L && alive(g)) noReply(true)
                    if (deadLine(fails, Core.sessRx - rxSeen) && hasNet && Core.auto(this)) { h?.lineDead(); if (!again("No reply from the server, reconnecting…")) return; fails = 0 }
                }
                rxSeen = Core.sessRx
            }
        }
    }

    /** How long a restart by itself may take before the screen says "Reconnecting…". */
    private val QUIET_MS = 12_000L
    /** A login that worked in this session is refused on a reconnect: this many more tries. */
    private val AUTH_TRIES = 5
    /** This session carried data once: from then on only the user (or a refused login) ends it. */
    @Volatile private var worked = false
    /** The restart that is not shown yet (null = none). Changed only under [lock]. */
    private var quietJob: Any? = null

    /** Start the engines again. [quiet] = the app does this by itself: the VPN stays "Connected" (its interface
     *  is there all the time, nothing leaks) unless it takes longer than [QUIET_MS]. */
    private fun reconnect(g: Int, n0: Node, why: String, quiet: Boolean = false) {
        var n = n0
        Core.log(why)
        val job = Any()
        val t0 = android.os.SystemClock.elapsedRealtime()
        fun show() {
            val now = synchronized(lock) {
                if (quietJob !== job || !alive(g) || !hasNet) false
                else { quietJob = null; Core.go(Core.CONNECTING); true }
            }
            if (now) { cardIf(g, "Reconnecting…"); RexWidget.refresh(this); QuickTile.refresh(this) }
        }
        synchronized(lock) { quietJob = job }
        if (quiet && Core.state == Core.ON) Core.main.postDelayed({ show() }, QUIET_MS)
        else {
            synchronized(lock) { quietJob = null }
            if (!goIf(g, Core.CONNECTING, "Reconnecting…")) return
            RexWidget.refresh(this); QuickTile.refresh(this)
        }
        var t = 0; var refused = 0
        while (alive(g)) {
            stopEngines()
            events.removeIf { it != "restart" }   // news from before this start: it uses the network of now
            if (restartAsked()) { t = 0; n = freshNode(n) ?: run { shutdown("The config was removed (subscription refresh): choose another one", retry = false); return } }
            try {
                connectOnce(g, n); acquireWakeLock()
                synchronized(lock) { if (quietJob === job) quietJob = null }   // up again: nothing to show
                Core.log("Reconnected"); return
            }
            catch (e: Stopped) { return }
            catch (e: Throwable) {
                if (!alive(g)) return
                t++
                val rm = e.message ?: ""
                val wait = if (worked) againWait(RetryWait.ms(this), t) else RetryWait.ms(this)
                // This login worked before: a server with a device limit can refuse it while it still counts
                // the old session. Not at once "wrong password".
                val again = quiet && AuthFail.isAuth(rm) && refused < AUTH_TRIES
                if (e is Fatal && !again) { Core.log(if (AuthFail.isAuth(rm)) rm else "Reconnect failed: $rm"); shutdown(null, retry = false); return }
                // No internet: wait for it, this try does not count (the VPN used to end after 10 of them)
                if (!online()) { stopEngines(); if (!waitOnline(g)) return; t = 0; continue }
                if (android.os.SystemClock.elapsedRealtime() - t0 > QUIET_MS) show()
                if (again) {
                    refused++; t--
                    Core.log("Reconnect: the server refused the login, maybe the old session is still open there · again in 10 s ($refused of $AUTH_TRIES)")
                    stopEngines()
                    if (!pause(g, 10_000)) return
                    continue
                }
                if (!worked && RetryWait.exhausted(t, RetryWait.max(this))) {
                    Core.log(if (AuthFail.isAuth(rm)) rm else "Reconnect failed: $rm")
                    shutdown("Could not reconnect after $t tries. Tap connect to try again (Settings → Reconnect tries).", retry = false); return
                }
                Core.log(if (AuthFail.isAuth(rm)) rm else "Reconnect failed: " + rm + " · again in ${wait / 1000} s (try $t)")
                if (!pause(g, wait, wakeOnNet = true)) return
                events.removeIf { it == "net" || it == "wake" }
            }
        }
    }

    @Volatile private var hasNet = true
    @Volatile private var lostAt = 0L
    /** OpenVPN is reconnecting by itself since then (0 = it is connected). */
    @Volatile private var ovDownAt = 0L

    /** Internet there? */
    private fun online(): Boolean {
        return hasNet   // kept right by watchNetwork and watchPhone
    }
    /** Without internet for more than 15 minutes. */
    private fun offlineLong() = !hasNet && android.os.SystemClock.elapsedRealtime() - lostAt > 15 * 60_000

    /** Wait until there is internet. false = the session ended meanwhile. */
    private fun waitOnline(g: Int): Boolean {
        Core.log("No internet: waiting for it…")
        if (Core.state != Core.ON) cardIf(g, "Waiting for internet…")
        while (alive(g) && !online()) { if (offlineLong()) releaseWakeLock(); Thread.sleep(500) }
        if (!alive(g)) return false
        acquireWakeLock()
        if (Core.state != Core.ON) cardIf(g, "Connecting…")
        Thread.sleep(1000)   // the network needs a moment before it carries data
        return alive(g)
    }

    /** Bytes that came in through the config so far. The meter reads and clears the counters, so its sum is the only one. */
    private fun received(): Long = Core.sessRx

    /** Does the running tunnel answer within [ms]? Several short tries. */
    private fun answers(g: Int, ms: Long): Boolean {
        val t0 = android.os.SystemClock.elapsedRealtime()
        while (alive(g) && hasNet && android.os.SystemClock.elapsedRealtime() - t0 < ms) {
            if (Core.tunnelUp(this, 5000)) return alive(g)   // the other page too: a wrong "Ping test URL" is no dead tunnel
            Thread.sleep(300)
        }
        return false
    }

    private var screenRx: android.content.BroadcastReceiver? = null

    /** Screen on again: look at once if the tunnel still answers, it may have died while the phone was locked. */
    private fun watchScreen(g: Int) {
        unwatchScreen()
        var off = 0L
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (!alive(g)) return
                when (i.action) {
                    Intent.ACTION_SCREEN_OFF -> off = System.currentTimeMillis()
                    Intent.ACTION_SCREEN_ON -> { if (off > 0 && System.currentTimeMillis() - off > 5_000 && "wake" !in events) events.offer("wake"); off = 0
                        if (Core.state == Core.ON) Thread { try { notifySpeed() } catch (e: Throwable) { } }.start() }   // the card is right at once
                }
            }
        }
        try {
            val f = android.content.IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(r, f)
            screenRx = r
        } catch (e: Exception) { }
    }

    private fun unwatchScreen() {
        val r = screenRx ?: return
        screenRx = null
        try { unregisterReceiver(r) } catch (e: Exception) { }
    }

    @Volatile private var netLost = false   // the phone was without internet: the next network counts as a change
    @Volatile private var netId = ""
    private var netKey = ""
    private var netAddrs = setOf<String>()

    /** The internet is gone / back. Called by Android's news and by our own look every 2 s ([watchPhone]):
     *  whoever sees it first. */
    private fun netGone(g: Int) {
        synchronized(netLock) {
            if (!alive(g) || !hasNet) return
            hasNet = false; netLost = true; netKey = ""; lostAt = android.os.SystemClock.elapsedRealtime()
        }
        Core.log("Connection lost: no internet. The VPN stays on and goes on when it is back")
        try { setUnderlyingNetworks(null) } catch (e: Exception) { }
        events.offer("lost")
        notifyNow()
    }
    private fun netUp(g: Int, net: Network) {
        val id = net.toString()
        val news = synchronized(netLock) {
            if (!alive(g)) return
            val back = !hasNet || netLost
            val other = netId.isNotEmpty() && netId != id
            hasNet = true; netLost = false; netId = id
            if (back || other) netKey = ""
            if (back) 1 else if (other) 2 else 0
        }
        try { setUnderlyingNetworks(arrayOf(net)) } catch (e: Exception) { }
        if (news == 0) return
        synchronized(lock) { if (alive(g)) acquireWakeLock() }   // it was let go during a long time without internet
        Core.log(if (news == 1) "Internet is back" else "Network changed")
        events.offer("net")
        notifyNow()
    }
    private val netLock = Any()

    /**
     * Wi-Fi ↔ mobile data, and no internet at all. Asks for the phone's best REAL network (never a VPN).
     * The "default network" news that was used before is about the VPN itself on many phones, so a lost
     * connection was never noticed: the VPN tried to reach the server without internet until it gave up.
     */
    private fun watchNetwork(g: Int) {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        unwatchNetwork()
        synchronized(netLock) { hasNet = realNet() != null; netLost = !hasNet; lostAt = 0L; netId = ""; netKey = ""; netAddrs = setOf() }
        Core.noNet = !hasNet
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(net: Network) { netUp(g, net) }
            override fun onLinkPropertiesChanged(net: Network, lp: android.net.LinkProperties) {
                // Android also reports small updates of the same network: only a different interface or address counts.
                // IPv6 addresses count too: on IPv6-only mobile data the IPv4 list is empty and a change was never seen.
                val key = net.toString() + " " + (lp.interfaceName ?: "")
                val now = lp.linkAddresses.map { it.address }.filter { !it.isLinkLocalAddress }.mapNotNull { it.hostAddress }.toSet()
                val real = synchronized(netLock) {
                    if (!alive(g) || net.toString() != netId) return
                    NetRule.changed(netKey, netAddrs, key, now).also { netKey = key; netAddrs = now }
                }
                if (real) { Core.log("Network changed (" + (lp.interfaceName ?: "?") + ")"); events.offer("net") }
            }
            override fun onLost(net: Network) { if (realNet() == null) netGone(g) }
        }
        val want = android.net.NetworkRequest.Builder()   // "not a VPN" is part of every new request
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        try {
            if (Build.VERSION.SDK_INT >= 31) cm.registerBestMatchingNetworkCallback(want, cb, Core.main)
            else if (Build.VERSION.SDK_INT >= 28) cm.requestNetwork(want, cb)
            else cm.registerDefaultNetworkCallback(cb)
            netCb = cb
        } catch (e: Exception) { Core.log("Network news not available (" + e.javaClass.simpleName + "): looking every 2 s instead") }
    }

    /** A real network of the phone with internet (never a VPN), null = none. */
    @Suppress("DEPRECATION")
    private fun realNet(): Network? {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.allNetworks.firstOrNull { x -> cm.getNetworkCapabilities(x)?.let {
            it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
                !it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) } == true }
    }

    /** "No internet" on the card (or gone from it) at once, not with the next speed line. */
    private fun notifyNow() { Core.noNet = !hasNet; RexWidget.refresh(this); QuickTile.refresh(this); Thread { try { if (Core.state == Core.ON) notifySpeed() } catch (e: Throwable) { } }.apply { isDaemon = true }.start() }

    /** Every 2 s: is there a network, and did the phone let us run? Some phones stop apps a few seconds after the screen goes off, also a connected VPN. That can only be seen
     *  afterwards: a 2 s wait that took much longer. Say it in the log, and look at the tunnel at once. */
    private fun watchPhone(g: Int) {
        Thread {
            var told = 0; var none = 0
            while (alive(g)) {
                val t0 = android.os.SystemClock.elapsedRealtime()
                val wait = Battery.phoneMs(screenOn())
                try { Thread.sleep(wait) } catch (e: InterruptedException) { return@Thread }
                val s = frozenSecs(wait, android.os.SystemClock.elapsedRealtime() - t0)
                if (!alive(g)) return@Thread
                // Android's network news can be missing or late: look ourselves too (two looks in a row = really gone)
                try {
                    val net = realNet()
                    if (net == null) { if (++none >= 2) netGone(g) } else { none = 0; if (!hasNet) netUp(g, net) }
                } catch (e: Exception) { }
                if (s == 0 || (!hasNet && offlineLong())) continue
                if (told++ < 20) Core.log("The phone stopped ReX VPN for $s s (its battery saver). Settings → Battery optimization → Allow")
                if ("wake" !in events) events.offer("wake")
            }
        }.apply { isDaemon = true }.start()
    }

    private fun unwatchNetwork() {
        val cb = netCb ?: return
        netCb = null
        try { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(cb) } catch (e: Exception) { }
    }

    /** Stop the engines of the current try (the VPN interface stays, so apps do not leak to the open internet). */
    private fun stopEngines() {
        var h: Helper? = null; var o: Ovpn? = null
        synchronized(lock) { h = helper; helper = null; o = ovpn; ovpn = null }
        try { h?.stop() } catch (e: Throwable) { }
        try { o?.stop() } catch (e: Throwable) { }
        Core.running = null
        val c = synchronized(lock) { core }
        if (!stopCore(c)) synchronized(lock) { if (core === c) core = null }   // stuck: the next try gets a new one
    }

    // ---------------------------------------------------------------- traffic

    @Volatile private var profId = ""
    @Volatile private var pinging = false
    private var savedBytes = 0L
    // Daily usage history bookkeeping (deltas since the last save)
    private var savedRx = 0L; private var savedTx = 0L
    private var onSec = 0L; private var savedOnSec = 0L
    private var contSec = 0L; private var histPeak = 0L

    /** Every second: speed and data of what your apps send through the config (Xray's own counters, or OpenVPN's). */
    private fun meter(g: Int) {
        savedBytes = 0; savedRx = 0; savedTx = 0; onSec = 0; savedOnSec = 0; contSec = 0; histPeak = 0
        Core.sessRx = 0; Core.sessTx = 0; Core.histSavedRx = 0; Core.histSavedTx = 0; peak = 1
        Core.sessNo++; Core.changed()
        try { core?.queryAllOutboundTrafficStats() } catch (e: Throwable) { }   // start from zero
        Thread {
            var k = 0
            var orx = -1L; var otx = -1L
            while (alive(g)) {
                val awake = screenOn()
                val secs = Battery.meterSecs(awake)
                Thread.sleep(secs * 1000L)
                if (!alive(g)) break
                var r = 0L; var t = 0L; var dr = 0L; var dt = 0L
                val o = ovpn
                if (o != null) {
                    // counters restart on an OpenVPN reconnect: a step back is not negative traffic
                    if (orx >= 0 && o.rx >= orx && o.tx >= otx) { r = o.rx - orx; t = o.tx - otx }
                    orx = o.rx; otx = o.tx
                } else {
                    orx = -1; otx = -1
                    try {
                        for (e in (core?.queryAllOutboundTrafficStats() ?: "").split(';')) {
                            val f = e.split(','); if (f.size != 3) continue
                            val v = f[2].toLongOrNull() ?: 0
                            if (f[0] == "direct") { if (f[1] == "downlink") dr += v else if (f[1] == "uplink") dt += v; continue }
                            if (!f[0].startsWith("proxy")) continue
                            if (f[1] == "downlink") r += v else if (f[1] == "uplink") t += v
                        }
                    } catch (e: Throwable) { }
                }
                if (!alive(g)) break   // a dead session's meter must not write into the next session
                Core.rxSpeed = r / secs; Core.txSpeed = t / secs; directRx = dr / secs; directTx = dt / secs
                Core.sessRx += r; Core.sessTx += t
                if ((r + t) / secs > histPeak) histPeak = (r + t) / secs
                if (Core.state == Core.ON) { onSec += secs; contSec += secs }
                else if (Core.state == Core.OFF) contSec = 0
                if (Core.state == Core.ON) notifySpeed()
                k += secs
                if (k % (if (awake) 30 else 120) < secs) saveUsage(g)   // it writes every config again: rarely while nobody looks
                if (k % 30 < secs && !Store.flag(this, "wakelock", true)) releaseWakeLock()   // switched off while connected
                if (k % 300 < secs && Core.state == Core.ON && hasNet) acquireWakeLock()   // keeps it past its 12 hours
                // live ping: ⚡ in the log (every 2 s, written to the log), or Game mode (every 4 s, shown only)
                val game = Core.game(this)
                synchronized(lock) { if (alive(g)) wifiAwake(game && awake && Core.state == Core.ON) }
                // battery: no live/game ping while the screen is off
                if (awake && (Core.live && k % 2 == 0 || game && !Core.live && k % 4 == 0) && (o == null || k % 4 == 0) && Core.state == Core.ON && !pinging) {
                    pinging = true
                    Thread {
                        val ms = if (o != null) (sessionNode?.let { Core.tcpPing(it).first } ?: -1) else Core.tunnelPing(this, 1)
                        if (alive(g)) {
                            Core.livePing = ms
                            if (ms > 0) Core.tunnelPingNews = profId to ms   // the card shows the same number
                            if (Core.live) Core.log(if (ms > 0) "[ping] Reply: status=204 time=${ms}ms" else "[ping] Request timed out")
                            Core.changed()
                        }
                        pinging = false
                    }.start()
                }
            }
        }.start()
    }

    /** The config card shows the same ping as the log: saved on the config, and the screen is told. */
    private fun cardPing(id: String, ms: Int) {
        if (id.isEmpty() || ms <= 0) return
        try { Store.editProfiles(this) { all -> all.firstOrNull { it.id == id }?.ping = ms } } catch (e: Throwable) { }
        Core.tunnelPingNews = id to ms
        Core.changed()
        RexWidget.refresh(this)
    }

    @Synchronized private fun saveUsage(g: Int = gen) {
        if (g != gen || profId.isEmpty()) return
        val total = Core.sessRx + Core.sessTx
        Store.addUsed(this, profId, Core.sessRx - savedRx, Core.sessTx - savedTx)   // ↓/↑ split for the config row
        savedBytes = total
        // Same deltas into the daily history (server/protocol split for the
        // Usage card). Locked configs record only a generic name.
        val node = shown().n
        // same-name configs stay apart in the Usage card (name + server; locked = name only)
        val server = node?.let { UsageHist.serverName(it) } ?: Core.name
        val proto = node?.label?.trim('(', ')') ?: ""
        Store.recordUsage(this, Core.sessRx - savedRx, Core.sessTx - savedTx,
            onSec - savedOnSec, contSec, histPeak, server, proto)
        savedRx = Core.sessRx; savedTx = Core.sessTx; savedOnSec = onSec
        Core.histSavedRx = savedRx; Core.histSavedTx = savedTx
    }

    private var peak = 1L
    @Volatile private var flagCodeCache: String? = null
    @Volatile private var flagForId = ""
    @Volatile private var flagVersion = 0
    @Volatile private var flagBusy = false

    /** Country code for the notification flag, by the same rule as the list ([Flags]). Null = unknown, shown as the plain globe. */
    private fun notifFlagCode(): String? {
        val sh = shown(); val prof = sh.p; val n = sh.n
        Geo.codeFromName(n?.name)?.let { return it }
        if (prof == null || n == null || n.locked || Lock.isLockedLink(prof.link)) return null
        if (flagForId == prof.id && flagVersion == Geo.version) flagCodeCache?.let { return it }
        flagVersion = Geo.version
        val host = n.frontAddr.trim(); if (host.isEmpty()) return null
        val cached = Store.geoCache(this, host)
        if (cached?.code != null || Geo.isCloudflare(host)) return Flags(this) { Store.profiles(this) }.code(prof, n).also { flagForId = prof.id; flagCodeCache = it }
        if (cached?.fresh == true) return null   // looked up, country unknown: not again every second
        if (!flagBusy && hasNet) {
            flagBusy = true
            Thread {
                try { Store.putGeoCache(this, host, Geo.lookupCode(host)) } finally { flagBusy = false }
                if (Core.state == Core.ON) { Core.subsVersion++; Core.changed(); seeExit(prof, n); notifySpeed() }
            }.start()
        }
        return null
    }

    /** Behind a CDN the address says nothing: once it is connected, the country at the other end is asked through the VPN and kept. */
    private fun seeExit(prof: Profile, n: Node) {
        val host = n.frontAddr.trim()
        if (n.type == "ovpn" || n.locked || Lock.isLockedLink(prof.link) || Geo.codeFromName(n.name) != null || !Net.tunnel() || Core.runningId != prof.id) return
        val known = Store.geoCache(this, host)?.code
        if (!Geo.isCloudflare(host) && known != Geo.CDN && !(known == null && n.type in Node.TUNNELS)) return
        val session = Core.testProxyPass; val link = Core.runningLink   // the answer counts only for the connection it was asked through
        val code = Geo.exitCode() ?: return
        if (Core.testProxyPass != session || Core.runningLink != link || Core.switching || Core.runningId != prof.id || code == Store.exitCode(this, prof.id)) return
        Store.putExitCode(this, prof.id, code)
        flagForId = ""; Core.subsVersion++   // the list reads the flags again
        Core.changed(); lastNotifKey = ""; try { notifySpeed() } catch (e: Throwable) { }
    }

    private var flagBmpKey = ""
    private var flagBmp: Bitmap? = null

    /** Small plain rectangular flag for the card's right side (Ali: plain
     *  flag, not round, no border): the flag emoji drawn as-is on a
     *  transparent rectangle — no circle clip, no disc, no ring.
     *  Cached — redrawn only when the flag changes, never per second. */
    private fun plainFlag(emoji: String): Bitmap? {
        if (emoji == flagBmpKey) flagBmp?.let { return it }
        val bmp = try {
            val w = 128; val h = 96   // rectangular, like a real flag
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val cv = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.textSize = h.toFloat()
            var glyph = emoji
            var bounds = Rect().also { p.getTextBounds(glyph, 0, glyph.length, it) }
            if (bounds.width() <= 0) {   // glyph missing on this device: globe instead
                glyph = Geo.GLOBE
                bounds = Rect().also { p.getTextBounds(glyph, 0, glyph.length, it) }
            }
            if (bounds.width() > 0 && bounds.height() > 0) {
                // Fit the whole emoji inside the rectangle (contain, never
                // cropped into a circle) and centre it.
                val scale = minOf(w.toFloat() / bounds.width(), h.toFloat() / bounds.height())
                cv.translate(w / 2f, h / 2f); cv.scale(scale, scale)
                cv.drawText(glyph, -bounds.exactCenterX(), -bounds.exactCenterY(), p)
            }
            b
        } catch (e: Throwable) { null }
        flagBmpKey = emoji; flagBmp = bmp
        return bmp
    }

    /** The notification's own card. Closed: name, two lines, flag and total. Open: name and state with the flag, then
     *  Proxy, Direct and Total in their own boxes ([open]). Text colours are set for the system's dark/light card. */
    private fun cardViews(name: String, text: String, small: Boolean = false, total: String = "", open: Boolean = false): RemoteViews {
        val rv = RemoteViews(packageName, if (small) R.layout.notif_small else R.layout.notif_wave)
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        fun c(dark: Long, light: Long) = (if (night) dark else light).toInt()
        rv.setTextViewText(R.id.n_title, name)   // the config's own name
        rv.setTextViewText(R.id.n_text, tr(text))
        rv.setTextColor(R.id.n_title, c(0xFFFFFFFF, 0xFF000000))
        rv.setTextColor(R.id.n_text, if (open) (if (hasNet) c(0xFF5EEAD4, 0xFF0B7566) else c(0xFFFCD34D, 0xFFA34700)) else c(0xFFD9D9E2, 0xFF35353F))
        if (small && total.isNotEmpty()) {
            rv.setViewVisibility(R.id.n_total, android.view.View.VISIBLE)
            rv.setTextViewText(R.id.n_total, total)
            rv.setTextColor(R.id.n_total, c(0xFFFCD79B, 0xFF7A4206))
        }
        if (open) {
            rv.setViewVisibility(R.id.n_boxes, android.view.View.VISIBLE)
            fun put(id: Int, title0: String, down: String, up: String, ink: Int, back: Int) {
                val title = tr(title0)
                val t = android.text.SpannableString("$title\n↓ $down\n↑ $up")
                t.setSpan(android.text.style.ForegroundColorSpan(ink), 0, title.length, 0)
                rv.setTextViewText(id, t); rv.setTextColor(id, c(0xFFFFFFFF, 0xFF000000)); rv.setInt(id, "setBackgroundResource", back)
            }
            put(R.id.n_proxy, "Proxy", Store.size(Core.rxSpeed) + "/s", Store.size(Core.txSpeed) + "/s", c(0xFFA6EFE2, 0xFF0B6156), if (night) R.drawable.nb_green_d else R.drawable.nb_green_l)
            put(R.id.n_direct, "Direct", Store.size(directRx) + "/s", Store.size(directTx) + "/s", c(0xFFCBC3FF, 0xFF5B26BD), if (night) R.drawable.nb_violet_d else R.drawable.nb_violet_l)
            put(R.id.n_total, "Total", Store.size(Core.sessRx), Store.size(Core.sessTx), c(0xFFFCD79B, 0xFF7A4206), if (night) R.drawable.nb_gold_d else R.drawable.nb_gold_l)
        }
        plainFlag(Geo.flag(notifFlagCode()))?.let { rv.setImageViewBitmap(R.id.n_flag, it) }
        return rv
    }
    @Volatile private var directRx = 0L
    @Volatile private var directTx = 0L

    private class Shown(val id: String, val at: Long, val rev: Int, val p: Profile?, val n: Node?, val group: String?)
    @Volatile private var shownNow: Shown? = null

    /** The config on the card: the one that RUNS (another one can be chosen in the list meanwhile). Kept until the
     *  saved configs change: reading all of them again and again cost battery and memory. */
    private fun shown(): Shown {
        val id = profId; val now = android.os.SystemClock.elapsedRealtime(); val rev = Store.rev
        shownNow?.let { if (id.isNotEmpty() && it.id == id && it.rev == rev && (it.p != null || now - it.at < 30_000)) return it }
        val p = if (id.isEmpty()) Store.selected(this) else Store.profiles(this).firstOrNull { it.id == id }
        val g = p?.group?.let { gid -> if (gid == "default") null else Store.groups(this).firstOrNull { it.id == gid }?.name }
        return Shown(id, now, rev, p, p?.node, g).also { shownNow = it }
    }

    /** "[Group] config name" (no group shown for the Default list) — the card's name line. */
    private fun nameTitle(): String {
        val g = shown().group
        val n = Core.name.ifEmpty { "ReX VPN" }
        return if (g.isNullOrEmpty()) n else "[$g] $n"
    }

    /** Flag emoji + name, for the plain (non-custom-card) notification title. */
    private fun title(): String = Geo.flag(notifFlagCode()) + "  " + nameTitle()

    @Volatile private var lastNotifKey = ""

    private fun screenOn(): Boolean = try {
        (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
    } catch (e: Throwable) { true }

    /** One at a time: an older text written after a newer one used to stay on the card. */
    private val cardLock = Any()
    private fun notifySpeed() = synchronized(cardLock) { postSpeed() }

    /** The phone went from dark to light or back: the card's letters are drawn again for the new ground. */
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        lastNotifKey = ""; try { notifySpeed() } catch (e: Throwable) { }
    }

    private fun postSpeed() {
        if (!on || !NotifGate.shouldShow(Core.state)) return
        // Battery: no notification work at all while the screen is off (the system
        // chronometer keeps the timer by itself); lastNotifKey stays stale, so the
        // first tick after screen-on reposts fresh content.
        val interactive = try {
            (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
        } catch (e: Throwable) { true }
        if (!interactive) return
        val dn = Core.rxSpeed; val up = Core.txSpeed
        val sp = maxOf(dn, up); if (sp > peak) peak = sp
        val speed = Store.flag(this, "nspeed", true)
        val net = hasNet
        val dead = net && Core.noReply
        val px = if (!net) "No internet · VPN stays on" else if (dead) "No internet through this config" else if (!speed) saySo(shown().n?.takeIf { !it.locked }?.label ?: "", false) else notifSpeedLine(tr("Proxy"), Store.size(up) + "/s", Store.size(dn) + "/s")
        val dc = if (!net) "Goes on by itself when it is back" else if (dead) "The server does not answer" else if (!speed) "" else notifSpeedLine(tr("Direct"), Store.size(directTx) + "/s", Store.size(directRx) + "/s")
        // the ping of this connection, the same number as in the app
        val sub = Core.tunnelPingNews?.takeIf { net && it.first == Core.runningId && it.second > 0 }?.let { "" + it.second + " ms" } ?: ""
        val say = if (!net) "No internet. The VPN stays on" else if (dead) "No internet through this config" else saySo(shown().n?.takeIf { !it.locked }?.label ?: "", Core.game(this))
        val t = title()
        // …and none for unchanged content.
        val key = t + "|" + px + "|" + dc + "|" + sub + "|" + say + "|" + (if (speed) Core.sessRx + Core.sessTx else 0L)
        if (!NotifGate.shouldPost(interactive, key != lastNotifKey)) return
        lastNotifKey = key
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val b = builder(t, px)
        if (sub.isNotEmpty()) b.setSubText(sub)   // header: ping; the chronometer keeps the timer
        val full = (px + "\n" + dc).trim()
        if (speed) {
            try {
                b.setStyle(Notification.DecoratedCustomViewStyle())
                    .setCustomContentView(cardViews(nameTitle(), full, small = true, total = Store.size(Core.sessRx + Core.sessTx))).setCustomBigContentView(cardViews(nameTitle(), say, open = true))
            } catch (e: Throwable) {
                b.setStyle(Notification.BigTextStyle().bigText(full))   // OEM fallback
            }
        } else b.setStyle(Notification.BigTextStyle().bigText(full))
        // Re-check right before posting: a disconnect that landed while this
        // card was being built must not leave a standing notification.
        if (!on || !NotifGate.shouldShow(Core.state)) return
        nm.notify(1, b.build())
    }

    // ---------------------------------------------------------------- stop

    /**
     * Disconnect. The session ends at once (state, notification, buttons); engines and Xray are stopped on a
     * background thread, so a slow engine can never freeze the app. Every engine program is killed for sure.
     */
    private fun shutdown(why: String?, manual: Boolean = false, revoked: Boolean = false, retry: Boolean = true,
                         keepForeground: Boolean = false, beginToken: Int? = null) {
        // (The kill switch was removed: a drop always ends cleanly, no timer can start it again after STOP.)
        var t: ParcelFileDescriptor? = null; var spare: ParcelFileDescriptor? = null; var c: CoreController? = null; var h: Helper? = null; var o: Ovpn? = null
        if (beginToken != null) { switching = true; Core.switching = true }
        // Stopped by the user or for good (not a Switch): nothing may bring it back by itself.
        // Saved at once: the app can be killed the moment after STOP.
        else Core.switching = false
        synchronized(lock) {
            if (beginToken == null) Store.setFlagNow(this, "was_on", false)
            if (on) { saveUsage(); profId = "" }
            on = false
            gen++
            t = tun; tun = null; c = core; core = null; h = helper; helper = null; o = ovpn; ovpn = null
            // Switch: the old VPN interface stays until the new config has its own. Without it every app went
            // straight to the internet, with the phone's own address, for as long as the new config needed.
            if (beginToken != null) { if (t != null) { val before = held; held = t; t = before } }
            else { spare = held; held = null }
        }
        unwatchNetwork()
        unwatchScreen()
        events.clear()
        releaseWakeLock()
        wifiAwake(false)
        Core.running = null; Core.noReply = false
        Core.runningId = ""; Core.runningLink = ""
        Core.testProxyPort = 0; Core.testProxyUser = ""; Core.testProxyPass = ""
        Core.rxSpeed = 0; Core.txSpeed = 0; Core.livePing = -1
        // Session over: reason line, then the separator line once, so the next
        // connect's logs are visibly a new session. Repeated shutdowns (state
        // already OFF) add nothing; the kill-switch BLOCKED path above returns
        // earlier without a separator because that session has not ended yet.
        if (Core.state != Core.OFF) {
            // Switching: the VPN is still there until the old config has closed, so never "Not Connected".
            if (beginToken != null) { Core.pendingApply = false; Core.go(Core.CONNECTING) } else Core.go(Core.OFF)
            if (why != null) Core.log(why)
            if (beginToken == null) Core.logDisconnectSeparator()
        }
        Core.name = ""; Core.quiet = false   // the hidden words stay hidden: the engines still write a last line while they close
        if (!keepForeground) synchronized(cardLock) {
            try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Throwable) { }
            // Explicit cancel too: speed reposts use nm.notify(1), which can
            // outlive stopForeground and stand there after disconnect.
            try { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(1) } catch (e: Throwable) { }
        }
        lastNotifKey = ""
        QuickTile.refresh(this)
        RexWidget.refresh(this)
        val sid = lastStart; val before = closing
        closing = Thread {
            try { before?.join(8000) } catch (e: InterruptedException) { }
            try { h?.stop() } catch (e: Throwable) { }
            try { o?.stop() } catch (e: Throwable) { }
            stopCore(c)
            try { t?.close() } catch (e: Throwable) { }
            try { spare?.close() } catch (e: Throwable) { }
            // Switch: old engines are fully stopped now, so the new config
            // can connect without the teardown killing it. A STOP (or a
            // newer Switch) meanwhile bumps switchSeq and cancels this.
            val doBegin = beginToken != null && begin(beginToken)
            synchronized(lock) { if (beginToken != null && beginToken == switchSeq) switching = false }
            if (doBegin) return@Thread
            if (!doBegin && !on && !switching && Core.state != Core.OFF) { Core.switching = false; Core.go(Core.OFF) }
            if (!on && !switching) {
                Procs.stopAll()
                synchronized(cardLock) { if (!on) try { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(1) } catch (e: Throwable) { } }
                try { stopSelf(sid) } catch (e: Throwable) { }
            }
        }.also { it.start() }
    }

    private var channelReady = false
    /** The channel stands higher in the list than the old "silent" one, because Android opens the top
     *  notification by itself. No sound, no vibration. What the user set on the old channel is kept. */
    private fun channel(nm: NotificationManager) {
        if (channelReady) return
        val old = nm.getNotificationChannel(OLD_CH)?.importance
        val imp = if (old == null || old == NotificationManager.IMPORTANCE_LOW) NotificationManager.IMPORTANCE_DEFAULT else old
        nm.createNotificationChannel(NotificationChannel(CH, "VPN", imp).also {
            it.setShowBadge(false); it.setSound(null, null); it.enableVibration(false); it.enableLights(false) })
        if (old != null) try { nm.deleteNotificationChannel(OLD_CH) } catch (e: Exception) { }
        channelReady = true
    }

    private fun builder(title: String, text: String): Notification.Builder {
        Words.use(this)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        channel(nm)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TunService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val sw = PendingIntent.getActivity(this, 2, Intent(this, SwitchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val re = PendingIntent.getService(this, 3, Intent(this, TunService::class.java).setAction(RESTART), PendingIntent.FLAG_IMMUTABLE)
        val look = StatusLook.of(Core.state == Core.ON, hasNet && !Core.noReply, Core.game(this), text)
        val nb = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this)
        nb.setSmallIcon(look.icon).setContentTitle(title).setContentText(tr(text)).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setShowWhen(Core.state == Core.ON).setWhen(Core.since).setUsesChronometer(Core.state == Core.ON).setColor(look.color)
            .addAction(Notification.Action.Builder(null, tr("Switch"), sw).build())
            .addAction(Notification.Action.Builder(null, tr("Reconnect"), re).build())
            .addAction(Notification.Action.Builder(null, tr("Stop"), stop).build())
            .setCategory(Notification.CATEGORY_SERVICE).setLocalOnly(true)
            .setDeleteIntent(PendingIntent.getService(this, 4, Intent(this, TunService::class.java).setAction(NOTIF), PendingIntent.FLAG_IMMUTABLE))
        if (Build.VERSION.SDK_INT >= 31) nb.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return nb
    }

    private fun foreground(text: String) = synchronized(cardLock) { postForeground(text) }

    private fun postForeground(text: String) {
        val t = if (Core.name.isEmpty()) "ReX VPN" else title()
        val b = builder(t, text)
        if (Store.flag(this, "nspeed", true)) try {
            val name = if (Core.name.isEmpty()) "ReX VPN" else nameTitle()
            b.setStyle(Notification.DecoratedCustomViewStyle()).setCustomContentView(cardViews(name, text, small = true)).setCustomBigContentView(cardViews(name, text))
        } catch (e: Throwable) { }
        val n = b.build()
        lastNotifKey = ""   // the next speed line is new again
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
    }
}
