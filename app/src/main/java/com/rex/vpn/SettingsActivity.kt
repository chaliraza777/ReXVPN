package com.rex.vpn

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** Checks a typed setting before it is saved (pure, unit-tested). Null = fine. */
internal object SettingCheck {
    /** Markers (never real port ranges) for text settings that need a URL / an IP. */
    val URL = -1..-1
    val IP = -2..-2
    fun why(v: String, num: Boolean, range: IntRange?): String? {
        if (range == URL) return if ((v.startsWith("https://") || v.startsWith("http://")) && v.substringAfter("://").substringBefore('/').isNotBlank() && v.none { it.isWhitespace() }) null else "Write a link that starts with https://"
        if (range == IP) return if (Core.isIp(v)) null else "Write an IP address, like 1.1.1.1"
        if (!num || range == null) return null
        val n = v.toIntOrNull() ?: return "Write a number"
        return if (n in range) null else "Must be " + range.first + " to " + range.last
    }
}

/** Settings: general, DNS, Xray options. Changes are used on the next connect. */
class SettingsActivity : Base() {
    override val turns = true
    private lateinit var pane: LinearLayout
    private lateinit var sv: ScrollView
    /** Entrance animation only on the very first draw. Re-drawing after a
     *  toggle used to replay it on every row — the whole list flashed. */
    private var animateRows = true
    private val rulesPage by lazy { intent.getStringExtra("page") == "rules" }
    /** Side bar → App filter: only the per-app section. */
    private val appsPage by lazy { intent.getStringExtra("page") == "apps" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = pageBg()
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPaddingRelative(dp(8), dp(8), dp(8), 0)
        val back = Ico(this, "back")
        back.background = press(0x00000000, dp(20).toFloat())
        back.setOnClickListener { finish() }
        back.contentDescription = "Back"
        bar.addView(back, lp(dp(42), dp(42)))
        bar.addView(label(if (rulesPage) "Rules" else if (appsPage) "App filter" else "Settings", 18f, C.text, true))
        root.addView(bar)
        pane = LinearLayout(this)
        pane.orientation = LinearLayout.VERTICAL
        pane.setPaddingRelative(0, 0, 0, dp(110))
        sv = ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(pane)
        root.addView(sv, lp(MATCH, 0, 1f))
        val frame = android.widget.FrameLayout(this)
        frame.background = pageBg()
        root.background = null
        frame.addView(root, android.widget.FrameLayout.LayoutParams(MATCH, MATCH))
        applyBar = ApplyBar(this, frame, 0)
        frame.safeArea()
        setContentView(frame)
        draw()
    }

    private lateinit var applyBar: ApplyBar
    private val onCore: () -> Unit = { if (::applyBar.isInitialized) applyBar.sync() }
    override fun onResume() { super.onResume(); Core.listen(onCore); applyBar.sync() }
    override fun onPause() { super.onPause(); Core.unlisten(onCore) }

    /** A connection setting changed: connected = the "Reconnect to apply changes" bar (Apply reconnects). */
    private fun changedConn() { applyBar.changed() }

    /** A group of settings: its icon and name in its own colour. */
    private fun sec(t: String, icon: String, tint: Int) {
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPaddingRelative(dp(16), dp(if (pane.childCount == 0) 4 else 12), dp(16), dp(4))
        r.addView(iconBox(icon, tint, 25))
        r.addView(label(t, 13f, tint, true).also { it.setPaddingRelative(dp(8), 0, 0, 0) })
        pane.addView(r, lp(MATCH, WRAP))
    }

    /** One setting: name, one line about it, and at the right its switch ([sw]) or its value. */
    private fun row(t: String, sub: String, sw: Boolean?, value: String = "", go: () -> Unit): LinearLayout {
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.background = press(C.card, dp(15).toFloat(), C.rim, RIM)
        r.setPaddingRelative(dp(14), dp(7), dp(13), dp(8))
        r.minimumHeight = dp(46)
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.addView(label(t, 14f, C.text))
        if (sub.isNotEmpty()) c.addView(label(sub, 11f, C.muted))
        r.addView(c, lp(0, WRAP, 1f))
        if (sw != null) {
            val s = switchView(sw)
            r.tag = s
            (s.layoutParams as LinearLayout.LayoutParams).marginStart = dp(12)
            r.addView(s)
        } else if (value.isNotEmpty()) r.addView(label(value, 12.5f, C.accent, true).also {
            it.maxLines = 1; it.ellipsize = android.text.TextUtils.TruncateAt.END; it.maxWidth = dp(140) }, lp(WRAP, WRAP).also { it.marginStart = dp(12) })
        r.setOnClickListener { go() }
        pane.addView(r, lp(MATCH, WRAP).also { it.setMargins(dp(12), dp(3), dp(12), dp(3)) })
        if (animateRows) r.enterAnim()
        return r
    }

