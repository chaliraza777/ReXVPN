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
 * Side bar → Network test: host, DNS, port, ping, SNI / TLS, DNSTT, MTU, IPv6 and UDP. While the VPN is on the tests go through it
 * ([TunnelWay]), else over the phone's own Wi-Fi or mobile data; a switch on the page changes it. The tests themselves are in [NetTest].
 */
class NetTestActivity : Base() {
    override val turns = true
    private class Tool(val key: String, val name: String, val sub: String, val icon: String, val color: () -> Int)
    private val tools = listOf(
        Tool("all", "Test all", "every step", "check") { C.accent }, Tool("resp", "Response", "headers", "log") { C.gold }, Tool("host", "Host", "web, owner", "globe") { C.blue }, Tool("dns", "DNS", "fastest", "hot") { C.green },
        Tool("port", "Port", "one or many", "link") { C.gold }, Tool("ping", "Ping", "loss, jitter", "pulse") { C.accent }, Tool("tls", "SNI / TLS", "certificate", "lock") { C.blue }, Tool("dnstt", "DNSTT", "resolvers", "tile") { C.gold },
        Tool("route", "Route", "every hop", "share") { C.blue }, Tool("mtu", "MTU", "packet size", "sort") { C.green }, Tool("speed", "Speed", "up, down", "usage") { C.gold }, Tool("more", "IPv6 / UDP", "open or not", "bolt") { C.accent })
    private var tool = "all"
    /** Can the tests go through the VPN now? OpenVPN has no door for this app's own requests. */
    private fun vpnThere() = Core.state == Core.ON && Core.testProxyPort > 0
    /** The user's choice on this page. */
    private var useVpn = true
    private var shownThrough = false
    private var shownNet = ""
    /** These look at the phone's own line: the way of the packets, their size, and the DNS servers a tunnel would use. */
    private val lineOnly = setOf("route", "mtu", "dnstt")
    private fun through(which: String = tool) = useVpn && vpnThere() && which !in lineOnly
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
        val bar = LinearLayout(this); bar.gravity = Gravity.CENTER_VERTICAL; bar.setPaddingRelative(dp(8), dp(8), dp(8), 0)
        fun top(icon: String, act: () -> Unit) = Ico(this, icon).also { it.background = press(0, dp(21).toFloat()); it.setOnClickListener { act() } }
        bar.addView(top("back") { finish() }, lp(dp(42), dp(42)))
        bar.addView(label("Network test", 18f, C.text, true), lp(0, WRAP, 1f))
        bar.addView(top("copy") { copyReport() }, lp(dp(42), dp(42)))
        root.addView(bar)
        pane = LinearLayout(this); pane.orientation = LinearLayout.VERTICAL; pane.setPaddingRelative(dp(14), dp(2), dp(14), dp(30))
        val sv = ScrollView(this); sv.isVerticalScrollBarEnabled = false; sv.addView(pane); root.addView(sv, lp(MATCH, 0, 1f))
        root.safeArea(); setContentView(root)
        val n = Store.selected(this)?.node?.takeIf { !it.locked }
        mine = n
        draw()
    }

    override fun onDestroy() { test?.cancel(); super.onDestroy() }

    /** The boxes start empty: this one tap writes the chosen config's address into them. */
    private fun fromConfig(n: Node) {
        keep(); useVpn = false   // its server is looked at from the phone, not from the server itself
        if (n.type in setOf("slip", "vay")) { v["name"] = n.ns; tool = "dns"; toast("The DNSTT test only fits DNSTT servers: here are the DNS records of your tunnel domain") }
        else if (n.type in Node.TUNNELS) { v["domain"] = n.ns; if (n.dnsMode == "udp") v["res"] = n.res; tool = "dnstt" }
        else { val (host, port) = server(n); val h = if (host.contains(':')) "[$host]" else host
            v["host"] = host; v["port"] = "$port"; v["ports"] = "$port"; v["sni"] = n.sni
            v["proxy"] = if (n.proxyHost.isEmpty() || n.frontAddr != n.proxyHost || host == n.proxyHost) "" else (if (n.proxyAuth.isEmpty()) "" else n.proxyAuth + "@") + (if (n.proxyHost.contains(':')) "[${n.proxyHost}]" else n.proxyHost) + ":" + n.proxyPort
            v["url"] = (if (n.sec == "tls" || port == 443) "https://" else "http://") + h + (if (port in setOf(80, 443)) "" else ":$port") + (if (n.net == "ws" && n.path.startsWith("/")) n.path else "") }
        draw()
    }

    /** Any saved config can be tested, not only the chosen one. */
    private fun choose() {
        val l = Store.profiles(this).mapNotNull { p -> p.node?.takeIf { !it.locked } }.take(300)
        if (l.isEmpty()) return
        Dlg(this).setTitle("Choose a config").setItems(l.map { it.displayName + "  " + it.label }.toTypedArray()) { _, i -> mine = l[i]; if (l[i].type !in Node.TUNNELS && tool in setOf("dns", "dnstt", "more", "speed")) tool = "all"; fromConfig(l[i]) }.show()
    }

    /** The config's server. Behind a proxy it can be "127.0.0.1" (seen from there): then the proxy is what the phone can test. */
    private fun server(n: Node): Pair<String, Int> = if (n.addr.startsWith("127.") || n.addr == "localhost") n.frontAddr.trim('[', ']') to n.frontPort else n.addr.trim('[', ']') to n.port

    private fun keep() { for ((k, e) in f) v[k] = e.text.toString().trim() }

    private fun draw() {
        test?.cancel(); test = null; shownThrough = through()
        pane.removeAllViews(); f.clear(); found = listOf()
        val (net, name) = network(); shownNet = name
        val strip = LinearLayout(this); strip.gravity = Gravity.CENTER_VERTICAL; strip.background = box(C.row, dp(13).toFloat()); strip.setPaddingRelative(dp(12), dp(9), dp(12), dp(9))
        strip.addView(iconBox(if (net == null) "cross" else "globe", if (net == null) C.red else C.green, 30))
        val c = LinearLayout(this); c.orientation = LinearLayout.VERTICAL; c.setPaddingRelative(dp(10), 0, 0, 0)
        c.addView(label(name, 13.5f, C.text, true)); c.addView(label(if (through()) "The tests go through the VPN: " + Core.name.take(30) else if (Core.state == Core.ON && !vpnThere()) "With OpenVPN the tests use this network, not the VPN" else if (vpnThere() && tool in lineOnly) "This test always uses your own network" else "The tests use this network", 11.5f, if (through()) C.green else C.muted))
        strip.addView(c, lp(0, WRAP, 1f)); pane.addView(strip, lp(MATCH, WRAP))
        if (vpnThere()) pane.addView(twoWay("VPN", "My network", if (useVpn) "VPN" else "My network") { useVpn = it == "VPN"; keep(); draw() }, lp(WRAP, WRAP).also { it.topMargin = dp(8) })
        for (part in tools.chunked(4)) {
            val r = LinearLayout(this)
            part.forEachIndexed { i, t -> r.addView(tile(t), lp(0, WRAP, 1f).also { if (i > 0) it.marginStart = dp(6) }) }
            pane.addView(r, lp(MATCH, WRAP).also { it.topMargin = dp(6) })
        }
        val text = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        fun cell(k: String, t: String, hint: String, num: Boolean = false): LinearLayout {
            val l = LinearLayout(this); l.orientation = LinearLayout.VERTICAL
            l.addView(label(t, 12.5f, C.text, true).also { it.setPaddingRelative(dp(4), dp(10), 0, dp(4)) })
            l.addView(input(hint, v[k] ?: "", if (num) InputType.TYPE_CLASS_NUMBER else text).also { f[k] = it; it.isSingleLine = true })
            return l
        }
        fun pair(a: View, b: View) { val r = LinearLayout(this); r.addView(a, lp(0, WRAP, 2.2f)); r.addView(b, lp(0, WRAP, 1f).also { it.marginStart = dp(8) }); pane.addView(r, lp(MATCH, WRAP)) }
        when (tool) {
            "dns" -> pane.addView(cell("name", "Name to look up (empty = google.com)", "google.com"))
            "speed" -> pane.addView(label(if (through()) "Download and upload through the VPN. It uses up to 80 MB of data." else "Download and upload of your own line, without the VPN. It uses up to 80 MB of data.", 12.5f, C.muted).also { it.setPaddingRelative(dp(4), dp(10), dp(4), 0) })
            "resp" -> {
                val m = LinearLayout(this); m.orientation = LinearLayout.VERTICAL; val now = v["method"] ?: "GET"
                m.addView(label("Method", 12.5f, C.text, true).also { it.setPaddingRelative(dp(4), dp(10), 0, dp(4)) })
                val box = LinearLayout(this); box.gravity = Gravity.CENTER_VERTICAL; box.background = press(C.card, dp(13).toFloat(), C.ash, dp(1)); box.setPaddingRelative(dp(12), dp(9), dp(6), dp(9))
                val t = label(now, 15f, C.text).also { it.maxLines = 1 }; box.addView(t, lp(0, WRAP, 1f)); box.addView(Ico(this, "down").also { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, lp(dp(18), dp(18)))
                val all = arrayOf("GET", "HEAD", "POST", "PUT", "OPTIONS", "CONNECT", "PATCH", "DELETE", "TRACE")
                box.setOnClickListener { Dlg(this).setTitle("Method").setSingleChoiceItems(all, all.indexOf(v["method"] ?: "GET")) { d, i -> v["method"] = all[i]; t.text = all[i]; d.dismiss() }.show() }
                m.addView(box, lp(MATCH, WRAP)); pair(cell("url", "Address", "example.com/path"), m)
                pane.addView(cell("head", "Own headers (one on each line, may be empty)", "Host: custom.com")); f["head"]?.let { it.isSingleLine = false; it.inputType = text or InputType.TYPE_TEXT_FLAG_MULTI_LINE; it.minLines = 2; it.gravity = Gravity.TOP or Gravity.START }
                pane.addView(cell("proxy", "HTTP proxy (empty = none)", "user:pass@host:port"))
            }
            "port" -> { pane.addView(cell("host", "Host or IP", "example.com")); pane.addView(cell("ports", "Ports (empty = the usual ones of a VPN server)", "443  or  22, 80, 8000-8010")) }
            "ping", "mtu", "route" -> pane.addView(cell("host", "Host or IP", "example.com"))
            "dnstt" -> { pane.addView(cell("domain", "Tunnel domain (NS)", "t.example.com")); pane.addView(cell("res", "Resolvers (empty = the known ones and your network's)", "1.1.1.1, 8.8.8.8")) }
            "more" -> {}
            else -> { pair(cell("host", "Host or IP", "example.com"), cell("port", "Port", "443", true)); if (tool == "tls" || tool == "all") pane.addView(cell("sni", "SNI (empty = host)", "any host")) }
        }
        mine?.takeIf { if (it.type in Node.TUNNELS) tool in setOf("all", "dnstt") else tool !in setOf("dns", "dnstt", "more", "speed") }?.let { n ->
            val row = LinearLayout(this)
            val c = chip("Use my config: " + n.displayName.take(20), false); c.setTextColor(C.accent); c.maxLines = 1; c.setOnClickListener { fromConfig(n) }; row.addView(c, lp(WRAP, WRAP))
            val o = chip("Another one", false); o.setTextColor(C.accent); o.maxLines = 1; o.setOnClickListener { choose() }; row.addView(o, lp(WRAP, WRAP).also { it.marginStart = dp(8) })
            pane.addView(row, lp(WRAP, WRAP).also { it.topMargin = dp(10) }) }
        go = button("Start", true); go.setOnClickListener { if (test == null) run() else { test?.cancel(); done() } }
        pane.addView(go, lp(MATCH, WRAP).also { it.topMargin = dp(12) })
        out = LinearLayout(this); out.orientation = LinearLayout.VERTICAL; pane.addView(out, lp(MATCH, WRAP))
    }

    private fun tile(t: Tool): View {
        val on = t.key == tool
        val b = LinearLayout(this); b.orientation = LinearLayout.VERTICAL; b.gravity = Gravity.CENTER
        b.background = press(if (on) C.key else C.card, dp(13).toFloat(), if (on) C.accent else C.ash, dp(1)); b.setPaddingRelative(dp(3), dp(8), dp(3), dp(7))
        b.addView(iconBox(t.icon, t.color(), 26))
        b.addView(label(t.name, 11.5f, C.text, true).also { it.gravity = Gravity.CENTER; it.maxLines = 1; it.setPaddingRelative(0, dp(4), 0, 0) })
        b.addView(label(t.sub, 9f, C.muted).also { it.gravity = Gravity.CENTER; it.maxLines = 1 })
        b.contentDescription = t.name + if (on) ", chosen" else ""; b.isSelected = on
        b.setOnClickListener { keep(); tool = t.key; draw() }
        return b
    }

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

    private fun way(n: Network?) = if (through()) TunnelWay(Core.testProxyPort, Core.testProxyUser, Core.testProxyPass, Core.dns(this)) else object : Way() {
        override fun look(host: String): List<InetAddress> = if (n == null || NetTest.isIp(host)) super.look(host) else n.getAllByName(host).toList()
        override fun tcp() = Socket().also { n?.bindSocket(it) }
        override fun udp() = DatagramSocket().also { n?.bindSocket(it) }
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
        keep(); if (through() != shownThrough || network().second != shownNet) draw()   // the VPN went on or off meanwhile, or Wi-Fi
        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(pane.windowToken, 0)
        val (net, name) = network()
        if (net == null) { toast("No network: turn on Wi-Fi or mobile data"); return }
        val typed = NetTest.split(v[when (tool) { "dns" -> "name"; "dnstt" -> "domain"; "resp" -> "url"; else -> "host" }].orEmpty().ifEmpty { if (tool == "dns") "google.com" else "" })
        if (tool !in setOf("more", "speed") && typed == null) { toast(if (tool == "dnstt") "Write the tunnel domain" else "Write a host or an IP address"); return }
        val host = typed?.first ?: ""
        typed?.second?.let { if (tool == "port") { v["ports"] = it.toString(); f["ports"]?.setText(it.toString()) } else if (tool in setOf("all", "host", "tls")) { v["port"] = it.toString(); f["port"]?.setText(it.toString()) } }
        val port = v["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: if (v["port"].orEmpty().isNotEmpty() && tool in setOf("all", "host", "tls")) { toast("Port must be 1 to 65535"); return } else 443
        val ports = if (tool == "port") NetTest.portList(v["ports"].orEmpty()) ?: run { toast("Write ports like 443 or 22, 80, 8000-8010"); return } else listOf()
        val proxy = v["proxy"].orEmpty().let { x -> if (tool != "resp" || x.isEmpty()) null else Node.proxyParts(x)?.let { (a, h, p) -> Triple(a, h, p ?: 8080) } ?: run { toast("Write the proxy like host:port"); return } }
        val t = NetTest(way(net)); test = t; found = listOf(); go.text = "Stop"; out.removeAllViews()
        title = tools.first { it.key == tool }.name + (if (host.isEmpty()) "" else " · $host") + " · " + name + (if (through()) " · through the VPN" else "")
        val card = LinearLayout(this); card.orientation = LinearLayout.VERTICAL; card.background = glass(C.card, dp(16).toFloat(), C.ash, dp(1)); card.setPaddingRelative(dp(12), dp(3), dp(12), dp(3))
        out.addView(card, lp(MATCH, WRAP).also { it.topMargin = dp(12) })
        val wait = label("Testing…", 13f, C.muted).also { it.setPaddingRelative(dp(2), dp(9), 0, dp(9)) }; card.addView(wait); waiting = wait
        fun live(act: () -> Unit) = runOnUiThread { if (test === t && !isFinishing) act() }
        fun add(x: Finding) { live { found = found + x; if (card.childCount > 1) card.addView(View(this).also { it.setBackgroundColor(C.line) }, card.childCount - 1, lp(MATCH, 1)); card.addView(line(x), card.childCount - 1) } }
        val which = tool; val sni = v["sni"].orEmpty()
        Thread {
            try { when (which) {
                "dns" -> dnsTest(t, host, net) { add(it) }
                "dnstt" -> dnsttTest(t, host, net) { add(it) }
                "more" -> t.more().forEach { add(it) }
                "resp" -> respTest(t, v["url"].orEmpty(), v["method"] ?: "GET", v["head"].orEmpty(), proxy) { add(it) }
                "speed" -> speedTest(t) { add(it) }
                else -> { val (d, at) = t.dns(host); add(d); if (at != null) { if (which == "port") portTest(t, at, ports) { add(it) } else one(t, which, host, at, port, sni, card) { add(it) }; if (which == "host" && !t.stop) owner(at)?.let { add(it) } } }
            } } catch (e: Exception) { add(Finding(Finding.BAD, "Test", e.message ?: "failed")) }
            live { done(); summary(which) }
        }.apply { isDaemon = true }.start()
    }

    /** The answer of the address, then every place it sends us to. Without "https://" in front both ways are asked: they often answer differently. */
    private fun respTest(t: NetTest, typed: String, method: String, head: String, proxy: Triple<String, String, Int>?, add: (Finding) -> Unit) {
        // a login in the headers never goes out readable only because "https://" was left out
        val url = if ("://" !in typed && method != "CONNECT" && NetTest.secret(head) && NetTest.split(typed)?.second == null) "https://" + typed.trim() else typed
        val r = t.respond(url, method, head, proxy, ::trust)
        val steps = if (proxy != null || method == "CONNECT") listOf() else t.chain(url, r, method, head, ::trust)
        fun code(x: Finding) = Regex("""^HTTP/[\d.]+ (\d{3})""").find(x.title)?.groupValues?.get(1)
        val codes = (listOf(r[0]) + steps).mapNotNull { code(it) }
        if (codes.size > 1) add(Finding(Finding.OK, codes.joinToString(" → "), "Every answer on the way, one after the other"))
        val to = NetTest.place(r)
        add(if (to == null) r[0] else Finding(r[0].state, r[0].title, NetTest.full(url) + "\n" + r[0].detail + "\n→ " + to.take(200), r[0].ms, r[0].help))
        steps.forEach { add(it) }
        if (!t.stop) httpsToo(t, url, method, head, proxy, steps)?.let { add(it) }
        r.drop(1).forEach { add(it) }
    }

    private fun httpsToo(t: NetTest, url: String, method: String, head: String, proxy: Triple<String, String, Int>?, steps: List<Finding>): Finding? {
        val (host, port) = NetTest.split(url) ?: return null
        if (t.stop || proxy != null || method == "CONNECT" || port != null || "://" in url || steps.any { it.detail.startsWith("https://" + (if (host.contains(':')) "[$host]" else host), true) }) return null
        val s = t.respond("https://" + url.trim(), method, head, null, ::trust)
        return Finding(if (s[0].state == Finding.BAD) Finding.SKIP else s[0].state, "HTTPS: " + s[0].title, s[0].detail + (NetTest.place(s)?.let { "\n→ " + it.take(200) } ?: ""), s[0].ms, "", s.firstOrNull { it.title.startsWith("Headers (") }?.more ?: "")
    }

    private fun one(t: NetTest, which: String, host: String, at: InetAddress, port: Int, sni: String, card: LinearLayout, add: (Finding) -> Unit) {
        fun pingIt(n: Int) {
            val tunnel = t.tunnel
            var l: List<Double?> = if (tunnel) run { val got = ArrayList<Double?>(); while (got.size < n && !t.stop) { if (got.size == 3 && got.all { it == null }) { repeat(n - 3) { got.add(null) }; break }; Thread.sleep(150); got.add(t.beat(at, port)?.toDouble()) }; got } else NetTest.pings(ping(at, "-c", "$n", "-i", "0.3", "-W", "2"), n); var by = if (tunnel) " (through the VPN, port $port)" else ""
            if (!tunnel && l.all { it == null } && !t.stop) {   // no answer to a ping: time the port instead
                val first = t.port(at, port, 3000)
                if (first.state == Finding.OK) { by = " (timed on port $port, it does not answer a ping)"; l = List(n) { if (t.stop) null else { Thread.sleep(150); t.port(at, port, 2000).ms.takeIf { it > 0 }?.toDouble() } } }
            }
            if (t.stop) return
            val s = NetTest.stats(l); var x = NetTest.verdict(s)
            val each = "each one: " + l.joinToString(", ") { if (it == null) "lost" else if (it < 10) "%.1f".format(java.util.Locale.US, it) else Math.round(it).toString() }
            // Many servers and routers answer only a part of the pings. Real connections tell whether the line loses anything.
            if (s.loss > 0 && s.avg > 0 && by.isEmpty()) { val c = (1..8).map { if (t.stop) null else { Thread.sleep(120); t.port(at, port, 2500).takeIf { p -> p.state == Finding.OK }?.ms } }
                if (t.stop) return
                val good = c.filterNotNull()
                if (good.size == 8 && (good.maxOrNull() ?: 0) < 900) { x = Finding(Finding.OK, "Ping", "Good. ${s.lost} of ${s.sent} pings got no answer, but all 8 real connections (port $port) got through at once: the server just does not answer every ping") } }
            add(if (s.avg < 0) (if (which == "all") Finding(Finding.WARN, x.title, x.detail, -1, x.help) else x)
                else Finding(x.state, x.title, x.detail + by + "\naverage ${s.avg} · lowest ${s.min} · highest ${s.max} · jitter ${s.jitter} ms · loss ${s.loss}%", s.avg, x.help, each))
            if (which == "ping" && s.avg > 0) runOnUiThread { if (test === t) card.addView(bars(l), 0) }
        }
        when (which) {
            "ping" -> pingIt(20)
            "route" -> route(t, host, at, add)
            "host" -> { if (port != 443) add(t.http(host, at, if (port == 80) 80 else port, false)); if (port == 443) add(t.http(host, at, 80, false)); if (!t.stop && port != 80) add(t.http(host, at, port, true, sni)); if (!t.stop && port == 80) add(t.http(host, at, 443, true, sni)) }
            "tls" -> t.tls(at, port, sni.ifEmpty { host }, ::trust).forEach { add(it) }
            "mtu" -> {
                val m = NetTest.mtu { size -> !t.stop && (0..1).any { "time=" in ping(at, "-c", "1", "-W", "1", "-M", "do", "-s", "${size - 28}") } }
                if (!t.stop) add(if (m < 0) Finding(Finding.WARN, "MTU", "Can not be measured", -1, "This host does not answer a ping. Try 1.1.1.1 to measure your own network.")
                    else if (m >= 1500) Finding(Finding.OK, "MTU", "1500: full size, nothing to change") else Finding(Finding.OK, "MTU", "$m: larger packets do not get through whole", -1, if (m < 1420) "Settings → MTU: write ${(m / 10 * 10 - 80).coerceAtLeast(1280)} if pages hang with WireGuard or OpenVPN." else ""))
            }
            else -> {
                pingIt(10); if (t.stop) return
                val n = mine?.takeIf { server(it).let { (h, p) -> h.equals(host, true) && p == port } }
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

    private fun portTest(t: NetTest, at: InetAddress, typed: List<Int>, add: (Finding) -> Unit) {
        if (typed.size == 1) { add(t.port(at, typed[0], hear = 1500)); if (!t.stop) add(t.udp(at, typed[0])) } else add(t.ports(at, typed.ifEmpty { NetTest.COMMON }))
    }

    /** Whose server is it, and where? Asked at ipwho.is, like the flags in the list; only for public addresses. */
    private fun owner(at: InetAddress): Finding? {
        val ip = at.hostAddress ?: return null; if (!Geo.isPublicIp(ip)) return null
        return try {
            val o = org.json.JSONObject(Net.fetch("https://ipwho.is/$ip", "ReXVPN", tries = 1) { c -> c.connectTimeout = 5000; c.readTimeout = 5000; c.inputStream.use { Net.readCapped(it, 65536) } })
            val c = o.optJSONObject("connection"); val name = try { at.canonicalHostName.takeIf { it != ip } } catch (e: Exception) { null }
            if (!o.optBoolean("success")) null else Finding(Finding.OK, "Server", Geo.flag(o.optString("country_code")) + " " + listOf(o.optString("country"), o.optString("city")).filter { it.isNotEmpty() }.distinct().joinToString(", "),
                more = listOf("IP  $ip", "hoster  " + (c?.optString("isp") ?: ""), "network  AS" + (c?.optString("asn") ?: "") + " " + (c?.optString("org") ?: ""), "name  " + (name ?: "none"), "(asked at ipwho.is)").joinToString("\n"))
        } catch (e: Exception) { null }
    }

    /** The way to the server, router by router: a ping that may only go one hop far, then two, … */
    private fun route(t: NetTest, host: String, at: InetAddress, add: (Finding) -> Unit) {
        val got = java.util.concurrent.ConcurrentHashMap<Int, Triple<String, Boolean, Int>>(); val next = java.util.concurrent.atomic.AtomicInteger(1); val end = java.util.concurrent.atomic.AtomicInteger(30)
        (1..6).map { Thread { while (!t.stop) { val i = next.getAndIncrement(); if (i > end.get()) break
            for (n in 1..2) { val t0 = System.nanoTime(); val h = NetTest.hop(ping(at, "-c", "1", "-W", "2", "-t", "$i")); val ms = ((System.nanoTime() - t0) / 1_000_000).toInt()
                if (h != null) { got[i] = Triple(h.first, h.second, ms); if (h.second) end.updateAndGet { minOf(it, i) }; break } } } }.apply { isDaemon = true; start() } }.forEach { it.join(90_000) }
        if (t.stop) return
        val last = got.filter { it.value.second }.keys.minOrNull(); val far = last ?: got.keys.maxOrNull() ?: 0
        val lines = (1..far).joinToString("\n") { i -> got[i]?.let { (a, me, ms) -> "$i  $a  $ms ms" + if (me) "  ← the server" else "" } ?: "$i  silent" }
        add(when {
            last != null -> Finding(Finding.OK, "Route to $host", if (last == 1) "1 hop" else "$last hops", more = lines)
            far == 0 -> Finding(Finding.WARN, "Route to $host", "Nobody on the way answers", -1, "Your network hides the way. That is common on mobile data and says nothing about the server.")
            else -> Finding(Finding.WARN, "Route to $host", "Seen up to hop $far, silent after that", -1, "The server or a firewall in front of it does not answer a ping. If the port test says open, all is well.", lines)
        })
    }

    private fun speedTest(t: NetTest, add: (Finding) -> Unit) {
        val one = InetAddress.getByName("1.1.1.1"); val calm = (1..5).mapNotNull { if (t.stop) null else t.beat(one, 443, 2000) }.sorted().let { if (it.isEmpty()) -1 else it[it.size / 2] }
        fun part(down: Boolean) { if (t.stop) return
            val name = if (down) "Download" else "Upload"
            val (mbps, bytes, busy) = try {
                t.speed(down, if (down) 60_000_000L else 20_000_000L).let { if (down && it.first < 0 && !t.stop) t.speed(true, 60_000_000L, "proof.ovh.net", path = "/files/100Mb.dat") else it } } catch (e: Exception) { Triple(-1.0, 0L, -1) }
            if (t.stop) return
            add(if (mbps < 0) Finding(Finding.BAD, name, "The test servers send nothing" + (if (t.refusal.isEmpty()) "" else " (${t.refusal})"), -1, if (t.tunnel) "Nothing comes through this config, or its server blocks the test server." else "There is no internet on this network, or it blocks the test server.")
                else Finding(Finding.OK, name, (if (mbps < 10) "%.1f".format(java.util.Locale.US, mbps) else Math.round(mbps).toString()) + " Mbps · used " + Store.size(bytes)))
            if (mbps > 0 && busy > 0 && calm > 0) add(if (busy - calm > 150) Finding(Finding.WARN, "Ping while it loads", "$busy ms, alone $calm ms", -1, "While something loads, games and calls on this line wait. Game mode helps for what goes through the VPN; the rest is up to the router.") else Finding(Finding.OK, "Ping while it loads", "$busy ms, alone $calm ms")) }
        part(true); part(false)
    }

    private class Server(val name: String, val ip: String, val second: String = "")
    private val known = listOf(Server("Cloudflare", "1.1.1.1", "1.0.0.1"), Server("Google", "8.8.8.8", "8.8.4.4"), Server("Quad9", "9.9.9.9", "149.112.112.112"),
        Server("AdGuard (blocks ads)", "94.140.14.14", "94.140.15.15"), Server("OpenDNS", "208.67.222.222", "208.67.220.220"))
    private fun own(net: Network?) = try { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).getLinkProperties(net)?.dnsServers?.mapNotNull { it.hostAddress }?.filter { !it.contains('%') }?.take(2) ?: listOf() } catch (e: Exception) { listOf() }

    private var best: Server? = null
    private fun dnsTest(t: NetTest, name: String, net: Network?, add: (Finding) -> Unit) {
        best = null
        val l = known + (if (t.tunnel) listOf() else own(net)).filter { a -> known.none { it.ip == a } }.map { Server("Your network", it) }
        val r = java.util.concurrent.ConcurrentHashMap<Server, Pair<Int, String>>()
        l.map { s -> Thread { r[s] = t.dnsSpeed(s.ip, name) }.apply { isDaemon = true; start() } }.forEach { it.join(9000) }
        if (t.stop) return
        val sorted = l.filter { it in r.keys }.sortedBy { r[it]!!.first.let { ms -> if (ms < 0) 99999 else ms } }
        for ((i, s) in sorted.withIndex()) { val (ms, a) = r[s]!!
            add(if (ms < 0) Finding(Finding.BAD, s.name, s.ip + " · no answer", -1, "") else Finding(if (ms > 150) Finding.WARN else Finding.OK, s.name + if (i == 0) " · fastest" else "", s.ip + (if (a.isEmpty()) "" else " · $name → $a"), ms)) }
        best = sorted.firstOrNull { r[it]!!.first > 0 && it.second.isNotEmpty() }
        sorted.firstOrNull { r[it]!!.first > 0 }?.let { add(t.records(it.ip, name)) }
    }

    private fun dnsttTest(t: NetTest, domain: String, net: Network?, add: (Finding) -> Unit) {
        val typed = v["res"].orEmpty().split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (typed.any { it.startsWith("http") }) add(Finding(Finding.SKIP, "DoH", "Only normal DNS (port 53) is tested here"))
        for (r in typed.filter { !it.startsWith("http") }.ifEmpty { (own(net) + known.map { it.ip }).distinct() }) { if (t.stop) return; add(t.dnstt(r, domain)) }
    }

    private var waiting: View? = null
    private fun done() { test?.cancel(); test = null; go.text = "Test again"
        waiting?.let { w -> if (found.isEmpty()) (w as TextView).text = "Stopped" else (w.parent as? LinearLayout)?.removeView(w) }; waiting = null }

    // ---------------------------------------------------------------- showing

    private fun col(s: Int) = when (s) { Finding.OK -> C.green; Finding.WARN -> C.gold; Finding.BAD -> C.red; else -> C.muted }

    /** The details of one line. Long ones show their beginning; a tap opens all of it. The report always has everything. */
    private fun details(all: String): View {
        val l = all.lines(); val short = l.take(7).joinToString("\n") { if (it.length > 130) it.take(130) + "…" else it }
        val b = LinearLayout(this); b.orientation = LinearLayout.VERTICAL; b.background = box(C.row, dp(9).toFloat()); b.setPaddingRelative(dp(9), dp(6), dp(9), dp(7))
        val t = label(if (short == all) all else short, 11.5f, C.text).also { it.setTextIsSelectable(true); it.setLineSpacing(dp(2).toFloat(), 1f) }; b.addView(t)
        if (short != all) { var open = false; fun say() = if (open) "Show less" else "Show all" + (if (l.size > 7) " (${l.size})" else "")
            b.addView(label(say(), 12f, C.accent, true).also { m -> m.setPaddingRelative(0, dp(6), dp(10), dp(2)); m.setOnClickListener { open = !open; t.text = if (open) all else short; m.text = say() } }) }
        return b
    }

    private fun line(x: Finding): View {
        val r = LinearLayout(this); r.gravity = if (x.more.isEmpty()) Gravity.CENTER_VERTICAL else Gravity.TOP; r.setPaddingRelative(0, dp(8), 0, dp(8))
        r.addView(iconBox(when (x.state) { Finding.OK -> "check"; Finding.BAD -> "close"; Finding.WARN -> "info"; else -> "right" }, col(x.state), 26))
        val c = LinearLayout(this); c.orientation = LinearLayout.VERTICAL; c.setPaddingRelative(dp(10), 0, dp(6), 0)
        c.addView(label(x.title, 14f, C.text, true)); c.addView(label(x.detail, 12f, C.muted).also { it.setTextIsSelectable(true); if (x.detail.isEmpty()) it.visibility = View.GONE })
        if (x.more.isNotEmpty()) c.addView(details(x.more), lp(MATCH, WRAP).also { it.topMargin = dp(5) })
        r.addView(c, lp(0, WRAP, 1f))
        if (x.ms > 0) r.addView(label("${x.ms} ms", 13f, col(x.state), true))
        return r
    }

    /** One bar for each ping: green, gold = slow, red = lost. */
    private fun bars(l: List<Double?>): View {
        val r = LinearLayout(this); r.gravity = Gravity.BOTTOM; r.setPaddingRelative(0, dp(10), 0, dp(8))
        val top = (l.filterNotNull().maxOrNull() ?: 1.0).coerceAtLeast(1.0); val mid = l.filterNotNull().sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
        l.forEachIndexed { i, p -> r.addView(View(this).also { it.background = box(if (p == null) C.red else if (p > mid * 1.5 + 10) C.gold else C.green, dp(3).toFloat()) },
            lp(0, if (p == null) dp(60) else (dp(60) * p / top).toInt().coerceAtLeast(dp(4)), 1f).also { if (i > 0) it.marginStart = dp(3) }) }
        r.contentDescription = "Ping times"
        return r
    }

    private fun summary(which: String) {
        if (found.isEmpty()) return
        // a config that works is not stopped by a step before it (lost pings, a server that is reached only through the proxy)
        val works = which == "all" && found.any { it.title.startsWith("Your config") && it.state == Finding.OK }
        val bad = found.firstOrNull { it.state == Finding.BAD && it.help.isNotEmpty() && !works && !(which == "all" && it.title == "Ping" && found.none { o -> o.state == Finding.BAD && o !== it }) }
        val warn = found.firstOrNull { (it.state == Finding.WARN || it.state == Finding.BAD) && it.help.isNotEmpty() }
        val x = bad ?: warn
        if (x == null && which in setOf("resp", "speed", "route")) { out.addView(button("Copy report", false).also { it.setOnClickListener { copyReport() } }, lp(MATCH, WRAP).also { it.topMargin = dp(10) }); return }
        val (head, text, color) = when {
            which == "dns" -> Triple(if (found.none { it.state == Finding.OK && it.ms > 0 || it.state == Finding.WARN && it.ms > 0 }) "No DNS server answers" else "Fastest: " + found.first().title.removeSuffix(" · fastest"), if (best == null) (if (test?.tunnel == true || through(which)) "The VPN server blocks DNS on port 53, or it has no internet." else "Your network blocks DNS on port 53, or there is no internet.") else "With the VPN on, the lookups go through the VPN, so the times there are different.", if (best == null) C.red else C.green)
            which == "dnstt" && found.any { it.state == Finding.OK || it.state == Finding.WARN } -> Triple("DNSTT works on this network", "Use: " + found.filter { it.state == Finding.OK || it.state == Finding.WARN }.sortedBy { it.ms }.joinToString(", ") { it.title }, C.green)
            x == null -> Triple("All fine", "Nothing to fix here.", C.green)
            bad != null -> Triple((if (which == "all") "Here it stops: " else "") + bad.title, bad.help, C.red)
            else -> Triple(if (which == "all" && x.title == "Ping") "It works, but packets get lost" else if (works) "It works. One thing: " + x.title else x.title, x.help, C.gold)
        }
        val b = LinearLayout(this); b.orientation = LinearLayout.VERTICAL; b.background = box(C.soft(color), dp(14).toFloat()); b.setPaddingRelative(dp(13), dp(11), dp(13), dp(12))
        b.addView(label(head, 14f, color, true)); b.addView(label(text, 13f, C.text).also { it.setPaddingRelative(0, dp(3), 0, 0) })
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
