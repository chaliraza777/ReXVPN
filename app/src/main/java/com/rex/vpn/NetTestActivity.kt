package com.rex.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.security.cert.X509Certificate

/**
 * Side bar → Network test: host, DNS, port, ping, SNI / TLS, DNSTT, MTU, IPv6 and UDP. Every test goes out over the phone's own
 * Wi-Fi or mobile data, also while the VPN is on. The tests themselves are in [NetTest].
 */
class NetTestActivity : Base() {
    private class Tool(val key: String, val name: String, val sub: String, val icon: String, val color: () -> Int)
    private val tools = listOf(
        Tool("all", "Test all", "every step", "check") { C.accent }, Tool("host", "Host", "HTTP, HTTPS", "globe") { C.blue }, Tool("dns", "DNS", "fastest server", "hot") { C.green },
        Tool("port", "Port", "TCP, UDP", "link") { C.gold }, Tool("ping", "Ping", "loss, jitter", "pulse") { C.accent }, Tool("tls", "SNI / TLS", "certificate", "lock") { C.blue },
        Tool("dnstt", "DNSTT", "resolvers", "tile") { C.gold }, Tool("mtu", "MTU", "packet size", "sort") { C.green }, Tool("more", "IPv6 / UDP", "open or not", "bolt") { C.accent })
    private var tool = "all"
    private lateinit var pane: LinearLayout
    private lateinit var out: LinearLayout
    private lateinit var go: TextView
    private val f = HashMap<String, EditText>()
    private val v = HashMap<String, String>()
    private var test: NetTest? = null
    private var title = ""
    private var found = listOf<Finding>()
    /** The chosen config, when the host box has its address: "Test all" then tries the config itself too. */
    private var mine: Node? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this); root.orientation = LinearLayout.VERTICAL; root.background = pageBg()
        val bar = LinearLayout(this); bar.gravity = Gravity.CENTER_VERTICAL; bar.setPadding(dp(8), dp(8), dp(8), 0)
        fun top(icon: String, act: () -> Unit) = Ico(this, icon).also { it.background = press(0, dp(21).toFloat()); it.setOnClickListener { act() } }
        bar.addView(top("back") { finish() }, lp(dp(42), dp(42)))
        bar.addView(label("Network test", 18f, C.text, true), lp(0, WRAP, 1f))
        bar.addView(top("copy") { copyReport() }, lp(dp(42), dp(42)))
        root.addView(bar)
        pane = LinearLayout(this); pane.orientation = LinearLayout.VERTICAL; pane.setPadding(dp(14), dp(2), dp(14), dp(30))
        val sv = ScrollView(this); sv.isVerticalScrollBarEnabled = false; sv.addView(pane); root.addView(sv, lp(MATCH, 0, 1f))
        root.safeArea(); setContentView(root)
        val n = Store.selected(this)?.node?.takeIf { !it.locked }
        mine = n
        v["host"] = n?.takeIf { it.type !in Node.TUNNELS }?.frontAddr ?: ""; v["port"] = n?.takeIf { it.type !in Node.TUNNELS }?.frontPort?.toString() ?: "443"
        v["sni"] = n?.sni ?: ""; v["name"] = "google.com"
        v["domain"] = n?.takeIf { it.type in Node.TUNNELS }?.ns ?: ""; v["res"] = n?.takeIf { it.type in Node.TUNNELS && it.dnsMode == "udp" }?.res ?: ""
        if (n?.type in Node.TUNNELS) tool = "dnstt"
        draw()
    }

    override fun onDestroy() { test?.stop = true; super.onDestroy() }

    private fun keep() { for ((k, e) in f) v[k] = e.text.toString().trim() }

    private fun draw() {
        test?.stop = true; test = null
        pane.removeAllViews(); f.clear(); found = listOf()
        val (net, name) = network()
        val strip = LinearLayout(this); strip.gravity = Gravity.CENTER_VERTICAL; strip.background = box(C.row, dp(13).toFloat()); strip.setPadding(dp(12), dp(9), dp(12), dp(9))
        strip.addView(iconBox(if (net == null) "cross" else "globe", if (net == null) C.red else C.green, 30))
        val c = LinearLayout(this); c.orientation = LinearLayout.VERTICAL; c.setPadding(dp(10), 0, 0, 0)
        c.addView(label(name, 13.5f, C.text, true)); c.addView(label("The tests use this network, not the VPN", 11.5f, C.muted))
        strip.addView(c); pane.addView(strip, lp(MATCH, WRAP))
        for (part in tools.chunked(3)) {
            val r = LinearLayout(this)
            part.forEachIndexed { i, t -> r.addView(tile(t), lp(0, WRAP, 1f).also { if (i > 0) it.marginStart = dp(7) }) }
            pane.addView(r, lp(MATCH, WRAP).also { it.topMargin = dp(7) })
        }
        val text = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        fun cell(k: String, t: String, hint: String, num: Boolean = false): LinearLayout {
            val l = LinearLayout(this); l.orientation = LinearLayout.VERTICAL
            l.addView(label(t, 12.5f, C.text, true).also { it.setPadding(dp(4), dp(10), 0, dp(4)) })
            l.addView(input(hint, v[k] ?: "", if (num) InputType.TYPE_CLASS_NUMBER else text).also { f[k] = it; it.isSingleLine = true })
            return l
        }
        fun pair(a: View, b: View) { val r = LinearLayout(this); r.addView(a, lp(0, WRAP, 2.2f)); r.addView(b, lp(0, WRAP, 1f).also { it.marginStart = dp(8) }); pane.addView(r, lp(MATCH, WRAP)) }
        when (tool) {
            "dns" -> pane.addView(cell("name", "Name to look up", "google.com"))
            "ping", "mtu" -> pane.addView(cell("host", "Host or IP", "example.com"))
            "dnstt" -> { pane.addView(cell("domain", "Tunnel domain (NS)", "t.example.com")); pane.addView(cell("res", "Resolvers (empty = the known ones and your network's)", "1.1.1.1, 8.8.8.8")) }
            "more" -> {}
            else -> { pair(cell("host", "Host or IP", "example.com"), cell("port", "Port", "443", true)); if (tool == "tls" || tool == "all") pane.addView(cell("sni", "SNI (empty = host)", "any host")) }
        }
        go = button("Start", true); go.setOnClickListener { if (test == null) run() else { test?.stop = true; done() } }
        pane.addView(go, lp(MATCH, WRAP).also { it.topMargin = dp(12) })
        out = LinearLayout(this); out.orientation = LinearLayout.VERTICAL; pane.addView(out, lp(MATCH, WRAP))
    }

    private fun tile(t: Tool): View {
        val on = t.key == tool
        val b = LinearLayout(this); b.orientation = LinearLayout.VERTICAL; b.gravity = Gravity.CENTER
        b.background = press(if (on) C.key else C.card, dp(13).toFloat(), if (on) C.accent else C.ash, dp(1)); b.setPadding(dp(3), dp(8), dp(3), dp(7))
        b.addView(iconBox(t.icon, t.color(), 28))
        b.addView(label(t.name, 12.5f, C.text, true).also { it.gravity = Gravity.CENTER; it.maxLines = 1; it.setPadding(0, dp(4), 0, 0) })
        b.addView(label(t.sub, 10f, C.muted).also { it.gravity = Gravity.CENTER; it.maxLines = 1 })
        b.contentDescription = t.name + if (on) ", chosen" else ""; b.isSelected = on
        b.setOnClickListener { keep(); tool = t.key; draw(); if (ready()) run() }
        return b
    }

    private fun ready() = when (tool) { "dns" -> v["name"].orEmpty().isNotEmpty(); "dnstt" -> v["domain"].orEmpty().isNotEmpty(); "more" -> true; else -> v["host"].orEmpty().isNotEmpty() }

    // ---------------------------------------------------------------- the way out

    /** The Wi-Fi or mobile network under a VPN, and its name. */
    private fun network(): Pair<Network?, String> {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return try {
            @Suppress("DEPRECATION") val all = cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n)?.let { n to it } }
                .filter { it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) }
            val (n, k) = all.firstOrNull { it.first == cm.activeNetwork } ?: all.sortedByDescending { (if (it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 2 else 0) + (if (it.second.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) 1 else 0) }.firstOrNull()
                ?: return null to "No network"
            n to when {
                k.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                k.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data" + ((getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager)?.networkOperatorName?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "")
                k.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "Network"
            }
        } catch (e: Exception) { null to "Network" }
    }

    private fun way(n: Network?) = object : Way() {
        override fun look(host: String): List<InetAddress> = if (n == null || NetTest.isIp(host)) super.look(host) else n.getAllByName(host).toList()
        override fun tcp() = Socket().also { try { n?.bindSocket(it) } catch (e: Exception) { } }
        override fun udp() = DatagramSocket().also { try { n?.bindSocket(it) } catch (e: Exception) { } }
    }

    private fun ping(at: InetAddress, vararg more: String): String = try {
        val p = ProcessBuilder(listOf(if (at is java.net.Inet6Address) "/system/bin/ping6" else "/system/bin/ping", "-n") + more + (at.hostAddress ?: "")).redirectErrorStream(true).start()
        val t = Thread { try { Thread.sleep(20_000) } catch (e: InterruptedException) { }; p.destroy() }.apply { isDaemon = true; start() }
        val s = p.inputStream.bufferedReader().readText(); t.interrupt(); s
    } catch (e: Exception) { "" }

    /** The phone's own opinion about a certificate: null = trusted. */
    private fun trust(chain: Array<X509Certificate>, host: String): String? {
        if (!NetTest.fits(chain[0], host)) return "It is for another name, not for $host"
        return try {
            val m = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).also { it.init(null as java.security.KeyStore?) }.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().first()
            android.net.http.X509TrustManagerExtensions(m).checkServerTrusted(chain, if (chain[0].publicKey.algorithm == "EC") "ECDHE_ECDSA" else "ECDHE_RSA", host); null
        } catch (e: Exception) { if (chain[0].issuerX500Principal == chain[0].subjectX500Principal) "Self-signed: no known authority stands behind it" else "No known authority stands behind it" }
    }

    // ---------------------------------------------------------------- running

    private fun run() {
        keep()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(pane.windowToken, 0)
        val (net, name) = network()
        if (net == null) { toast("No network: turn on Wi-Fi or mobile data"); return }
        val typed = NetTest.split(v[if (tool == "dns") "name" else if (tool == "dnstt") "domain" else "host"] ?: "")
        if (tool != "more" && typed == null) { toast("Write a host or an IP address"); return }
        val host = typed?.first ?: ""
        typed?.second?.let { if (tool in setOf("all", "host", "port", "tls")) { v["port"] = it.toString(); f["port"]?.setText(it.toString()) } }
        val port = v["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: if (tool in setOf("all", "host", "port", "tls")) { toast("Port must be 1 to 65535"); return } else 443
        val t = NetTest(way(net)); test = t; found = listOf(); go.text = "Stop"; out.removeAllViews()
        title = tools.first { it.key == tool }.name + (if (host.isEmpty()) "" else " · $host") + " · " + name
        val card = LinearLayout(this); card.orientation = LinearLayout.VERTICAL; card.background = glass(C.card, dp(16).toFloat(), C.ash, dp(1)); card.setPadding(dp(12), dp(3), dp(12), dp(3))
        out.addView(card, lp(MATCH, WRAP).also { it.topMargin = dp(12) })
        val wait = label("Testing…", 13f, C.muted).also { it.setPadding(dp(2), dp(9), 0, dp(9)) }; card.addView(wait); waiting = wait
        fun live(act: () -> Unit) = runOnUiThread { if (test === t && !isFinishing) act() }
        fun add(x: Finding) { live { found = found + x; if (card.childCount > 1) card.addView(View(this).also { it.setBackgroundColor(C.line) }, card.childCount - 1, lp(MATCH, 1)); card.addView(line(x), card.childCount - 1) } }
        val which = tool; val sni = v["sni"].orEmpty()
        Thread {
            try { when (which) {
                "dns" -> dnsTest(t, host, net) { add(it) }
                "dnstt" -> dnsttTest(t, host, net) { add(it) }
                "more" -> t.more().forEach { add(it) }
                else -> { val (d, at) = t.dns(host); add(d); if (at != null) one(t, which, host, at, port, sni, card) { add(it) } }
            } } catch (e: Exception) { add(Finding(Finding.BAD, "Test", e.message ?: "failed")) }
            live { done(); summary(which) }
        }.apply { isDaemon = true }.start()
    }

    private fun one(t: NetTest, which: String, host: String, at: InetAddress, port: Int, sni: String, card: LinearLayout, add: (Finding) -> Unit) {
        fun pingIt(n: Int) {
            var l = NetTest.pings(ping(at, "-c", "$n", "-i", "0.3", "-W", "2"), n); var by = ""
            if (l.all { it == null } && !t.stop) {   // no answer to a ping: time the port instead
                val first = t.port(at, port, 3000)
                if (first.state == Finding.OK) { by = " (timed on port $port, it does not answer a ping)"; l = List(n) { if (t.stop) null else { Thread.sleep(150); t.port(at, port, 2000).ms.takeIf { it > 0 }?.toDouble() } } }
            }
            if (t.stop) return
            val s = NetTest.stats(l); val x = NetTest.verdict(s)
            add(if (s.avg < 0) (if (which == "all") Finding(Finding.WARN, x.title, x.detail, -1, x.help) else x)
                else Finding(x.state, x.title, x.detail + by + "\naverage ${s.avg} · lowest ${s.min} · highest ${s.max} · jitter ${s.jitter} ms · loss ${s.loss}%", s.avg, x.help))
            if (which == "ping" && s.avg > 0) runOnUiThread { if (test === t) card.addView(bars(l), 0) }
        }
        when (which) {
            "ping" -> pingIt(20)
            "port" -> { add(t.port(at, port)); if (!t.stop) add(t.udp(at, port)) }
            "host" -> { if (port != 443) add(t.http(host, at, if (port == 80) 80 else port, false)); if (port == 443) add(t.http(host, at, 80, false)); if (!t.stop && port != 80) add(t.http(host, at, port, true, sni)); if (!t.stop && port == 80) add(t.http(host, at, 443, true, sni)) }
            "tls" -> t.tls(at, port, sni.ifEmpty { host }, ::trust).forEach { add(it) }
            "mtu" -> {
                val m = NetTest.mtu { size -> !t.stop && (0..1).any { "time=" in ping(at, "-c", "1", "-W", "1", "-M", "do", "-s", "${size - 28}") } }
                if (!t.stop) add(if (m < 0) Finding(Finding.WARN, "MTU", "Can not be measured", -1, "This host does not answer a ping. Try 1.1.1.1 to measure your own network.")
                    else if (m >= 1500) Finding(Finding.OK, "MTU", "1500: full size, nothing to change") else Finding(Finding.OK, "MTU", "$m: larger packets do not get through whole", -1, if (m < 1420) "Settings → MTU: write ${(m / 10 * 10 - 80).coerceAtLeast(1280)} if pages hang with WireGuard or OpenVPN." else ""))
            }
            else -> {
                pingIt(5); if (t.stop) return
                val n = mine?.takeIf { it.frontAddr.trim('[', ']').equals(host, true) && it.frontPort == port }
                val udpOnly = n != null && (n.type in setOf("hy2", "wg", "udp") || n.type == "ovpn" && n.net == "udp")
                if (udpOnly) add(t.udp(at, port))
                else {
                    val p = t.port(at, port); add(p)
                    if (p.state == Finding.OK && !t.stop) {
                        val tls = t.tls(at, port, sni.ifEmpty { host }, ::trust); val needs = port == 443 || n?.sec == "tls" || n?.sec == "reality"
                        // Reality and self-made certificates are fine for a config that says so; a port without TLS is no fault
                        for (x in tls) add(if (x.state == Finding.BAD && !needs) Finding(Finding.SKIP, x.title, "No TLS on this port (not needed for a plain port)") else if (x.state == Finding.WARN && n?.insecure == true) Finding(Finding.OK, x.title, x.detail, x.ms) else x)
                        if (!t.stop) add(t.http(host, at, port, tls[0].state == Finding.OK, sni).let { if (it.state == Finding.BAD) Finding(Finding.SKIP, it.title, "No web server here (a VPN port does not need one)") else it })
                    }
                }
                if (n != null && !t.stop) {
                    val (ms, why) = if (n.type == "ovpn") Core.tcpPing(n) else Core.pingWhy(this, n)
                    add(if (ms > 0) Finding(Finding.OK, "Your config " + n.displayName, if (n.type == "ovpn") "Its server answers" else "It connects, and a website answers through it", ms)
                        else Finding(Finding.BAD, "Your config " + n.displayName, "It does not work: $why", -1, "If all steps above are fine, it is the config: username, password or UUID, path, SNI or payload. Connect once and look in the Logs."))
                }
            }
        }
    }

    private class Server(val name: String, val ip: String, val second: String = "")
    private val known = listOf(Server("Cloudflare", "1.1.1.1", "1.0.0.1"), Server("Google", "8.8.8.8", "8.8.4.4"), Server("Quad9", "9.9.9.9", "149.112.112.112"),
        Server("AdGuard (blocks ads)", "94.140.14.14", "94.140.15.15"), Server("OpenDNS", "208.67.222.222", "208.67.220.220"))
    private fun own(net: Network?) = try { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).getLinkProperties(net)?.dnsServers?.mapNotNull { it.hostAddress }?.filter { !it.contains('%') }?.take(2) ?: listOf() } catch (e: Exception) { listOf() }

    private var best: Server? = null
    private fun dnsTest(t: NetTest, name: String, net: Network?, add: (Finding) -> Unit) {
        best = null
        val l = known + own(net).filter { a -> known.none { it.ip == a } }.map { Server("Your network", it) }
        val r = java.util.concurrent.ConcurrentHashMap<Server, Pair<Int, String>>()
        l.map { s -> Thread { r[s] = t.dnsSpeed(s.ip, name) }.apply { isDaemon = true; start() } }.forEach { it.join(9000) }
        if (t.stop) return
        val sorted = l.filter { it in r.keys }.sortedBy { r[it]!!.first.let { ms -> if (ms < 0) 99999 else ms } }
        for ((i, s) in sorted.withIndex()) { val (ms, a) = r[s]!!
            add(if (ms < 0) Finding(Finding.BAD, s.name, s.ip + " · no answer", -1, "") else Finding(if (ms > 150) Finding.WARN else Finding.OK, s.name + if (i == 0) " · fastest" else "", s.ip + (if (a.isEmpty()) "" else " · $name → $a"), ms)) }
        best = sorted.firstOrNull { r[it]!!.first > 0 && it.second.isNotEmpty() }
    }

    private fun dnsttTest(t: NetTest, domain: String, net: Network?, add: (Finding) -> Unit) {
        val typed = v["res"].orEmpty().split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (typed.any { it.startsWith("http") }) add(Finding(Finding.SKIP, "DoH", "Only normal DNS (port 53) is tested here"))
        for (r in typed.filter { !it.startsWith("http") }.ifEmpty { (own(net) + known.map { it.ip }).distinct() }) { if (t.stop) return; add(t.dnstt(r, domain)) }
    }

    private var waiting: View? = null
    private fun done() { test?.stop = true; test = null; go.text = "Test again"
        waiting?.let { w -> if (found.isEmpty()) (w as TextView).text = "Stopped" else (w.parent as? LinearLayout)?.removeView(w) }; waiting = null }

    // ---------------------------------------------------------------- showing

    private fun col(s: Int) = when (s) { Finding.OK -> C.green; Finding.WARN -> C.gold; Finding.BAD -> C.red; else -> C.muted }

    private fun line(x: Finding): View {
        val r = LinearLayout(this); r.gravity = Gravity.CENTER_VERTICAL; r.setPadding(0, dp(8), 0, dp(8))
        r.addView(iconBox(when (x.state) { Finding.OK -> "check"; Finding.BAD -> "close"; Finding.WARN -> "info"; else -> "right" }, col(x.state), 26))
        val c = LinearLayout(this); c.orientation = LinearLayout.VERTICAL; c.setPadding(dp(10), 0, dp(6), 0)
        c.addView(label(x.title, 14f, C.text, true)); c.addView(label(x.detail, 12f, C.muted).also { it.setTextIsSelectable(true) })
        r.addView(c, lp(0, WRAP, 1f))
        if (x.ms > 0) r.addView(label("${x.ms} ms", 13f, col(x.state), true))
        return r
    }

    /** One bar for each ping: green, gold = slow, red = lost. */
    private fun bars(l: List<Double?>): View {
        val r = LinearLayout(this); r.gravity = Gravity.BOTTOM; r.setPadding(0, dp(10), 0, dp(8))
        val top = (l.filterNotNull().maxOrNull() ?: 1.0).coerceAtLeast(1.0); val mid = l.filterNotNull().sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
        l.forEachIndexed { i, p -> r.addView(View(this).also { it.background = box(if (p == null) C.red else if (p > mid * 1.5 + 10) C.gold else C.green, dp(3).toFloat()) },
            lp(0, if (p == null) dp(60) else (dp(60) * p / top).toInt().coerceAtLeast(dp(4)), 1f).also { if (i > 0) it.marginStart = dp(3) }) }
        r.contentDescription = "Ping times"
        return r
    }

    private fun summary(which: String) {
        if (found.isEmpty()) return
        val bad = found.firstOrNull { it.state == Finding.BAD && it.help.isNotEmpty() }; val warn = found.firstOrNull { it.state == Finding.WARN && it.help.isNotEmpty() }
        val x = bad ?: warn
        val (head, text, color) = when {
            which == "dns" -> Triple(if (best == null) "No DNS server answers" else "Fastest: " + found.first().title.removeSuffix(" · fastest"), if (best == null) "Your network blocks DNS on port 53, or there is no internet." else "With the VPN on, the lookups go through the VPN, so the times there are different.", if (best == null) C.red else C.green)
            which == "dnstt" && found.any { it.state == Finding.OK || it.state == Finding.WARN } -> Triple("DNSTT works on this network", "Use: " + found.filter { it.state == Finding.OK || it.state == Finding.WARN }.sortedBy { it.ms }.joinToString(", ") { it.title }, C.green)
            x == null -> Triple("All fine", "Nothing to fix here.", C.green)
            bad != null -> Triple((if (which == "all") "Here it stops: " else "") + bad.title, bad.help, C.red)
            else -> Triple(x.title, x.help, C.gold)
        }
        val b = LinearLayout(this); b.orientation = LinearLayout.VERTICAL; b.background = box(C.soft(color), dp(14).toFloat()); b.setPadding(dp(13), dp(11), dp(13), dp(12))
        b.addView(label(head, 14f, color, true)); b.addView(label(text, 13f, C.text).also { it.setPadding(0, dp(3), 0, 0) })
        out.addView(b, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
        val s = best
        if (which == "dns" && s != null) out.addView(button("Use " + s.name.substringBefore(" (") + " in the app", true).also { it.setOnClickListener {
            Store.setStr(this, "dns1", s.ip); Store.setStr(this, "dns2", s.second)
            if (Core.state != Core.OFF) Core.pendingApply = true
            toast("DNS is now " + s.ip + ", " + s.second + if (Core.state != Core.OFF) " · tap Apply on the main screen" else "")
        } }, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
        out.addView(button("Copy report", false).also { it.setOnClickListener { copyReport() } }, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
    }

    private fun copyReport() {
        if (found.isEmpty()) { toast("Run a test first"); return }
        val head = listOf("ReX VPN network test", title, java.text.SimpleDateFormat("d MMM yyyy HH:mm", java.util.Locale.ENGLISH).format(java.util.Date()) + " · Android " + android.os.Build.VERSION.RELEASE)
        (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("report", NetTest.report(head, found)))
        toast("Report copied")
    }
}