    /** Flip a flag and repaint only this row's switch. Toggles that reveal
     *  dependent rows (ToggleUi.needsRedraw) redraw quietly instead. */
    private fun flip(r: LinearLayout?, k: String, d: Boolean): Boolean {
        val v = ToggleUi.next(Store.flag(this, k, d))
        Store.setFlag(this, k, v)
        (r?.tag as? LinearLayout)?.paintSwitch(v)
        return v
    }

    /** Settings the running connection is built from: changing one reconnects at once,
     *  so the screen never shows a setting that is not in use yet. */
    private val LIVE = setOf("ipv6", "lan", "quic", "dstrat", "sniff", "mux", "frag", "frag_p", "frag_l", "frag_i", "loglevel",
        "mtu", "dns1", "dns2", "udp_up", "udp_down", "udp_pmtu", "tlstype", "sshengine", "wakelock", "testurl")
    private fun applyNow(k: String) {
        if (k in LIVE) changedConn()
    }

    private fun tog(k: String, d: Boolean, t: String, sub: String) {
        var r: LinearLayout? = null
        r = row(t, sub, Store.flag(this, k, d)) {
            flip(r, k, d)
            applyNow(k)
            if (ToggleUi.needsRedraw(k)) draw()
        }
    }

    /** Toggle row with a side effect (e.g. VPN restart), still in place. */
    private fun togRow(k: String, d: Boolean, t: String, sub: String, after: () -> Unit) {
        var r: LinearLayout? = null
        r = row(t, sub, Store.flag(this, k, d)) { flip(r, k, d); after() }
    }

