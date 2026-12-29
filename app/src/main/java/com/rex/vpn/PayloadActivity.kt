package com.rex.vpn

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Side bar → Payload generator: choose where the payload goes and what is in it, the text makes itself ([Payload.make]).
 * It can be tried with the chosen config at once, copied, or put into the config's form.
 */
class PayloadActivity : Base() {
    override val turns = true
    private var kind = "ssh"; private var to = "server"
    private var method = "GET"; private var cut = ""
    private var upgrade = true; private var key = false; private var alive = false; private var agent = false; private var full = false; private var old = false; private var twice = false
    private val v = HashMap<String, String>(); private val f = HashMap<String, EditText>()
    private lateinit var pane: LinearLayout
    private var chip: TextView? = null; private var about: TextView? = null; private var last = ""
    private var result: TextView? = null; private var shown: TextView? = null; private var said: TextView? = null; private var tryIt: TextView? = null
    private var mine: Profile? = null; private var node: Node? = null
    @Volatile private var trying = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this); root.orientation = LinearLayout.VERTICAL; root.background = pageBg()
        val bar = LinearLayout(this); bar.gravity = Gravity.CENTER_VERTICAL; bar.setPaddingRelative(dp(8), dp(8), dp(8), 0)
        bar.addView(Ico(this, "back").also { it.contentDescription = "Back"; it.background = press(0, dp(21).toFloat()); it.setOnClickListener { finish() } }, lp(dp(42), dp(42)))
        bar.addView(label("Payload generator", 18f, C.text, true), lp(0, WRAP, 1f)); root.addView(bar)
        pane = LinearLayout(this); pane.orientation = LinearLayout.VERTICAL; pane.setPaddingRelative(dp(14), dp(2), dp(14), dp(30))
        val sv = ScrollView(this); sv.isVerticalScrollBarEnabled = false; sv.addView(pane); root.addView(sv, lp(MATCH, 0, 1f)); root.safeArea(); setContentView(root)
        config()
        node?.let { n -> kind = if (n.type in V2) "v2" else n.type; if (n.proxyHost.isNotEmpty()) { to = "proxy"; v["proxy"] = (if (n.proxyAuth.isEmpty()) "" else n.proxyAuth + "@") + (if (n.proxyHost.contains(':')) "[${n.proxyHost}]" else n.proxyHost) + ":" + n.proxyPort } else if (kind == "v2") to = "proxy" }
        preset(); draw()
    }

    private fun config() { mine = Store.selected(this)?.takeIf { !Lock.isLockedLink(it.link) }; node = mine?.node?.takeIf { !it.locked && (it.type == "ssh" || it.type in V2 || it.type == "ovpn" && it.way.isNotEmpty()) } }
    /** Back from the form: the config may be another now. */
    override fun onResume() { super.onResume(); if (!isFinishing) { val was = mine?.link; config(); if (mine?.link != was) { byHand = null; keep(); draw() } } }
    override fun onDestroy() { trying++; super.onDestroy() }

    /** The switches that fit where the payload goes. */
    private fun preset() { method = "GET"; cut = ""; full = false; old = false; twice = false; upgrade = to != "proxy"; key = to == "cdn"; agent = to == "cdn"; alive = false; v["path"] = if (kind == "ovpn") "/ovpn" else if (kind == "v2" && to != "proxy") "/v2" else "/" }

    private fun keep() { for ((k, e) in f) v[k] = e.text.toString() }
    private fun text() = Payload.make(Payload.Make(to, method, v["path"].orEmpty(), v["host"].orEmpty(), upgrade, key, alive, agent, full, old, cut, v["extra"].orEmpty(), twice, if (panel()) "127.0.0.1:443" else "[host_port]"))
    /** The proxy of the panel itself opens the way only to its own port 443 ([Node.PANEL_CONNECT]). By itself when proxy and server have one address, like in the form; the switch decides otherwise. */
    private var byHand: Boolean? = null
    private fun canPanel() = to == "proxy" && kind == "v2" && node?.type.let { it == "vless" || it == "trojan" }
    private fun panel() = canPanel() && (byHand ?: Node.sameHost(node?.addr ?: "", proxy()?.second ?: ""))
    /** Own headers for a proxy are not for the server, and the other way round: each side keeps its own. */
    private fun goesTo(x: String) { if ((x == "proxy") != (to == "proxy")) { v["extra~$to"] = v["extra"].orEmpty(); if (to != "proxy") v["extra~server"] = v["extra"].orEmpty(); v["extra"] = v[if (x == "proxy") "extra~proxy" else "extra~server"].orEmpty() }; to = x }
    private fun proxy() = v["proxy"].orEmpty().trim().let { x -> if (to != "proxy" || x.isEmpty()) null else Node.proxyParts(x)?.let { (a, h, p) -> Triple(a, h, p ?: 8080) } }

    private fun row(l: List<Pair<String, String>>, now: String, set: (String) -> Unit) {
        val r = LinearLayout(this)
        l.forEachIndexed { i, (k, t) -> r.addView(option(t, k == now) { keep(); set(k); draw() }, lp(0, WRAP, 1f).also { if (i > 0) it.marginStart = dp(6) }) }
        pane.addView(r, lp(MATCH, WRAP).also { it.topMargin = dp(6) })
    }
    private fun option(t: String, on: Boolean, tick: Boolean = false, go: () -> Unit) = label("", 13f, C.text, true).also { b -> b.gravity = Gravity.CENTER; b.maxLines = 1; paint(b, t, on, tick); b.setOnClickListener { go() } }
    private fun paint(b: TextView, t: String, on: Boolean, tick: Boolean) {
        b.text = (if (tick) (if (on) "✓ " else "+ ") else "") + t; b.setTextColor(if (on) C.onAccent else C.text); b.isSelected = on; b.contentDescription = t + if (on) ", on" else ""
        b.background = if (on) press(C.fill, dp(12).toFloat()) else press(C.card, dp(12).toFloat(), C.ash, dp(1)); b.setPaddingRelative(dp(4), dp(10), dp(4), dp(10))
    }
    private fun title(t: String) = pane.addView(label(t, 12.5f, C.muted, true).also { it.setPaddingRelative(dp(4), dp(12), 0, 0) })
    private fun note(t: String, c: Int = C.muted) = pane.addView(label(t, 12f, c).also { it.setPaddingRelative(dp(4), dp(7), dp(4), 0) })
    private fun cell(k: String, t: String, hint: String): LinearLayout {
        val l = LinearLayout(this); l.orientation = LinearLayout.VERTICAL
        l.addView(label(t, 12.5f, C.text, true).also { it.setPaddingRelative(dp(4), dp(10), 0, dp(4)) })
        l.addView(input(hint, v[k] ?: "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).also { e -> f[k] = e; e.isSingleLine = true
            e.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { v[k] = s.toString(); show() } }) })
        return l
    }
    private fun choose(t: String, now: String, all: List<Pair<String, String>>, set: (String) -> Unit): LinearLayout {
        val l = LinearLayout(this); l.orientation = LinearLayout.VERTICAL
        l.addView(label(t, 12.5f, C.text, true).also { it.setPaddingRelative(dp(4), dp(10), 0, dp(4)) })
        val b = LinearLayout(this); b.gravity = Gravity.CENTER_VERTICAL; b.background = press(C.card, dp(13).toFloat(), C.ash, dp(1)); b.setPaddingRelative(dp(12), dp(9), dp(6), dp(9))
        b.addView(label(all.first { it.first == now }.second, 15f, C.text).also { it.maxLines = 1 }, lp(0, WRAP, 1f)); b.addView(Ico(this, "down").also { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, lp(dp(18), dp(18)))
        b.setOnClickListener { Dlg(this).setTitle(t).setSingleChoiceItems(all.map { it.second }.toTypedArray(), all.indexOfFirst { it.first == now }) { d, i -> d.dismiss(); keep(); set(all[i].first); draw() }.show() }
        l.addView(b, lp(MATCH, WRAP)); return l
    }
    private fun pair(a: View, b: View) { val r = LinearLayout(this); r.addView(a, lp(0, WRAP, 1f)); r.addView(b, lp(0, WRAP, 1f).also { it.marginStart = dp(8) }); pane.addView(r, lp(MATCH, WRAP)) }

    private fun draw() {
        trying++; pane.removeAllViews(); f.clear(); said = null; chip = null; last = ""; result = null   // boxes that are being made already report changes
        title("For")
        row(listOf("ssh" to "SSH", "v2" to "V2Ray", "ovpn" to "OpenVPN"), kind) { kind = it; if (it == "v2") goesTo("proxy"); preset() }
        title("It goes to")
        row(listOf("proxy" to "HTTP proxy", "server" to "My server", "cdn" to "CDN"), to) { goesTo(it); preset() }
        when {
            to == "proxy" -> note("The proxy gets this and opens the way to your server.")
            to == "cdn" && kind == "v2" -> note("Port 80 in the config: the payload goes out before TLS, so 443 does not work with a CDN. The address is your own domain, switched on (orange cloud) at Cloudflare or another CDN, and the path is /v2. A CDN config with WebSocket, gRPC or XHTTP needs no payload.", C.gold)
            to == "cdn" -> note("Your own domain, switched on (orange cloud) at Cloudflare or another CDN. The address in the config is that domain; port 80, or 443 with TLS and SNI = your domain.")
            kind == "v2" -> note("For VLESS and Trojan on a server that takes payloads, with the path /v2. A normal V2Ray server closes the connection on a payload.")
            else -> note("For a server with a WebSocket or payload program (your panel's SSH WS and OpenVPN WS have it).")
        }
        form()
    }

    private fun form() {
        if (to == "proxy") pane.addView(cell("proxy", "HTTP proxy", "user:pass@host:port"))
        else { pair(cell("host", "Host (empty = address)", "your.domain.com"), cell("path", "Path", "/"))
            pair(choose("Method", method, listOf("GET", "POST", "PUT", "HEAD", "OPTIONS", "PATCH", "DELETE", "TRACE").map { it to it }) { method = it }, choose("Sent in parts", cut, CUTS) { cut = it }) }
        title("In it")
        val l = ArrayList<Triple<String, Boolean, () -> Unit>>()
        if (to != "proxy") { l.add(Triple("WebSocket", upgrade) { upgrade = !upgrade }); l.add(Triple("WS key", key && upgrade) { key = !(key && upgrade); if (key) upgrade = true }) }
        if (to == "proxy" || !upgrade) l.add(Triple("Keep alive", alive) { alive = !alive })
        l.add(Triple("User agent", agent) { agent = !agent }); if (to != "proxy") l.add(Triple("Full address", full) { full = !full }); l.add(Triple("HTTP/1.0", old) { old = !old }); if (to == "cdn") l.add(Triple("2 requests", twice) { twice = !twice })
        if (canPanel()) l.add(Triple("Panel proxy", panel()) { byHand = !panel() })
        for (part in l.chunked(3)) { val r = LinearLayout(this)
            for (i in 0 until 3) r.addView(part.getOrNull(i)?.let { (t, on, go) -> option(t, on, true) { keep(); go(); draw() }.also { if (t == "Panel proxy") chip = it } } ?: View(this), lp(0, WRAP, 1f).also { if (i > 0) it.marginStart = dp(6) })
            pane.addView(r, lp(MATCH, WRAP).also { it.topMargin = dp(6) }) }
        if (to == "cdn" && twice) note("First a test page that Cloudflare answers itself, then the real request on the same connection. Both on your own domain. Only for Cloudflare.")
        if (to == "proxy") pane.addView(choose("Sent in parts", cut, CUTS) { cut = it })
        pane.addView(cell("extra", "Own headers (one on each line, may be empty)", "X-Online-Host: your.domain.com")); f["extra"]?.let { it.isSingleLine = false; it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_MULTI_LINE; it.minLines = 2; it.gravity = Gravity.TOP or Gravity.START }

        about = label(Words.panelProxy(), 12f, C.gold).also { it.setPaddingRelative(dp(4), dp(7), dp(4), 0); pane.addView(it) }
        node?.let { n -> if (to == "proxy" && kind == "v2" && n.type in V2 && n.sec == "none" && !(n.type == "vless" && n.venc.isNotEmpty() && n.venc != "none"))
            note(if (n.type == "vmess") "This config has no TLS: the proxy sees which server you use." else "This config has no TLS: the proxy can read your UUID / password and everything you open, in the test too.", C.gold) }

        title("Your payload")
        val card = LinearLayout(this); card.orientation = LinearLayout.VERTICAL; card.background = glass(C.key, dp(14).toFloat(), C.ash, dp(1)); card.setPaddingRelative(dp(12), dp(10), dp(12), dp(11))
        result = label("", 13.5f, C.text).also { it.setTextIsSelectable(true); card.addView(it) }
        card.addView(label("What goes out", 11.5f, C.accent, true).also { it.setPaddingRelative(0, dp(9), 0, dp(2)) })
        shown = label("", 11.5f, C.muted).also { it.typeface = android.graphics.Typeface.MONOSPACE; card.addView(it) }
        pane.addView(card, lp(MATCH, WRAP).also { it.topMargin = dp(6) })
        val n = node; val fits = n != null && (if (n.type in V2) "v2" else n.type) == kind
        val name = n?.displayName?.take(22) ?: ""
        if (fits && kind != "ovpn") pane.addView(button("Test with: $name", true).also { b -> tryIt = b; b.setOnClickListener { test() } }, lp(MATCH, WRAP).also { it.topMargin = dp(12) })
        said = label("", 13f, C.text).also { it.setPaddingRelative(dp(13), dp(11), dp(13), dp(12)); it.visibility = View.GONE; pane.addView(it, lp(MATCH, WRAP).also { p -> p.topMargin = dp(10) }) }
        val two = LinearLayout(this)
        two.addView(button("Copy", false).also { it.setOnClickListener { copy() } }, lp(0, WRAP, 1f))
        if (fits) two.addView(button("Use in my config", false).also { it.setOnClickListener { use() } }, lp(0, WRAP, 1.5f).also { it.marginStart = dp(8) })
        pane.addView(two, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
        if (fits && kind != "ovpn") note("The test goes out directly, not through a running VPN: the " + (if (to == "proxy") "proxy" else "server") + " sees your real IP.")
        if (!fits) note("Choose " + (if (kind == "ssh") "an SSH" else if (kind == "v2") "a VLESS, VMess or Trojan" else "an OpenVPN WebSocket") + " config on the main screen, then you can " + (if (kind == "ovpn") "put it in" else "test it and put it in") + " from here.")
        show()
    }

    /** The text again, after every change. */
    private fun show() {
        val r = result ?: return; val t = text(); val now = t + "\n" + (if (to == "proxy") v["proxy"].orEmpty() else ""); if (now == last) return   // the proxy's login is no part of the text, but goes out too
        last = now; val on = panel(); about?.visibility = if (on) View.VISIBLE else View.GONE; chip?.let { paint(it, "Panel proxy", on, true) }
        r.text = t; said?.visibility = View.GONE; trying++; tryIt?.let { if (it.text.toString() == tr("Testing…")) it.text = "Test again" }
        val n = node; val (h, p) = if (n == null) "your.server" to 443 else n.addr to n.port; val px = proxy()
        shown?.text = Payload.parts(t).joinToString("\n— then —\n") { Payload.expand(it.text, h, p, px?.second ?: "", px?.third ?: 0).let { x -> if (px == null || px.first.isEmpty()) x else Payload.withLine(x, "Proxy-Authorization: Basic •••\r\n") }.replace("\r\n", "\n").trimEnd('\n') }
    }

    /** The proxy box is needed and not right? Then say it. */
    private fun badProxy(): Boolean {
        if (to != "proxy" || proxy() != null) return false
        toast(if (v["proxy"].orEmpty().isBlank()) "Write the HTTP proxy first, like host:port" else "Write the proxy like host:port or user:pass@host:port"); return true
    }

    /** A copy of the chosen config with this payload is really connected, and a website asked through it. Nothing is saved. */
    private fun test() {
        if (badProxy()) return
        val p = mine ?: return; val n = Node.parse(p.link) ?: return
        if (!n.takePayload(text(), proxy(), to != "proxy")) return   // the same as "Use in my config" does
        val me = ++trying; tryIt?.text = "Testing…"; said?.visibility = View.GONE
        val c = applicationContext
        Thread {
            val (ms, why) = Core.tryOut(c, n)
            runOnUiThread { if (me == trying && !isFinishing) {
                tryIt?.text = "Test again"; val s = said ?: return@runOnUiThread; s.visibility = View.VISIBLE
                s.background = box(C.soft(if (ms > 0) C.green else C.red), dp(14).toFloat())
                s.text = if (ms > 0) "It works · $ms ms. A website answered through it." else "It does not work: $why\n" + hint(why)
                s.post { s.requestRectangleOnScreen(android.graphics.Rect(0, 0, s.width, s.height + dp(70)), false) }   // the answer may be below the screen
            } }
        }.apply { isDaemon = true }.start()
    }
    private fun hint(why: String) = when {
        "407" in why || "username or password" in why -> "Check the login of the proxy."
        " 403" in why || " 405" in why -> if (to == "proxy" && canPanel() && !panel()) "The proxy does not allow your server's port. Is it the ReXUI panel's own proxy? Then switch Panel proxy on." else if (to == "proxy") "The proxy does not allow your server's port." else "The server or CDN refuses this request: check host and path."
        " 400" in why -> "The other side does not understand it. Try fewer headers, or WS key."
        " 404" in why -> "The path is not the one of your server."
        " 52" in why -> "The CDN does not reach your server: check the port and that the server runs."
        else -> if (to == "proxy") "Check the proxy's address, and that it allows your server's port." else "Is there a program for payloads on this port of your server?"
    }

    private fun use() {
        if (badProxy()) return
        val p = mine ?: return
        if (to != "proxy" && node?.let { it.proxyHost.isNotEmpty() && (it.type in V2 || it.type == "ssh" && it.sshMode in Node.SSH_PROXY_MODES || it.type == "ovpn" && it.way in Node.SSH_PROXY_MODES) } == true) toast("The HTTP proxy of this config is taken out: this payload is for the server")
        startActivity(Intent(this, EditActivity::class.java).putExtra("id", p.id).putExtra("payload", text()).putExtra("direct", to != "proxy").also { i -> if (to == "proxy") i.putExtra("proxy", v["proxy"].orEmpty().trim()) })
    }

    private fun copy() {
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("payload", text())); toast("Payload copied")
    }

    companion object {
        private val V2 = setOf("vless", "vmess", "trojan")
        private val CUTS = listOf("" to "No", "split" to "Two parts", "instant_split" to "At once", "delay_split" to "After 1 s")
    }
}
