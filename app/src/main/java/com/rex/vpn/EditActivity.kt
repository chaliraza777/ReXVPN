package com.rex.vpn

import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.UUID

/** Edit a config (or write a new one by hand). Host / SNI are free-form, NetMod / HTTP Custom style: any hostname may be entered. */
class EditActivity : Base() {
    override val turns = true
    private lateinit var n: Node
    private var pid: String? = null
    private var group = "default"
    private lateinit var pane: LinearLayout
    private val f = HashMap<String, EditText>()
    private lateinit var msg: TextView
    private var sshTouched = false   // SSH was already the protocol (keep its mode when re-picked)
    private var portBad = false      // port box present but empty/invalid at last read()
    private var udpBad = false       // UDP Custom line present but unparsable at last read()
    /** Number boxes holding something that is not a number at last read() (never silently ignored). */
    private val badNums = LinkedHashSet<String>()
    /** The "Link" line at the bottom: follows what is typed (it showed the old password before). */
    private var linkView: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pid = intent.getStringExtra("id")
        val p = pid?.let { id -> Store.profiles(this).firstOrNull { it.id == id } }
        n = p?.node ?: fresh(intent.getStringExtra("type") ?: "vless")
        sshTouched = n.type == "ssh"
        // A locked profile whose blob does not open here parses to a sealed placeholder:
        // refuse by the saved link itself, never fall through to a fresh editable config.
        if (n.locked || (p != null && Lock.isLockedLink(p.link))) { toast("Locked config: it can't be edited"); finish(); return }
        group = p?.group ?: (intent.getStringExtra("group") ?: "default")
        intent.getStringExtra("payload")?.let { x ->   // from the payload generator: it stands in the form, saved is only with Save
            if (savedInstanceState == null && !n.takePayload(x, intent.getStringExtra("proxy")?.let { Node.proxyParts(it) }?.let { (a, h, q) -> Triple(a, h, q ?: 8080) }, intent.getBooleanExtra("direct", false)))
                toast(if (n.type == "ovpn") "Choose WebSocket under Connection first, then paste the payload" else "This config takes no payload")
            typeByHand = true
        }
        wasSame = sameServer(n.addr, n.proxyHost)   // a saved config stays as it is, also with the same address

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = pageBg()
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPaddingRelative(dp(8), dp(8), dp(8), dp(2))
        bar.addView(top("close") { finish() })
        bar.addView(label(if (p == null) "New config" else "Edit config", 18f, C.text, true).also { it.setPaddingRelative(dp(4), 0, 0, 0) }, lp(0, WRAP, 1f))
        bar.addView(top("paste") { pasteIn() })
        bar.addView(top("check") { save() })
        root.addView(bar)
        pane = LinearLayout(this)
        pane.orientation = LinearLayout.VERTICAL
        pane.setPaddingRelative(dp(16), 0, dp(16), dp(40))
        val sv = ScrollView(this)
        sv.addView(pane)
        root.addView(sv, lp(MATCH, 0, 1f))
        root.safeArea()
        setContentView(root)
        draw()
    }

    /** A new, empty config of this kind. */
    private fun fresh(t: String) = Node().also {
        if (t == "ssh" || t.startsWith("ssh:")) { it.type = "ssh"; it.sshMode = t.substringAfter(':', "ssh").ifEmpty { "ssh" }; it.port = Node.sshDefaultPort(it.sshMode); it.path = "/"; it.insecure = true }   // new SSH: all dropdowns none, empty payload, skip TLS verification ON by default
        else it.type = t
        if (it.type == "trojan") it.sec = "tls"; if (it.type == "udp") it.port = 36712; if (it.type == "ss") it.method = "2022-blake3-aes-128-gcm"; if (it.type == "wg") it.port = 51820
    }

    private val protocols = PROTOCOLS

    private fun top(icon: String, go: () -> Unit): android.view.View {
        val v = Ico(this, icon)
        v.background = press(0, dp(22).toFloat())
        v.setOnClickListener { go() }
        v.layoutParams = lp(dp(42), dp(42))
        return v
    }

    private fun read() {
        badNums.clear()
        fun g(k: String) = f[k]?.text?.toString()?.trim()
        fun num(k: String, title: String): Int? {
            val t = g(k) ?: return null
            if (t.isEmpty()) return null
            return t.toIntOrNull() ?: run { badNums.add(title); null }
        }
        fun raw(k: String) = f[k]?.text?.toString()   // passwords/payload are exact: never trimmed
        val oldAddr = n.addr; val oldPort = n.port; val oldSni = n.sni; val oldPcs = Node.pinNormalize(n.pcs)
        g("name")?.let { n.name = it }
        g("addr")?.let { n.addr = it }
        if (f.containsKey("port")) { val v = g("port")?.toIntOrNull(); portBad = v == null; v?.let { n.port = it } }
        // id is a password (trojan/ss/hy2) or user:password (socks/http/DNS-SSH) for these: keep it exact.
        // UUIDs and keys (vless/vmess/v2dns/wg) are trimmed, pasted spaces and all.
        // SSH uses the same single user:password field; split on the FIRST colon only,
        // so a password may itself contain colons. Username is trimmed, password exact.
        if (f.containsKey("user")) n.id = Node.login(raw("user") ?: "", raw("pw") ?: "")
        else if (n.type == "ssh") raw("id")?.let { v ->
            n.id = if (v.contains(':')) v.substringBefore(':').trim() + ":" + v.substringAfter(':') else v.trim()
        }
        else if (n.type in setOf("trojan", "ss", "hy2", "socks", "http", "dnstt", "vay", "slip")) raw("id")?.let { n.id = it } else g("id")?.let { n.id = it }
        g("method")?.let { n.method = it }
        g("flow")?.let { n.flow = it }
        g("venc")?.let { n.venc = it.ifEmpty { "none" } }
        g("path")?.let { n.path = it }
        g("host")?.let { n.host = it }
        g("sni")?.let { n.sni = it }
        g("fp")?.let { n.fp = it }
        g("alpn")?.let { n.alpn = it }
        g("pbk")?.let { n.pbk = it }
        g("sid")?.let { n.sid = it }
        g("obfs")?.let { n.obfs = it }
        g("hop")?.let { n.hop = it.replace(" ", "") }
        g("pcs")?.let { n.pcs = Node.pinNormalize(it) }
        // Address/port/SNI changed but pin untouched: the old pin belongs to the old server.
        if ((n.addr != oldAddr || n.port != oldPort || n.sni != oldSni) && Node.pinNormalize(n.pcs) == oldPcs) n.pcs = ""
        g("wgip")?.let { n.wgIp = it }
        g("psk")?.let { n.psk = it }
        num("mtu", "MTU")?.let { n.mtu = it }
        g("ns")?.let { n.ns = it }
        g("res")?.let { n.res = it.ifEmpty { "1.1.1.1:53" } }
        num("ql", "Query length")?.let { n.qlen = if (it < 30) 0 else minOf(it, 253) }
        num("rps", "Query rate limit")?.let { n.rps = it }
        num("keep", "Keep-alive interval")?.let { n.keep = it }
        g("proxyhost")?.let { n.proxyHost = it }
        num("proxyport", "Proxy port")?.let { if (it in 1..65535) n.proxyPort = it else badNums.add("Proxy port") }
        raw("payload")?.let { n.payload = it }
        if (f.containsKey("pxuser")) n.proxyAuth = Node.login(raw("pxuser") ?: "", raw("pxpass") ?: "")
        splitProxy()
        g("mode")?.let { n.mode = it }
        g("spx")?.let { n.spx = it }
        g("extra")?.let { n.extra = it }
        // SSH raw / host-key fingerprint / insecure have no editor fields any more:
        // values from an old link stay on the node untouched and are saved back as-is.
        g("plugin")?.let { n.plugin = it }
        g("reserved")?.let { n.reserved = it.replace(" ", "") }
        num("wgkeep", "Persistent keepalive")?.let { if (it in 0..3600) n.wgKeep = it else badNums.add("Persistent keepalive (0–3600)") }
        g("headertype")?.let { n.headerType = if (it == "none") "" else it }
        g("seed")?.let { n.seed = it }
        if (f.containsKey("udpline")) {
            val m = g("udpline")?.takeIf { it.isNotEmpty() }?.let { Node.parseMany(it).firstOrNull { x -> x.type == "udp" } }
            udpBad = m == null   // a cleared/broken line must not silently keep the old server at save
            m?.let { n.addr = it.addr; n.port = it.port; n.id = it.id }
        }
    }

    /** "user:pass@host:port" in the proxy's address box fills the other boxes too. */
    private fun splitProxy() {
        if (!n.proxyHost.contains(':') && !n.proxyHost.contains('@')) return
        val (auth, host, port) = Node.proxyParts(n.proxyHost) ?: return
        n.proxyHost = host; if (port != null) n.proxyPort = port; if (auth.isNotEmpty()) n.proxyAuth = auth
    }
    /** Is it only a name or an address? */
    private fun proxyOk() = n.proxyHost.isNotEmpty() && n.proxyPort in 1..65535 && n.proxyHost != Node.BAD_PROXY && (Core.isIp(n.proxyHost) || n.proxyHost.none { it.isWhitespace() || it in "/@:[]" })

    private fun title(t: String, compact: Boolean = false, highlight: Boolean = false) =
        pane.addView(label(t, 12.5f, if (highlight) C.accent else C.text, true)
            .also { it.setPaddingRelative(dp(4), dp(if (compact) 8 else 10), 0, dp(4)) })
    /** The fields that matter most: a soft violet ground; the ash border is the same as everywhere. */
    private fun hot() = glass(C.key, dp(13).toFloat(), C.ash, dp(1))
    /** The [parts] next to each other in one row. */
    private fun beside(vararg parts: () -> Unit) {
        val all = pane
        val row = LinearLayout(this)
        for ((i, p) in parts.withIndex()) {
            val c = LinearLayout(this)
            c.orientation = LinearLayout.VERTICAL
            pane = c
            try { p() } finally { pane = all }
            row.addView(c, lp(0, WRAP, 1f).also { if (i > 0) it.marginStart = dp(8) })
        }
        pane.addView(row, lp(MATCH, WRAP))
    }
    private fun note(t: String) = pane.addView(label(t, 12f, C.muted).also { it.setPaddingRelative(dp(4), dp(4), 0, 0) })

    /** [compact]/[highlight] are the NetMod spacing/highlight (SSH editor, Address+Port pair); defaults keep other fields as before. */
    private fun field(k: String, title: String, v: String, num: Boolean = false, hint: String = "",
                      compact: Boolean = false, highlight: Boolean = false, lines: Int = 1) {
        title(title, compact, highlight)
        val e = input(hint, v, if (num) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        if (highlight) e.background = hot()
        if (lines > 1) e.minLines = lines
        f[k] = e
        pane.addView(e)
    }

    /** One box with the current choice; tap it to pick another (like a dropdown). */
    private fun choice(title: String, opts: List<Pair<String, String>>, cur: String, compact: Boolean = false, set: (String) -> Unit) {
        title(title, compact)
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.background = press(C.card, dp(13).toFloat(), C.ash, dp(1))
        r.setPaddingRelative(dp(13), dp(9), dp(9), dp(9))
        r.addView(label(opts.firstOrNull { it.first == cur }?.second ?: cur, 15f, C.text), lp(0, WRAP, 1f))
        val chev = Ico(this, "down"); chev.glyphScale = 0.9f
        chev.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        r.addView(chev, lp(dp(20), dp(20)))
        r.setOnClickListener {
            read()
            val names = opts.map { it.second }.toTypedArray()
            Dlg(this).setTitle(title)
                .setSingleChoiceItems(names, opts.indexOfFirst { it.first == cur }) { d, w -> d.dismiss(); set(opts[w].first); draw() }
                .show()
        }
        pane.addView(r, lp(MATCH, WRAP))
    }

    /** A yes / no row with a switch. */
    private fun toggle(title: String, sub: String, on: Boolean, set: (Boolean) -> Unit) {
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPaddingRelative(dp(4), dp(11), dp(4), dp(3))
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.addView(label(title, 14f, C.text, true))
        c.addView(label(sub, 11f, C.muted))
        r.addView(c, lp(0, WRAP, 1f))
        r.addView(switchView(on).also { (it.layoutParams as LinearLayout.LayoutParams).marginStart = dp(12) })
        r.setOnClickListener { read(); set(!on); draw() }
        pane.addView(r, lp(MATCH, WRAP))
    }

    /** Quick picks under a field. */
    private fun picks(k: String, vals: List<String>, multi: Boolean = false) {
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        val r = LinearLayout(this)
        r.setPaddingRelative(0, dp(6), 0, 0)
        for (v in vals) {
            val cur = f[k]?.text?.toString()?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: listOf()
            val c = chip(v, if (multi) v in cur else f[k]?.text?.toString() == v)
            c.setOnClickListener {
                if (!multi) { f[k]?.setText(v); return@setOnClickListener }
                val now = f[k]?.text?.toString()?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toMutableList() ?: mutableListOf()
                if (v in now) { if (now.size > 1) now.remove(v) } else now.add(v)
                f[k]?.setText(now.joinToString(", "))
                read(); draw()
            }
            r.addView(c, lp(WRAP, WRAP).also { it.marginEnd = dp(6) })
        }
        hs.addView(r)
        pane.addView(hs)
    }

    /** VLESS / VMess / Trojan: which of the two buttons is on (null = as the config is). */
    private var payOn: Boolean? = null
    private var proxyOn: Boolean? = null
    private var offPay = ""
    private var offProxy = "" to ""
    private fun payIsOn() = payOn ?: n.payload.isNotBlank()
    private fun proxyIsOn() = proxyOn ?: n.proxyHost.isNotEmpty()

    /** The proxy is on the server itself (the panel's own one): it opens the way only for [Node.PANEL_CONNECT], so that type is chosen when the two addresses become the same.
     *  A payload the user wrote, or a type picked from the list, is never touched. */
    private var wasSame = false
    private var typeByHand = false
    private var autoFrom: Pair<String, Boolean>? = null
    private fun takesPanel() = n.type == "vless" || n.type == "trojan"
    private fun sameServer(a: String, p: String) = takesPanel() && proxyIsOn() && Node.sameHost(a, p)
    /** After [read]. True = something changed, draw again. */
    private fun panelProxy(): Boolean {
        val same = sameServer(n.addr, n.proxyHost)
        if (same == wasSame) return false
        wasSame = same
        if (typeByHand) return false
        if (same) {
            if (payIsOn() && n.payload.isNotBlank() && n.payload != Node.CONNECT_PAYLOAD && n.payload != Node.V2_PAYLOADS.values.first()) return false
            autoFrom = n.payload to payIsOn(); n.payload = Node.PANEL_CONNECT; payOn = true
            return true
        }
        val a = autoFrom ?: return false; autoFrom = null
        if (n.payload != Node.PANEL_CONNECT) return false
        n.payload = a.first; payOn = a.second
        return true
    }
    /** Looks a moment after typing in one of the two address boxes ([left] = the box was left, then "host:port" in it counts too). */
    private fun lookSame(left: Boolean) {
        if (isFinishing) return
        val a = f["addr"]?.text?.toString() ?: return; val p = f["proxyhost"]?.text?.toString() ?: return
        if (sameServer(a, if (left) Node.proxyParts(p)?.second ?: p else p) == wasSame) return
        read()
        if (!panelProxy()) return
        val k = f.entries.firstOrNull { it.value.isFocused }?.key; val at = k?.let { f[it]?.selectionEnd } ?: 0
        draw()
        val e = k?.let { f[it] } ?: return
        e.requestFocus(); e.setSelection(at.coerceIn(0, e.text.length))
        e.post { (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(e, 0) }
    }
    private val lookTyped = Runnable { lookSame(false) }
    private fun watchSame() {
        for (k in listOf("addr", "proxyhost")) f[k]?.let { e ->
            e.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { pane.removeCallbacks(lookTyped); pane.postDelayed(lookTyped, 700) }
            })
            e.setOnFocusChangeListener { _, on -> if (!on) pane.post { lookSame(true) } }
        }
    }

    /** Payload | HTTP proxy: two buttons, each opens its boxes. Both off = straight to the server, as always. */
    private fun drawCover() {
        val row = LinearLayout(this)
        for ((t, on) in listOf("Payload" to payIsOn(), "HTTP proxy" to proxyIsOn())) {
            val b = label((if (on) "✓  " else "+  ") + t, 14f, if (on) C.onAccent else C.muted, true)
            b.gravity = Gravity.CENTER; b.maxLines = 1; b.isSelected = on
            b.contentDescription = t + if (on) ", on" else ", off"
            b.background = if (on) press(C.fill, dp(13).toFloat()) else press(C.card, dp(13).toFloat(), C.ash, dp(1))
            b.setPaddingRelative(dp(6), dp(11), dp(6), dp(11))
            b.setOnClickListener {
                read()
                // switched off: what was typed waits here for the case that it is switched on again
                if (t == "Payload") {
                    payOn = !on
                    if (on) { offPay = n.payload; n.payload = "" } else n.payload = (if (offPay == Node.PANEL_CONNECT && !sameServer(n.addr, n.proxyHost)) "" else offPay).ifBlank { if (sameServer(n.addr, n.proxyHost)) Node.PANEL_CONNECT else if (proxyIsOn()) Node.CONNECT_PAYLOAD else Node.V2_PAYLOADS.values.first() }
                } else {
                    proxyOn = !on
                    if (on) { offProxy = n.proxyHost to n.proxyAuth; n.proxyHost = ""; n.proxyAuth = "" } else { n.proxyHost = offProxy.first; n.proxyAuth = offProxy.second }
                    panelProxy()
                    if (!on && n.payload == Node.V2_PAYLOADS.values.first()) n.payload = Node.CONNECT_PAYLOAD
                    else if (on && (n.payload in Node.CONNECTS || n.payload == Node.PANEL_CONNECT)) n.payload = Node.V2_PAYLOADS.values.first()
                }
                draw()
            }
            row.addView(b, lp(0, WRAP, 1f).also { if (row.childCount > 0) it.marginStart = dp(8) })
        }
        pane.addView(row, lp(MATCH, WRAP).also { it.topMargin = dp(12) })
        if (payIsOn()) {
            payTypes(Node.V2_PAYLOADS, n.payload, proxyIsOn(), false, takesPanel()) { n.payload = it; typeByHand = true }
            field("payload", "Payload", n.payload, hint = Node.CONNECT_PAYLOAD, highlight = true, lines = 2)
            tall("payload")
            if (takesPanel() && proxyIsOn() && n.payload == Node.PANEL_CONNECT) note(Words.panelProxy())
        }
        if (proxyIsOn()) {
            addrPortPair("proxyhost", "Proxy address", n.proxyHost, "proxy.example.com", "proxyport", "Proxy port", n.proxyPort.toString(), highlight = true)
            proxyLogin(false)
            if (n.sec == "none" && !(n.type == "vless" && n.venc.isNotEmpty() && n.venc != "none")) note(if (n.type == "vmess") "Without TLS the proxy sees which server you use. TLS is safer." else "Without TLS the proxy can read your UUID / password and everything you open. Choose TLS or Reality below, if your server has it.")
        }
    }

    private fun proxyLogin(compact: Boolean) =
        beside({ field("pxuser", "Proxy username", n.proxyAuth.substringBefore(':'), hint = "if needed", compact = compact) },
            { field("pxpass", "Proxy password", n.proxyAuth.substringAfter(':', ""), hint = "password", compact = compact) })

    /** The list of ready payloads; anything else is "Own": written or pasted into the box below. */
    private fun payTypes(list: Map<String, String>, now: String, proxy: Boolean, compact: Boolean, panel: Boolean = false, set: (String) -> Unit) {
        val l = list.map { it.value to it.key }.toMutableList()
        if (proxy) l.addAll(0, Node.CONNECTS.toList() + (if (panel) listOf(Node.PANEL_CONNECT to Node.PANEL_CONNECT_NAME) else listOf()))
        if (l.none { it.first == now }) l.add(now to "Own")
        choice("Payload type", l, now, compact) { set(it) }
        // "?" next to the box: the guide, and what is chosen there comes back into this form
        val r = pane.getChildAt(pane.childCount - 1); pane.removeView(r)
        val both = LinearLayout(this); both.gravity = Gravity.CENTER_VERTICAL; both.addView(r, lp(0, WRAP, 1f))
        both.addView(label("?", 16f, C.accent, true).also { it.gravity = Gravity.CENTER; it.background = press(C.card, dp(13).toFloat(), C.ash, dp(1)); it.contentDescription = Words.t(GuideActivity.TITLE)
            it.setOnClickListener { if (n.type == "ovpn") keepOvpn() else read()
                @Suppress("DEPRECATION") startActivityForResult(android.content.Intent(this, GuideActivity::class.java).putExtra("kind", if (n.type == "ovpn") "ovpn" else coverKind(n.type)).putExtra("proxy", proxy), GUIDE) } },
            lp(dp(42), MATCH).also { it.marginStart = dp(8) })
        pane.addView(both, lp(MATCH, WRAP))
    }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val x = data?.getStringExtra("payload")
        if (requestCode == GUIDE && resultCode == RESULT_OK && x != null) usePayload(x)
    }
    /** "Use" in the guide: the payload stands in the form, saved is only with Save. A CONNECT is for a proxy, so its boxes open. */
    private fun usePayload(x: String) {
        val connect = x.startsWith("CONNECT")
        when {
            n.type == "ovpn" -> { keepOvpn(); if (n.way !in Node.SSH_WS_MODES) return; n.payload = x; n.path = ""; n.host = "" }
            n.type == "ssh" -> {
                read(); sshPayload(x)
                if (connect && !Node.sshParts(n.sshMode).third) { val m = Node.sshModeFor(Node.sshWsAuto(n.payload), Node.sshParts(n.sshMode).second, true); if (n.port == Node.sshDefaultPort(n.sshMode)) n.port = Node.sshDefaultPort(m); n.sshMode = m }
            }
            coverKind(n.type) == "v2" -> {
                read(); n.payload = x; payOn = true; typeByHand = true
                if (connect && !proxyIsOn()) { proxyOn = true; n.proxyHost = offProxy.first; n.proxyAuth = offProxy.second }
            }
            else -> return
        }
        draw()
    }
    private fun sshPayload(x: String) {
        val m = Node.sshModeWithPayload(n.sshMode, x)
        if (n.port == Node.sshDefaultPort(n.sshMode)) n.port = Node.sshDefaultPort(m)
        n.sshMode = m; n.payload = x; n.path = "/"; n.host = ""
    }

    /** A long payload wraps and the box grows downward (no sideways scrolling). */
    private fun tall(k: String) = f[k]?.let {
        it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        it.isSingleLine = false
        it.setHorizontallyScrolling(false)
        it.maxLines = 30
        it.gravity = Gravity.TOP or Gravity.START
    }

    /** SSH and V2Ray each keep their own payload and proxy while the protocol is changed in the open form. */
    private val coverOf = HashMap<String, List<Any>>()
    private fun coverKind(t: String) = if (t == "ssh") "ssh" else if (t in setOf("vless", "vmess", "trojan")) "v2" else ""
    private var coverNow = ""
    private fun swapCover(from: String, to: String) {
        val a = coverKind(from).ifEmpty { coverNow }; val b = coverKind(to)
        if (b.isEmpty()) { coverNow = a; return }
        coverNow = b
        if (a == b || a.isEmpty()) return
        coverOf[a] = listOf(n.payload, n.proxyHost, n.proxyPort, n.proxyAuth, payIsOn(), proxyIsOn())
        val c = coverOf[b] ?: listOf("", "", 8080, "", false, false)
        n.payload = c[0] as String; n.proxyHost = c[1] as String; n.proxyPort = c[2] as Int; n.proxyAuth = c[3] as String
        payOn = c[4] as Boolean; proxyOn = c[5] as Boolean
    }

    /** The form of the other kind (an OpenVPN file / everything else) while this one is open: changing the protocol and back loses nothing. */
    private var ovSide: Node? = null
    private var otherSide: Node? = null

    /** Another protocol was chosen; what is typed stays. */
    private fun pick(it: String) {
        val name = n.name
        if (it == "ovpn") { if (n.type != "ovpn") { otherSide = n; n = ovSide ?: fresh("ovpn"); n.name = name }; return }
        if (n.type == "ovpn") {
            ovSide = n; val o = otherSide
            if (o == null) { n = fresh(it); n.name = name; sshTouched = it == "ssh"; return }
            n = o; n.name = name
        }
        swapCover(n.type, it)
        val def = mapOf("wg" to 51820, "udp" to 36712, "socks" to 1080, "http" to 8080)
        if (it == "ssh") {
            if (!sshTouched) { n.sshMode = "ssh"; n.port = Node.sshDefaultPort("ssh"); n.insecure = true; sshTouched = true }   // new SSH config: payload empty = no WS, TLS/proxy none, skip TLS verification ON
            n.type = "ssh"
            n.sec = if (n.sshMode in Node.SSH_TLS_MODES) "tls" else "none"
            if (n.path.isEmpty()) n.path = "/"
        } else {
            val prev = n.type
            if (n.port == (def[prev] ?: 443) || (prev == "ssh" && n.port == Node.sshDefaultPort(n.sshMode))) n.port = def[it] ?: 443
            n.type = it
            if (it == "ss" && n.method in setOf("", "auto", "none")) n.method = "2022-blake3-aes-128-gcm"
            if (it == "vmess" && n.method !in setOf("auto", "aes-128-gcm", "chacha20-poly1305", "none")) n.method = "auto"
            if (it == "trojan" && prev != "trojan" && n.sec == "none") n.sec = "tls"
            if (it == "v2dns" && prev != "v2dns") n.fast = true   // about 3 times faster downloads, with the same server
        }
    }

    private fun draw() {
        pane.removeAllViews()
        f.clear()
        linkView = null
        if (n.type == "ovpn") { drawOvpn(); return }
        choice("Protocol", if (pid == null) protocols else protocols.filter { it.first != "ovpn" },
            if (n.type == "ssh") "ssh" else n.type, compact = n.type == "ssh") {
            pick(it)
        }
        field("name", "Remarks", n.name, hint = "My server", compact = n.type == "ssh")
        // Ali: manual config banate waqt user:pass Remarks ke bilkul neeche.
        if (EditorStyle.credUnderRemarks(n.type)) credField()
        if (n.type in Node.TUNNELS) { drawUdp(); return }   // DNS tunnels: no address / port, the domain is enough
        if (n.type == "udp") { drawUdp(); return }   // UDP Custom: one paste line, no separate server/port
        if (n.type == "ssh") { addrPort(); drawSsh(); return }   // NetMod style: Address + Port side by side
        addrPort()   // same highlighted Address + Port pair for every protocol that has them
        if (n.type == "hy2" || n.type == "wg") { drawUdp(); return }
        when (n.type) {
            "vless" -> { field("id", "UUID", n.id, highlight = true); drawCover(); field("flow", "Flow (empty or xtls-rprx-vision)", n.flow); field("venc", "Encryption (none, or the VLESS Encryption key from your panel)", n.venc.ifEmpty { "none" }) }
            "socks", "http" -> { choice("Security", listOf("none" to "None", "tls" to "TLS"), n.sec) { n.sec = it }; if (n.sec == "tls") { field("sni", "SNI (any host, empty = address)", n.sni); toggle("Skip TLS verification", "For a self-signed server certificate: its fingerprint is fetched and pinned on first connect.", n.insecure) { n.insecure = it } } }
            "vmess" -> { field("id", "UUID", n.id, highlight = true); drawCover(); field("method", "Security (auto, aes-128-gcm, chacha20-poly1305, none)", n.method.ifEmpty { "auto" }) }
            "trojan" -> { field("id", "Password", n.id, highlight = true); drawCover() }
            "ss" -> { field("method", "Method", n.method); field("id", "Password", n.id); field("plugin", "Plugin (SIP003, empty = none; kept for sharing)", n.plugin) }
        }
        if (n.type !in setOf("ss", "socks", "http") || n.type == "ss" && (n.net != "tcp" || n.sec != "none" || ssMore)) {
            if (n.type == "ss") ssMore = true   // rare: only when this config has it; then all of it can be seen and changed
            beside({ choice("Transport", listOf("tcp" to "TCP", "ws" to "WebSocket", "grpc" to "gRPC", "xhttp" to "XHTTP", "httpupgrade" to "HTTPUpgrade"), n.net) { n.net = it } },
                // VMess with Reality is rare: offered only when this config has it (then it can be chosen again).
                { choice("Security", if (n.type == "vmess" && n.sec != "reality" && n.pbk.isEmpty()) listOf("none" to "None", "tls" to "TLS")
                    else listOf("none" to "None", "tls" to "TLS", "reality" to "Reality"), n.sec) { n.sec = it } })
            if (n.net != "tcp") {
                field("path", if (n.net == "grpc") "Service name" else "Path", n.path, hint = if (n.net == "grpc") "grpc" else "/")
                if (n.net != "grpc") field("host", "Host (any host, empty = address)", n.host)
                if (n.net == "xhttp") { field("mode", "XHTTP mode (auto, packet-up, stream-up, stream-one)", n.mode); field("extra", "XHTTP extra (JSON, empty = none)", n.extra) }
                if (n.net == "grpc") field("mode", "gRPC mode (empty or multi)", n.mode)
            }
            if (n.net in setOf("tcp", "raw", "kcp") || n.headerType.isNotEmpty() || n.seed.isNotEmpty()) {
                field("headertype", "Header type (empty/none, http, wechat-video…)", n.headerType)
                if (n.net == "kcp" || n.seed.isNotEmpty()) field("seed", "KCP seed", n.seed)
            }
            if (n.sec != "none") {
                field("sni", "SNI (any host, empty = address)", n.sni)
                field("fp", "Fingerprint (chrome, firefox, safari…)", n.fp.ifEmpty { "chrome" })
                if (n.sec == "tls") {
                    field("alpn", "ALPN (h2,http/1.1)", n.alpn)
                    field("pcs", "Certificate pin SHA-256 (self-signed server)", n.pcs)
                }
                if (n.sec == "reality") { field("pbk", "Public key", n.pbk); field("sid", "Short ID", n.sid); field("spx", "SpiderX (empty = /)", n.spx) }
            }
            if (n.sec == "tls" && n.type in setOf("vless", "trojan", "vmess"))
                toggle("Skip TLS verification", "For a self-signed server certificate: its fingerprint is fetched and pinned on first connect.", n.insecure) { n.insecure = it }
        }
        msg = label("", 13f, C.red)
        msg.setPaddingRelative(dp(4), dp(14), 0, 0)
        pane.addView(msg)
        val raw = label("", 11f, C.muted)
        raw.typeface = android.graphics.Typeface.MONOSPACE
        raw.setTextIsSelectable(true)
        raw.setPaddingRelative(dp(4), dp(14), 0, 0)
        raw.text = try { n.toLink() } catch (e: Exception) { "" }
        linkView = raw
        pane.addView(label("Link", 12f, C.muted).also { it.setPaddingRelative(dp(4), dp(16), 0, 0) })
        pane.addView(raw)
        watchFields()
        if (takesPanel()) watchSame()
        val b = button("Save", true)
        b.setOnClickListener { save() }
        pane.addView(b, lp(MATCH, WRAP).also { it.topMargin = dp(18) })
    }

    /** Username and password, each in its own box. */
    private fun login(user: String, pw: String, compact: Boolean, hint: String = "username") {
        beside({ field("user", user, n.id.substringBefore(':'), hint = hint, compact = compact, highlight = true) },
            { field("pw", pw, n.id.substringAfter(':', ""), hint = "password", compact = compact, highlight = true) })
    }

    /** user:pass directly under Remarks (Ali), same field/key as before for
     *  every protocol that has one; UDP Custom keeps its one paste line. */
    private fun credField() {
        when (n.type) {
            "ssh" -> login("Username", "Password", true)
            "socks", "http" -> login("Username", "Password", false, "if needed")
            "hy2" -> field("id", "Password (user:password)", n.id, highlight = true)
            "udp" -> {
                val line = if (n.addr.isNotEmpty()) n.addr + ":" + n.port + "@" + n.id else ""
                field("udpline", "UDP Custom line", line, hint = "host:1-65535@user:pass", highlight = true)
            }
            else -> login("SSH username", "SSH password", false)   // DNS tunnels
        }
    }

    /** Two compact fields side by side: wide host/address + numeric port (Address+Port, Proxy host+port). */
    private fun addrPortPair(k1: String, t1: String, v1: String, hint1: String,
                        k2: String, t2: String, v2: String, highlight: Boolean = false) {
        val row = LinearLayout(this)
        fun col(k: String, t: String, v: String, hint: String, num: Boolean, weight: Float): LinearLayout {
            val c = LinearLayout(this)
            c.orientation = LinearLayout.VERTICAL
            c.addView(label(t, 12.5f, if (highlight) C.accent else C.text, true)
                .also { it.setPaddingRelative(dp(4), dp(8), 0, dp(4)) })
            val e = input(hint, v, if (num) InputType.TYPE_CLASS_NUMBER
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            if (highlight) e.background = hot()
            f[k] = e
            c.addView(e)
            row.addView(c, lp(0, WRAP, weight))
            return c
        }
        col(k1, t1, v1, hint1, false, 2.2f).also { it.setPaddingRelative(0, 0, dp(8), 0) }
        col(k2, t2, v2, "", true, 1f)
        pane.addView(row, lp(MATCH, WRAP))
    }

    /** Highlighted Address (wide) + Port pair, same design for SSH and every other protocol with addr/port. */
    private fun addrPort() =
        addrPortPair("addr", "Address", n.addr, "vpn.example.com", "port", "Port", n.port.toString(), highlight = true)

    /**
     * SSH (WS/TLS/PROXY), compact NetMod layout: Remarks / Address+Port are drawn above,
     * Username:password is drawn directly under Remarks above; then Payload, Response
     * status/position, Proxy type, TLS type, SNI. No helper text, and no Raw / host-key
     * fingerprint / Skip TLS verification fields: raw defaults off, the TLS certificate
     * is not checked (insecure=1 by default), and values already on an old config/link
     * are preserved untouched on save. There is NO WS button and no WS path / Host
     * header fields: the payload alone decides WebSocket — payload written = WS on by
     * itself, payload empty = no WS. An old WS config with no payload gets its saved
     * path/Host folded into a visible default payload, so it stays WS until the user
     * deletes the payload.
     */
    private fun drawSsh() {
        // Normalize to the payload-decides-WS rule before drawing.
        val (wasWs, tls0, proxy0) = Node.sshParts(n.sshMode)
        if (wasWs && n.payload.isBlank()) n.payload = Node.sshDefaultPayload(n.path, n.host)
        if (!wasWs && n.payload.isNotBlank()) {
            val m = Node.sshModeWithPayload(n.sshMode, n.payload)
            if (n.port == Node.sshDefaultPort(n.sshMode)) n.port = Node.sshDefaultPort(m)
            n.sshMode = m
        }
        payTypes(linkedMapOf("None" to "") + Node.PAYLOADS, n.payload, Node.sshParts(n.sshMode).third, true) { sshPayload(it) }
        field("payload", "Payload", n.payload, hint = "GET / [protocol][crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]",
            compact = true, highlight = true, lines = 2)
        tall("payload")
        // Typing/clearing the payload flips WS on/off by itself (mode + default port follow).
        f["payload"]?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val m = Node.sshModeWithPayload(n.sshMode, s?.toString() ?: "")
                if (m != n.sshMode) {
                    if (n.port == Node.sshDefaultPort(n.sshMode)) {
                        n.port = Node.sshDefaultPort(m)
                        f["port"]?.setText(n.port.toString())
                    }
                    n.sshMode = m
                }
            }
        })
        choice("Response status", listOf("" to "200 Connection established (default, 101 too)", "101 Switching Protocols" to "101 Switching Protocols",
            "200 Connection established" to "200 only", "200 OK" to "200 OK", "302 Found" to "302 Found"),
            n.respStatus, compact = true) { n.respStatus = it }
        choice("Response position", listOf("post_request" to "post_request", "pre_request" to "pre_request"),
            n.respPos, compact = true) { n.respPos = it }
        val (_, tls, proxy) = Node.sshParts(n.sshMode)
        fun setMode(t: Boolean, px: Boolean) {
            // WS part comes from the payload alone; TLS/Proxy dropdowns never change it.
            val m = Node.sshModeFor(Node.sshWsAuto(n.payload), t, px)
            if (n.port == Node.sshDefaultPort(n.sshMode)) n.port = Node.sshDefaultPort(m)
            n.sshMode = m
            n.sec = if (t) "tls" else "none"
        }
        beside({ choice("Proxy type", listOf("none" to "none", "http" to "http"), if (proxy) "http" else "none", compact = true) { setMode(tls, it == "http") } },
            { choice("TLS type", listOf("none" to "none", "tls" to "tls"), if (tls) "tls" else "none", compact = true) { setMode(it == "tls", proxy) } })
        if (proxy) addrPortPair("proxyhost", "Proxy host", n.proxyHost, "proxy.example.com",
            "proxyport", "Proxy port", n.proxyPort.toString())
        if (proxy) proxyLogin(true)
        if (tls) field("sni", "SNI", n.sni, hint = "any host, empty = address", compact = true)
        msg = label("", 13f, C.red)
        msg.setPaddingRelative(dp(4), dp(10), 0, 0)
        pane.addView(msg)
        val raw = label("", 11f, C.muted)
        raw.typeface = android.graphics.Typeface.MONOSPACE
        raw.setTextIsSelectable(true)
        raw.setPaddingRelative(dp(4), dp(6), 0, 0)
        raw.text = try { n.toLink() } catch (e: Exception) { "" }
        linkView = raw
        pane.addView(label("Link", 12f, C.muted).also { it.setPaddingRelative(dp(4), dp(12), 0, 0) })
        pane.addView(raw)
        watchFields()
        val b = button("Save", true)
        b.setOnClickListener { save() }
        pane.addView(b, lp(MATCH, WRAP).also { it.topMargin = dp(14) })
    }

    /** Hysteria2 and WireGuard (UDP, run by Xray). */
    private fun parallel(about: String) {
        choice("Parallel tunnels", (1..Node.MOST_PAR).map { it.toString() to "$it" + (if (it == 1) " (normal)" else if (it == Node.MOST_PAR) " · fastest" else " · faster") }, n.par.toString()) { n.par = it.toInt() }
        note(about)
    }

    private fun drawUdp() {
        if (n.type == "hy2") {
            field("sni", "SNI (any host, empty = address)", n.sni)
            field("hop", "Port hopping (empty = off, e.g. 20000-30000)", n.hop)
            field("obfs", "Obfuscation password (salamander, empty = off)", n.obfs)
            field("pcs", "Certificate pin SHA-256 (self-signed server)", n.pcs)
            toggle("Skip TLS verification", "For a self-signed server certificate: its fingerprint is fetched and pinned on first connect.", n.insecure) { n.insecure = it }
        } else if (n.type == "udp") {
            note("Paste the whole UDP Custom line from your panel — server, ports and login all in one. Speed is in Settings → UDP Custom.")
            parallel("Each tunnel is one more login: your user's connection limit must allow it. The speed in Settings → UDP Custom counts for each tunnel.")
        } else if (n.type in Node.TUNNELS) {
            field("ns", "Tunnel domain", n.ns, hint = "t.example.com")
            note(Node.TUNNELS[n.type] + " domain (the NS record of your server)")
            if (n.type != "slip") { field("pbk", "Public key", n.pbk, hint = "hex"); note("The server's public key (your panel: Settings → DNS)") }
            if (n.type != "slip") choice("DNS transport", listOf("udp" to "UDP", "dot" to "DoT (DNS over TLS)", "doh" to "DoH (DNS over HTTPS)"), n.dnsMode) { n.dnsMode = it }
            field("res", "DNS resolver(s)", n.res, hint = "1.1.1.1:53, 8.8.8.8:53")
            picks("res", if (n.dnsMode == "doh") listOf("https://cloudflare-dns.com/dns-query", "https://dns.google/dns-query") else listOf("1.1.1.1:53", "8.8.8.8:53", "9.9.9.9:53", "208.67.222.222:53", "1.0.0.1:53", "8.8.4.4:53"), true)
            note("IP or domain (host:port). Tap to add / remove: several resolvers, comma separated" + if (n.type == "slip") " — Slipstream uses them all at once (multipath)." else " — parallel tunnels use them in turn.")
            parallel(if (n.type == "v2dns") "More tunnels at once = more speed for browsing and downloads (Xray spreads the connections)."
                else "Each tunnel is one more SSH login: your user's connection limit must allow it.")
            note("Each tunnel sends its own DNS queries, and a resolver may block too many. Start with 1 or 2.")
            if (n.type == "dnstt" || n.type == "v2dns") {
                toggle("Fast engine", "Often much faster, works with the same server. If it does not connect, turn it off.", n.fast) { n.fast = it; draw() }
                if (n.fast) choice("Query length", listOf("0" to "Default (200)", "60" to "60 · strict networks", "101" to "101 · balanced", "150" to "150", "200" to "200", "253" to "253 · maximum"), n.qlen.toString()) { n.qlen = it.toInt() }
            }
            when (n.type) {
                "vay" -> {
                    choice("Response record type", Node.RTYPES.map { it to it.uppercase() }, n.rtype) { n.rtype = it }
                    note("Must match the server. Try CNAME or A if TXT is blocked.")
                    choice("Query length", listOf("0" to "Default (200 · recommended)", "60" to "60 · strict networks", "101" to "101 · balanced", "150" to "150", "200" to "200", "253" to "253 · maximum"), n.qlen.toString()) { n.qlen = it.toInt() }
                    note("Longer queries carry more data each; lower it if the resolver drops them.")
                    field("rps", "Query rate limit (q/s, 0 = unlimited)", n.rps.toString(), true)
                }
                "dnstt", "v2dns" -> note("Record type: TXT (dnstt uses only TXT)")
                "slip" -> {
                    field("keep", "Keep-alive interval (ms)", n.keep.toString(), true)
                    choice("Congestion control", listOf("bbr" to "BBR (fast)", "dcubic" to "DCUBIC"), n.cc) { n.cc = it }
                    toggle("Authoritative mode", "The resolver above is your server itself (--authoritative)", n.authMode) { n.authMode = it }
                    toggle("GSO", "Generic Segmentation Offload, faster on some phones (--gso)", n.gso) { n.gso = it }
                }
            }
            if (n.type == "v2dns") { field("id", "UUID", n.id); note("The V2Ray UUID of your DNS user. Tip: copy its vless:// link and tap the paste icon at the top.") }
            // SSH username:password already drawn directly under Remarks.
        } else {
            field("id", "Private key", n.id)
            field("wgip", "Address (e.g. 10.66.0.2/32)", n.wgIp)
            field("pbk", "Peer public key", n.pbk)
            field("psk", "Preshared key (optional)", n.psk)
            field("mtu", "MTU", n.mtu.toString(), true)
            field("reserved", "Reserved bytes (WARP, e.g. 1,2,3; empty = none)", n.reserved)
            field("wgkeep", "Persistent keepalive (seconds, 0 = off)", n.wgKeep.toString(), true)
        }
        msg = label("", 13f, C.red)
        msg.setPaddingRelative(dp(4), dp(14), 0, 0)
        pane.addView(msg)
        val b = button("Save", true)
        b.setOnClickListener { save() }
        pane.addView(b, lp(MATCH, WRAP).also { it.topMargin = dp(18) })
    }


    /** HTTP Custom-style paste: a V2Ray link fills the UUID of V2Ray + DNS; any other link loads the whole config. */
    private fun pasteIn() {
        read()
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: ""
        if (t.isEmpty()) { toast("The clipboard is empty"); return }
        val m = Node.parseMany(t).firstOrNull()
        when {
            m != null && m.locked -> toast("Locked configs can't be opened here")
            m != null && m.type == "ovpn" && pid != null && n.type != "ovpn" -> toast("This is an OpenVPN config: add it as a new one")
            m != null && n.type == "v2dns" && m.type in setOf("vless", "vmess") -> {
                n.id = m.id
                if (n.name.isEmpty()) n.name = m.name
                toast("UUID filled from the V2Ray link"); draw()
            }
            m != null && m.type == "ovpn" && n.type == "ovpn" -> { keepOvpn(); loadOvpn(m); toast("Loaded " + n.label); draw() }
            m != null -> {
                val keep = n.name
                n = m; payOn = null; proxyOn = null; coverNow = ""; coverOf.clear()
                if (n.name.isEmpty()) n.name = keep
                        toast("Loaded " + n.label); draw()
            }
            Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$").matches(t) && n.type in setOf("vless", "vmess", "v2dns") -> { n.id = t; toast("UUID pasted"); draw() }
            Regex("^[0-9a-fA-F]{64}$").matches(t) && n.type in Node.TUNNELS -> { n.pbk = t.lowercase(); toast("Public key pasted"); draw() }
            else -> toast("No config, UUID or key in the clipboard")
        }
    }

    private fun err(t: String) { msg.text = t; toast(t) }

    /** Bottom "Link" line: rebuilt from what is typed right now, on a copy (the config itself
     *  changes only on Save). */
    private fun refreshLink() {
        val v = linkView ?: return
        val keep = n
        try {
            // a new config is not whole yet and can not be copied: it lives only in this form, so it takes what is typed
            n = Node.parse(keep.toLink()) ?: if (pid == null) keep else return
            read()
            v.text = try { n.toLink() } catch (e: Exception) { "" }
        } catch (e: Exception) { } finally { n = keep; badNums.clear() }
    }

    private fun watchFields() {
        for (e in f.values) e.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { refreshLink() }
        })
    }

    /** This OpenVPN config goes through an HTTP proxy (made with an older version): only then the list offers it. */
    private var ovpnProxy = false
    /** This Shadowsocks config has a transport or TLS of its own. */
    private var ssMore = false

    /** OpenVPN: name, login (for free .ovpn files from the internet) and the whole file, all editable. */
    private fun drawOvpn() {
        if (n.way in Node.SSH_PROXY_MODES) ovpnProxy = true
        if (pid == null) choice("Protocol", protocols, "ovpn") { keepOvpn(); pick(it) }
        field("name", "Remarks", n.name, hint = "My OpenVPN")
        val cr = Node.ovpnCreds(n.extra)
        beside({ field("ovuser", "Username", cr?.first ?: "", hint = if (Node.ovpnNeedsAuth(n.extra)) "needed" else "if needed", highlight = true) },
            { field("ovpass", "Password", cr?.second ?: "", hint = "password", highlight = true) })
        choice("Connection", listOf("" to "Normal (as in the file)") + Node.OVPN_WAYS.keys.filter { ovpnProxy || it !in Node.SSH_PROXY_MODES }.map { val (w, t, p) = Node.sshParts(it); it to listOfNotNull("WebSocket".takeIf { w }, "SSL".takeIf { t }, "HTTP proxy".takeIf { p }).joinToString(" + ") }, n.way) {
            keepOvpn()
            if (n.way.isEmpty() && it.isNotEmpty()) Node.ovpnRemote(n.extra)?.let { x -> n.addr = x }   // the server itself, not the proxy of the file
            if (n.way.isEmpty() && it.isNotEmpty()) n.insecure = true   // like a new SSH config
            if (it.isNotEmpty() && (n.way.isEmpty() || n.port in setOf(80, 443))) n.port = if (it in Node.SSH_TLS_MODES || it == "wsproxy") 443 else if (it == "ws") 80 else n.port
            if (it in Node.SSH_WS_MODES && n.way !in Node.SSH_WS_MODES && n.payload.isEmpty() && n.path.isEmpty()) n.payload = Node.OVPN_PAYLOADS.values.first()   // a new one
            n.way = it
        }
        if (n.way.isNotEmpty()) {
            addrPortPair("owaddr", "Address", n.addr, "vpn.example.com",
                "owport", "Port", n.port.toString(), highlight = true)
            if (n.way in Node.SSH_PROXY_MODES) {
                addrPortPair("owpx", "HTTP proxy", n.proxyHost, "proxy.example.com", "owpxp", "Proxy port", n.proxyPort.takeIf { it > 0 }?.toString() ?: "")
                proxyLogin(false)
            }
            if (n.way in Node.SSH_TLS_MODES) field("owsni", "SNI", n.sni, hint = "any host, empty = address")
            if (n.way in Node.SSH_TLS_MODES) toggle("Skip TLS verification", "For a server with its own certificate. OpenVPN checks the server itself too, inside.", n.insecure) { keepOvpn(); n.insecure = it }
            if (n.way in Node.SSH_WS_MODES) {
                val now = Node.ovpnPayload(n.payload, n.path, n.host)
                payTypes(Node.OVPN_PAYLOADS, now, n.way in Node.SSH_PROXY_MODES, false) {
                    keepOvpn()
                    if (it != Node.ovpnPayload(n.payload, n.path, n.host)) { n.payload = it; n.path = ""; n.host = "" }
                }
                field("owpay", "Payload", now, highlight = true, lines = 2)
                val hint = label("There is no /ovpn in this payload. Many servers need it to know OpenVPN from SSH.", 11.5f, C.gold).also { it.setPaddingRelative(dp(4), dp(4), dp(4), 0) }
                fun look(t: String) { hint.visibility = if ("/ovpn" in t) android.view.View.GONE else android.view.View.VISIBLE }
                look(now); pane.addView(hint)
                f["owpay"]?.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) = look(s?.toString() ?: "")
                })
                tall("owpay")
            }
        }
        field("ovcfg", "OpenVPN config (.ovpn)", Node.ovpnWithWay(Node.ovpnStripCreds(n.extra), "", "", 0, "", "", "", false).trimEnd(), hint = "Paste the .ovpn file here (button at the top)", lines = 10)
        f["ovcfg"]?.let { it.typeface = android.graphics.Typeface.MONOSPACE; it.textSize = 12f; it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; it.isSingleLine = false; it.gravity = Gravity.TOP or Gravity.START }
        // A file with its connection inside (# cover: …), pasted into the box: everything above fills in by itself.
        f["ovcfg"]?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            var pasted = false
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { pasted = c > 100 }
            override fun afterTextChanged(s: Editable?) {
                val t = s?.toString() ?: return
                if ("# cover: " !in t && !pasted) return
                val m = Node.ovpnConf(t, "") ?: return
                // a part of the same server's file was changed (a certificate): the chosen SSL / WebSocket stays
                if (Node.ovpnSameServer(n, m)) return
                val was = f["ovcfg"]; f.remove("ovcfg"); keepOvpn(); if (was != null) f["ovcfg"] = was   // the old file is still in n
                loadOvpn(m); pane.post { draw() }
            }
        })
        pane.addView(label("The login is saved inside this config on the phone only. Lines that run programs or open files are left out when it connects.", 12.5f, C.muted).also { it.setPaddingRelative(dp(4), dp(10), dp(4), 0) })
        msg = label("", 13f, C.red)
        pane.addView(msg)
    }

    /** What is typed so far, so that it stays when the form is drawn again. */
    private fun keepOvpn() {
        if (loginFile == null && n.type == "ovpn") loginFile = n.extra
        fun t(k: String) = f[k]?.text?.toString()?.trim()
        t("name")?.let { n.name = it }
        t("ovcfg")?.let { n.extra = Node.ovpnWithCreds(it, t("ovuser") ?: "", f["ovpass"]?.text?.toString() ?: "") }
        t("owaddr")?.let { n.addr = it }; t("owport")?.let { n.port = it.toIntOrNull() ?: 0 }
        t("owpx")?.let { n.proxyHost = it }; t("owpxp")?.let { n.proxyPort = it.toIntOrNull() ?: 0 }
        if (f.containsKey("pxuser")) n.proxyAuth = Node.login(f["pxuser"]?.text?.toString() ?: "", f["pxpass"]?.text?.toString() ?: "")
        if (f.containsKey("owpx")) splitProxy()
        t("owsni")?.let { n.sni = it }
        // untouched = path and host stay as they are (files of a panel, old configs)
        t("owpay")?.let { if (it.isEmpty()) { n.payload = Node.OVPN_PAYLOADS.values.first(); n.host = ""; n.path = "" }
            else if (it != Node.ovpnPayload(n.payload, n.path, n.host)) { n.payload = it; n.path = ""; n.host = "" } }
    }

    /** Take over an OpenVPN file, but keep the name and the login that are already typed. */
    private fun loadOvpn(m: Node) {
        val old = n; val name = n.name
        // The login only when it is the same server, or typed before there was any file: a password never goes to another server.
        val from = Node.ovpnRemote(old.extra); val same = Node.ovpnKeepsLogin(old.extra, m.extra)
        val cr = f["ovuser"]?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { it to (f["ovpass"]?.text?.toString() ?: "") } ?: Node.ovpnCreds(old.extra)
        if (same && cr != null && Node.ovpnCreds(m.extra) == null) m.extra = Node.ovpnWithCreds(m.extra, cr.first, cr.second)
        if (from == null && m.way.isEmpty() && old.way.isNotEmpty()) {   // SSL / WebSocket was chosen first, then a plain file pasted
            m.way = old.way; m.addr = old.addr.ifEmpty { Node.ovpnRemote(m.extra) ?: m.addr }; m.port = old.port
            m.sni = old.sni; m.payload = old.payload; m.path = old.path; m.host = old.host; m.insecure = old.insecure
            m.proxyHost = old.proxyHost; m.proxyPort = old.proxyPort; m.proxyAuth = old.proxyAuth
        }
        n = m; loginFile = m.extra
        if (name.isNotEmpty()) n.name = name
    }

    /** The file that the typed login belongs to: changed by hand in the box to another server's, the login does not go along. */
    private var loginFile: String? = null

    private fun saveOvpn() {
        if (loginFile == null) loginFile = n.extra
        val name = f["name"]?.text?.toString()?.trim() ?: ""
        val user = f["ovuser"]?.text?.toString()?.trim() ?: ""
        val pass = f["ovpass"]?.text?.toString() ?: ""
        val cfg = f["ovcfg"]?.text?.toString() ?: ""
        val lf = loginFile ?: ""
        if (user.isNotEmpty() && Node.ovpnCreds(lf) == (user to pass) && !Node.ovpnKeepsLogin(lf, cfg)) {
            loginFile = cfg; f["ovuser"]?.setText(""); f["ovpass"]?.setText("")
            err("This file is for another server: write the username and password for it"); return
        }
        keepOvpn()
        if (n.way.isNotEmpty() && "://" !in n.addr) splitAddr()?.let { err(it); return }
        if (n.way.isNotEmpty() && (n.addr.isEmpty() || n.port !in 1..65535)) { err("Write the server's address and port"); return }
        if (n.way.isNotEmpty() && listOf(n.addr, n.sni, n.proxyHost).any { x -> x.any { it.isWhitespace() } || x.contains('/') }) { err("Address and SNI are only a name or IP (no https://, no spaces)"); return }
        if (n.way in Node.SSH_PROXY_MODES && (n.proxyHost.isEmpty() || n.proxyPort !in 1..65535)) { err("Write the proxy's address and port"); return }
        val covered = Node.ovpnWithWay(cfg, n.way, n.addr, n.port, n.sni, n.host, n.path, n.insecure, n.proxyHost, n.proxyPort, n.payload, n.proxyAuth)
        val m = Node.ovpnConf(covered, name) ?: run { err("This is not a working .ovpn file (it needs client, remote and ca)"); return }
        if (Node.ovpnNeedsAuth(cfg) && user.isEmpty()) { err("This file asks for a login: write the username and password"); return }
        m.extra = Node.ovpnWithCreds(m.extra, user, pass)
        if (n.way.isNotEmpty() && Node.ovpnOwnProxy(cfg)) android.widget.Toast.makeText(this, tr("The proxy in this file is not used with SSL / WebSocket"), android.widget.Toast.LENGTH_LONG).show()
        if (name.isNotEmpty()) m.name = name
        n = m
        val link = n.toLink()
        // what can not be read back (letters in the port hopping box, …) would be there as "Unknown link", and its fields gone
        if (Node.parse(link) == null) { err("Something in the form is not right" + if (n.type == "hy2") ": port hopping is only numbers, like 20000-30000" else ""); return }
        Store.editProfiles(this) { l ->
            val p = l.firstOrNull { it.id == pid }
            if (p != null) { p.link = link; p.ping = -1 } else { val id = UUID.randomUUID().toString(); l.add(Profile(id, group, link)); choose(id) }
        }
        // editing the config the VPN runs: offer "Reconnect to apply" on the main screen
        if (pid != null && Core.state != Core.OFF && Core.runningId == pid && Core.runningLink != link) Core.pendingApply = true
        toast("Saved")
        finish()
    }

    /** "server.com:443" pasted into the address box: the port goes where it belongs. Returns what is wrong, or null. */
    private fun splitAddr(): String? {
        val (h, p) = Node.splitPort(n.addr) ?: return null
        if (p !in 1..65535) return "Port must be 1 to 65535"
        n.addr = h; n.port = p; portBad = false
        return null
    }

    /** A new config becomes the chosen one. Not while the VPN runs: the next reconnect would go to it without being asked. */
    private fun choose(id: String) { if (Core.state == Core.OFF || Store.selected(this) == null) Store.select(this, id) }

    private fun save() {
        if (n.type == "ovpn") { saveOvpn(); return }
        read()
        if (badNums.isNotEmpty()) { err("Write a valid number: " + badNums.joinToString(", ")); return }
        if (n.type == "udp" && udpBad) { err("Write the UDP Custom line: host:port@username:password"); return }
        if (n.type in Node.TUNNELS && n.ns.isEmpty()) { err("Write the tunnel domain"); return }
        if (n.type in Node.TUNNELS) { n.addr = n.ns; if (n.port !in 1..65535) n.port = 22 }
        if ("://" !in n.addr) splitAddr()?.let { err(it); return }
        if (n.addr.isEmpty()) { err("Write the server address"); return }
        if (n.addr.any { it.isWhitespace() } || n.addr.contains("://") || n.addr.contains('/')) { err("Address is a hostname or IP only (no https://, no path)"); return }
        if (portBad || n.port !in 1..65535) { err("Port must be 1 to 65535"); return }
        if (n.type == "ss" && n.method.isEmpty()) { err("Write the Shadowsocks method"); return }
        if (n.type == "wg" && n.mtu !in 576..9000) { err("MTU must be 576 to 9000"); return }
        if (n.id.isEmpty() && n.type !in setOf("socks", "http")) { err(when (n.type) { "vless", "vmess", "v2dns" -> "Write the UUID"; "wg" -> "Write the private key"; else -> "Write the password" }); return }
        if (n.type == "wg" && (n.pbk.isEmpty() || n.wgIp.isEmpty())) { err("Write the address and the peer public key"); return }
        if ((n.type == "udp" || n.type == "ssh" || n.type in Node.DNS) && !n.id.contains(':')) { err("Write the username and password"); return }
        if ((n.type == "ssh" || n.type in Node.DNS) && (n.id.substringBefore(':').isEmpty() || n.id.substringAfter(':', "").isEmpty())) { err("Write the username and password"); return }
        if (n.type in setOf("socks", "http") && n.id.startsWith(":")) { err("Write the username too"); return }
        if (n.type == "ssh") {   // payload alone decides WS: written = WS on, empty = no WS
            n.sshMode = Node.sshModeWithPayload(n.sshMode, n.payload)
            n.sec = if (n.sshMode in Node.SSH_TLS_MODES) "tls" else "none"
        }
        if (coverKind(n.type) == "v2") {
            panelProxy()   // saved right after typing
            if (!payIsOn()) n.payload = ""
            if (!proxyIsOn()) { n.proxyHost = ""; n.proxyAuth = "" }
            if (payIsOn() && n.payload.isBlank()) { err("Write the payload, or turn Payload off"); return }
            if (n.net == "kcp" && (payIsOn() || proxyIsOn())) { err("mKCP uses UDP: Payload and HTTP proxy do not work with it"); return }
        }
        if ((coverKind(n.type) == "v2" && proxyIsOn() || n.type == "ssh" && n.sshMode in Node.SSH_PROXY_MODES) && !proxyOk()) { err("Write the proxy's address and port"); return }
        if (n.type == "ssh" && n.path.isEmpty()) n.path = "/"
        if (n.type in Node.TUNNELS && n.type != "slip" && n.pbk.isEmpty()) { err("Write the public key"); return }
        n.sni = n.sni.trim(); n.host = n.host.trim()
        if (!validHostName(n.sni) || !validHostName(n.host)) {
            err("Host and SNI must be a hostname without spaces (any domain is allowed)"); return
        }
        val link = n.toLink()
        // what can not be read back (letters in the port hopping box, …) would be there as "Unknown link", and its fields gone
        if (Node.parse(link) == null) { err("Something in the form is not right" + if (n.type == "hy2") ": port hopping is only numbers, like 20000-30000" else ""); return }
        Store.editProfiles(this) { l ->
            val p = l.firstOrNull { it.id == pid }
            if (p != null) { p.link = link; p.ping = -1 } else { val id = UUID.randomUUID().toString(); l.add(Profile(id, group, link)); choose(id) }
        }
        // editing the config the VPN runs: offer "Reconnect to apply" on the main screen
        if (pid != null && Core.state != Core.OFF && Core.runningId == pid && Core.runningLink != link) Core.pendingApply = true
        toast("Saved")
        finish()
    }

    companion object {
        private const val GUIDE = 8
        /** Every protocol that can be made by hand: the + button and the form show the same list. */
        val PROTOCOLS = listOf("vless" to "VLESS", "vmess" to "VMess", "trojan" to "Trojan", "ss" to "Shadowsocks", "socks" to "SOCKS5", "http" to "HTTP proxy", "hy2" to "Hysteria2", "wg" to "WireGuard", "ovpn" to "OpenVPN (SSL/WS)", "udp" to "UDP Custom",
            "ssh" to "SSH (WS/TLS/PROXY)",
            "dnstt" to "SSH · SlowDNS (DNSTT)", "vay" to "SSH · VayDNS", "slip" to "SSH · Slipstream", "v2dns" to "V2Ray + DNS")
    }
}