    /** Text setting. [range] = allowed numbers: a wrong value is refused with a message,
     *  never saved and then silently swapped for the old/default one later. */
    private fun txt(k: String, d: String, t: String, num: Boolean = false, restart: Boolean = false, range: IntRange? = null, sub: String = "", unit: String = "",
                    show: (String) -> String = { it }) = row(t, sub, null, show(Store.str(this, k, d)) + unit) {
        val e = input(t, Store.str(this, k, d), if (num) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT)
        val dlg = Dlg(this).setTitle(t).setView(e)
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val v = e.text.toString().trim().ifEmpty { d }
                val bad = SettingCheck.why(v, num, range)
                if (bad != null) { e.error = bad; toast(bad); return@setOnClickListener }
                Store.setStr(this, k, v); if (restart) changedConn() else applyNow(k); dlg.dismiss(); draw()
            }
        }
        dlg.show()
    }

    /** Sidebar → Rules: what goes through the VPN, straight out, or nowhere. Used on the next connect (reconnects now if connected). */
    private fun drawRules() {
        pane.addView(label("Connected? Tap Apply on the bar at the bottom to use the changes.", 11f, C.muted).also { it.setPaddingRelative(dp(18), dp(6), dp(18), 0) })
        sec("Block", "shield", C.red)
        val ads = Store.flag(this, "r_ads", true)
        row("🚫 Block ads", if (!Core.hasGeo(this)) "Ad and tracker sites, on the phone. Downloads the ad list once (~2 MB)" else "Ad and tracker sites, on the phone", ads) {
            if (ads) { Store.setFlag(this, "r_ads", false); applied(); return@row }
            if (Core.hasGeo(this)) { Store.setFlag(this, "r_ads", true); applied(); return@row }
            toast("Downloading the ad list…")
            Thread {
                val err = Core.downloadGeo(this)
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    if (err != null) toast("Download failed: $err") else { Store.setFlag(this, "r_ads", true); applied() }
                }
            }.start()
        }
        togRow("r_bt", true, "🧲 Block torrent", "Torrent downloads (TCP) are blocked. Games are not affected") { changedConn() }
        list("r_block", "✋ Block these sites", "e.g. tiktok.com, example.org")
        sec("Straight out (not through the VPN)", "globe", C.blue)
        togRow("r_sa", false, "🇸🇦 Saudi sites direct", "All .sa sites and bank apps go out directly: faster, no VPN warnings") { changedConn() }
        togRow("r_pk", false, "🇵🇰 Pakistan sites direct", "All .pk sites go out directly") { changedConn() }
        list("r_direct", "↗ Direct sites", "e.g. mybank.com, 192.168.50.0/24")
        sec("Always through the VPN", "lock", C.accent)
        list("r_proxy", "🔒 VPN sites", "Wins over the rules above, e.g. a .sa site you want through the VPN")
        if (Core.hasGeo(this)) {
            sec("Lists", "log", C.gold)
            row("Update the ad list", "Download the newest list", null) {
                toast("Downloading…")
                Thread { val err = Core.downloadGeo(this); runOnUiThread { if (!isFinishing) { toast(err?.let { "Download failed: $it" } ?: "Ad list updated"); applied() } } }.start()
            }
        }
        pane.addView(label("Advanced: geosite:…, full:…, regexp:… and IP ranges work too.", 11f, C.muted).also { it.setPaddingRelative(dp(18), dp(14), dp(18), 0) })
    }

    /** A list of sites (comma or line separated), may be empty. */
    private fun list(k: String, t: String, hint: String) {
        val v = Store.str(this, k, "")
        val n = v.split(Regex("[\\s,;]+")).count { it.isNotBlank() }
        row(t, if (n == 0) hint else "$n: " + v.replace(Regex("\\s+"), " ").take(60), null) {
            val e = input(hint, v, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
            e.minLines = 3
            Dlg(this).setTitle(t).setView(e)
                .setPositiveButton("Save") { _, _ -> Store.setStr(this, k, e.text.toString().trim()); applied() }
                .setNeutralButton("Clear") { _, _ -> Store.setStr(this, k, ""); applied() }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun applied() { draw(); changedConn() }

    /** This phone's addresses on Wi-Fi / hotspot (what other devices type as the proxy). */
    private fun myIps(): List<String> = Core.hotspotIps()
    private fun pick(k: String, d: String, t: String, opts: List<String>, sub: String = "") = row(t, sub, null, Store.str(this, k, d)) {
        Dlg(this).setTitle(t).setSingleChoiceItems(opts.toTypedArray(), opts.indexOf(Store.str(this, k, d))) { di, w -> Store.setStr(this, k, opts[w]); di.dismiss(); applyNow(k); draw() }.show()
    }

    /** App list with search and checkboxes (apps that use the internet). */
    private fun pickApps() {
        toast("Loading apps…")
        Thread {
            val pm = packageManager
            val all = try {
                pm.getInstalledPackages(android.content.pm.PackageManager.GET_PERMISSIONS)
                    .filter { it.packageName != packageName && it.requestedPermissions?.contains(android.Manifest.permission.INTERNET) == true && it.applicationInfo != null }
                    .map { Triple(it.packageName, pm.getApplicationLabel(it.applicationInfo!!).toString(), (it.applicationInfo!!.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) }
                    .sortedWith(compareBy({ it.third }, { it.second.lowercase() }))
            } catch (e: Exception) { listOf() }
            runOnUiThread { if (!isFinishing) showApps(all) }
        }.start()
    }

    private val icons = HashMap<String, android.graphics.drawable.Drawable>()
    private val iconPool by lazy { java.util.concurrent.Executors.newFixedThreadPool(2) { r -> Thread(r).apply { isDaemon = true } } }

    private fun showApps(all: List<Triple<String, String, Boolean>>) {
        val chosen = Store.str(this, "apps", "").split(",").filter { it.isNotBlank() }.toMutableSet()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPaddingRelative(dp(16), dp(8), dp(16), 0)
        val q = input("Search apps")
        box.addView(q)
        val lv = android.widget.ListView(this)
        var shown = all
        val ad = object : android.widget.BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int): Any = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup?): View {
                val a = shown[position]
                // rows are used again while scrolling, and icons load in the background: no stutter
                val r = (convertView as? LinearLayout) ?: LinearLayout(this@SettingsActivity).also { r ->
                    r.gravity = Gravity.CENTER_VERTICAL
                    r.setPaddingRelative(0, dp(6), 0, dp(6))
                    r.addView(android.widget.ImageView(this@SettingsActivity), lp(dp(34), dp(34)))
                    val c = LinearLayout(this@SettingsActivity)
                    c.orientation = LinearLayout.VERTICAL
                    c.setPaddingRelative(dp(12), 0, dp(6), 0)
                    c.addView(label("", 14f, C.text)); c.addView(label("", 10f, C.muted))
                    r.addView(c, lp(0, WRAP, 1f))
                    r.addView(android.widget.CheckBox(this@SettingsActivity).also { it.isClickable = false; it.isFocusable = false })
                }
                val iv = r.getChildAt(0) as android.widget.ImageView
                val c = r.getChildAt(1) as LinearLayout
                val cb = r.getChildAt(2) as android.widget.CheckBox
                (c.getChildAt(0) as TextView).text = a.second
                (c.getChildAt(1) as TextView).text = a.first + if (a.third) " · system" else ""
                cb.isChecked = a.first in chosen
                iv.tag = a.first
                val ready = icons[a.first]
                iv.setImageDrawable(ready)
                if (ready == null) iconPool.execute {
                    val d = try { packageManager.getApplicationIcon(a.first) } catch (e: Exception) { null } ?: return@execute
                    runOnUiThread { icons[a.first] = d; if (iv.tag == a.first) iv.setImageDrawable(d) }
                }
                r.setOnClickListener { if (!chosen.add(a.first)) chosen.remove(a.first); cb.isChecked = a.first in chosen }
                return r
            }
        }
        lv.adapter = ad
        lv.divider = null
        box.addView(lv, lp(MATCH, dp(420)))
        q.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                val t = e.toString().trim().lowercase()
                shown = if (t.isEmpty()) all else all.filter { it.second.lowercase().contains(t) || it.first.contains(t) }
                ad.notifyDataSetChanged()
            }
        })
        Dlg(this).setTitle("Choose apps").setView(box)
            .setPositiveButton("Save") { _, _ -> Store.setStr(this, "apps", chosen.joinToString(",")); changedConn(); draw() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun copy(t: String) {
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("proxy", t)); toast("Copied: " + t.lineSequence().first())
    }

    private fun draw() {
        val y = if (::sv.isInitialized) sv.scrollY else 0
        pane.removeAllViews()
        if (rulesPage) drawRules() else if (appsPage) drawPerApp() else drawMain()
        animateRows = false
        if (y > 0) sv.post { sv.scrollTo(0, y) }
    }

    private fun drawPerApp() {
        if (appsPage) sec("App filter", "apps", C.blue)
        val mode = Store.str(this, "apps_mode", "off")
        val n = Store.str(this, "apps", "").split(",").count { it.isNotBlank() }
        row("Per-app mode", mapOf("off" to "All apps use the VPN", "only" to "Only selected apps use the VPN", "bypass" to "Selected apps skip the VPN")[mode] ?: "", null,
            mapOf("off" to "Off", "only" to "Only", "bypass" to "Skip")[mode] ?: "") {
            val keys = arrayOf("off", "only", "bypass")
            Dlg(this).setTitle("Per-app proxy")
                .setSingleChoiceItems(arrayOf("Off (all apps)", "Only selected apps", "Bypass selected apps"), keys.indexOf(mode).coerceAtLeast(0)) { d, w -> Store.setStr(this, "apps_mode", keys[w]); d.dismiss(); changedConn(); draw() }
                .show()
        }
        if (mode != "off") row("Choose apps", if (n == 0) "None selected" else "Apps on the list", null, n.toString()) { pickApps() }
    }

    private fun drawMain() {
        sec("Look and data", "moon", C.gold)
        row("Theme", "Pure white or pure black", null, if (C.light) "Light" else "Dark") { Store.setFlag(this, "light", !C.light); recreate() }
        row("Language", "Language of the app", null, Words.CHOICES.first { it.first == Store.str(this, "lang", "") }.second) {
            Dlg(this).setTitle("Language").setSingleChoiceItems(Words.CHOICES.map { it.second }.toTypedArray(), Words.CHOICES.indexOfFirst { it.first == Store.str(this, "lang", "") }) { d, i ->
                d.dismiss(); Store.setStr(this, "lang", Words.CHOICES[i].first); Words.use(this); recreate() }.show()
        }
        tog("nspeed", true, "Speed in notification", "Proxy, Direct, total and flag (pauses while the screen is off)")
        val used = Store.profiles(this).sumOf { it.used }
        row("Data used on all configs", "Since the last reset", null, Store.size(used)) { }
        row("Reset data usage", "Every config back to 0", null, "Reset") {
            Dlg(this).setMessage("Reset data usage of all configs?").setPositiveButton("Reset") { _, _ ->
                Store.editProfiles(this) { l -> l.forEach { it.used = 0; it.usedUp = 0; it.usedDown = 0 } }; Store.clearUsageHist(this); draw()
            }.setNegativeButton("Cancel", null).show()
        }

        sec("Connection", "power", C.green)
        tog("boot", false, "Connect on start", "Connect when the phone starts (after an app update only if it was connected)")
        togRow("game", false, "Game mode", "Low ping: short queues, Wi-Fi stays awake, Mux and Fragment off, MTU 1400, live ping") { changedConn() }
        tog("autore", true, "Auto reconnect", "After an error or a network change, or when the server stops answering. A connection that worked is never given up")
        if (Core.auto(this)) {
            pick("retry_max", "10", "Reconnect tries", listOf("10", "Unlimited"), "Only when a server never answered")
            pick("retry_wait", "3 s", "Wait between tries", listOf("3 s", "5 s", "10 s"), "Time before the next try")
        }
        tog("wakelock", true, "WakeLock", "The VPN does not drop with the screen off. Turn off to save battery")
        val free = Core.batteryFree(this)
        row("Battery optimization", if (free) "The phone lets the VPN run while it is locked" else "The phone may stop the VPN when it is locked. Tap to allow", null, if (free) "Allowed" else "Allow") {
            try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } catch (e: Exception) {
                try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (x: Exception) { }
            }
        }
        row("Always-on VPN", "Android setting: keep the VPN on, block without VPN", null, "Open") {
            try { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) } catch (e: Exception) { }
        }
        row("Quick toggle", "Add ReX VPN to the quick settings panel", null, "Add") { QuickTile.askAdd(this) { toast(it) } }

        sec("Apps and routing", "apps", C.blue)
        drawPerApp()
        tog("lan", true, "Bypass LAN", "Reach your router, printer and camera directly")
        tog("ipv6", false, "Enable IPv6", "Your server must support it. Off = IPv6 is blocked inside the VPN, never leaked")
        tog("quic", false, "Block QUIC (UDP 443)", "Apps fall back to TCP: often faster on SSH and DNS tunnels")
        pick("dstrat", "IPIfNonMatch", "Domain strategy", listOf("AsIs", "IPIfNonMatch", "IPOnDemand"), "How names are matched")

        sec("Hotspot sharing", "hot", C.gold)
        row("Proxy tethering", "Devices on your hotspot use this phone's VPN through its proxy", Store.flag(this, "share", false)) {
            Store.setFlag(this, "share", !Store.flag(this, "share", false)); changedConn(); draw()
        }
        if (Store.flag(this, "share", false)) {
            txt("socks", "10808", "SOCKS5 port", true, restart = true, range = 1024..65535, sub = "For apps with SOCKS5")
            txt("http", "10809", "HTTP proxy port", true, restart = true, range = 1024..65535, sub = "For Wi-Fi proxy settings")
            val ips = myIps()
            if (ips.isEmpty()) row("Turn on the hotspot", "No hotspot / Wi-Fi address found yet (tap to check again)", null, "Check") { draw() }
            // the ports really in use (a busy port moves to the next free one while connected)
            val on = Core.running != null && !Core.tetherSkip && Core.tetherSocks > 0
            val hp = if (on) Core.tetherHttp.toString() else Store.str(this, "http", "10809")
            val sp = if (on) Core.tetherSocks.toString() else Store.str(this, "socks", "10808")
            if (on && (hp != Store.str(this, "http", "10809") || sp != Store.str(this, "socks", "10808")))
                row("Ports moved", "Your ports were used by another app (another VPN?), so free ones are used now", null) { }
            if (Core.running != null && Core.tetherSkip)
                row("⚠ Tethering is off right now", "Its ports are busy. Close the other VPN/proxy app or change the ports, then reconnect", null) { }
            for (ip in ips) {
                val h = "$ip:$hp"; val so = "$ip:$sp"
                row("HTTP proxy", h, null, "Copy") { copy(h) }
                row("SOCKS5", so, null, "Copy") { copy(so) }
                row("Both", "For sending to the other device", null, "Copy") { copy("HTTP proxy: $h\nSOCKS5: $so") }
            }
            row("Note", "Connected? Tap Apply on the bar at the bottom after a change. Works while the VPN is connected.", null) { }
        }

        sec("Network and DNS", "globe", C.blue)
        txt("dns1", Core.DNS1, "DNS primary", range = SettingCheck.IP, sub = "Used first, with every protocol")
        txt("dns2", Core.DNS2, "DNS secondary", range = SettingCheck.IP, sub = "Used when the first fails")
        txt("mtu", "1500", "VPN MTU", true, range = 1280..1500, sub = "1280 to 1500")
        txt("testurl", "https://www.gstatic.com/generate_204", "Ping test URL", range = SettingCheck.URL, sub = "Page used to measure ping",
            show = { u -> u.substringAfter("://").substringBefore('/').removePrefix("www.") })

        sec("SSH and UDP", "key", C.accent)
        pick("sshengine", "Fast", "SSH engine", listOf("Fast", "Classic"), "Fast: more speed, lower ping. Classic: the one from before, if a server does not work")
        pick("tlstype", "Auto", "TLS type", listOf("Auto", "TLSv1.3", "TLSv1.2"), "Auto, 1.3 or 1.2")
        row("UDPGW port", "Games, voice and video over SSH and SOCKS (badvpn-udpgw on the server)", null, Core.udpgwPort(this).toString()) {
            val e = input("UDPGW port", Core.udpgwPort(this).toString(), InputType.TYPE_CLASS_NUMBER)
            Dlg(this).setTitle("UDPGW port").setView(e).ask("Save") {
                val v = e.text.toString().trim().toIntOrNull()
                if (v == null || v !in 1..65535) { toast("Port must be 1–65535"); false }
                else { Store.setStr(this, "udpgw", v.toString()); changedConn(); draw(); true }
            }
        }
        txt("udp_up", "50", "UDP Custom upload", true, range = 1..10000, sub = "Speed hint for the engine", unit = " Mbps")
        txt("udp_down", "20", "UDP Custom download", true, range = 1..10000, sub = "How fast the server may send to you. 20 Mbps = 2.5 MB/s. Set your real speed for faster downloads; higher than your real speed makes the ping jump", unit = " Mbps")
        tog("udp_pmtu", false, "Disable Path MTU discovery", "Only if UDP Custom stalls on some networks: more stable, can be slower")

        sec("Xray", "cross", C.accent)
        tog("sniff", true, "Content sniffing", "Better routing by domain name")
        tog("mux", false, "Enable Mux", "Many connections in one tunnel (not with Vision or XHTTP)")
        tog("frag", false, "Enable Fragment", "Split the TLS hello: can help on strict networks")
        if (Store.flag(this, "frag", false)) {
            txt("frag_p", "tlshello", "Fragment packets")
            txt("frag_l", "50-100", "Fragment length")
            txt("frag_i", "10-20", "Fragment interval (ms)")
        }
        pick("loglevel", "warning", "Log level", listOf("none", "error", "warning", "info", "debug"), "How much is written in Logs")

        sec("Subscriptions", "link", C.green)
        tog("sub_auto", true, "Auto update subscription", "Download them again by themselves (each one can be turned off on the Subscriptions screen)")
        if (Store.flag(this, "sub_auto", true))
            txt("sub_every", SubSync.DEFAULT_EVERY_MIN.toString(), "Update every", true, range = SubSync.EVERY_RANGE,
                sub = "" + SubSync.EVERY_RANGE.first + " to " + SubSync.EVERY_RANGE.last + " minutes", unit = " min")
        tog("all_tab", false, "All configs in Default", "Default also shows every subscription's configs, with the subscription name under each")

        sec("About and updates", "info", C.blue)
        row("ReX VPN", "github.com/chaliraza777/ReXVPN", null, try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/chaliraza777/ReXVPN"))) } catch (e: Exception) { }
        }
        row("Check for updates", "Look for a newer version on GitHub", null, "Check") { checkUpdates() }
        togRow("testupd", false, "Test updates", "Off: only public releases are offered. On: test builds too") {
            // Turning it on must offer the beta NOW, not after the 6 h throttle /
            // a day's snooze / an old skip: clear those and check straight away.
            Store.setStr(this, "upchk", "0"); Store.setStr(this, "upsnooze", "0"); Store.setStr(this, "upskip", "")
            if (Store.flag(this, "testupd", false)) checkUpdates()
        }
        row("My device ID", Lock.deviceId(this), null, "Copy") {
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("id", Lock.deviceId(this))); toast("Copied")
        }
    }

    private fun checkUpdates() {
        toast("Checking\u2026")
        Update.check(this) { info ->
            if (isFinishing) return@check
            when {
                info == null -> toast("Could not check. Look at your internet and try again")
                info.newer -> updatePopup(info,
                    onLater = { Store.setStr(this, "upsnooze", (System.currentTimeMillis() + Update.SNOOZE_MS).toString()) },
                    onSkip = { Store.setStr(this, "upskip", info.latest) })
                else -> toast("You're on the latest version (v" + info.current + ")")
            }
        }
    }
}
