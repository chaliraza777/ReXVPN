package com.rex.vpn

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * "How to set up payloads": side bar, and the "?" next to Payload type in the config form. Only words and copy buttons, the payloads are the ones of the form
 * ([Node.V2_PAYLOADS] and so on). Opened from a form ("kind") each payload has a "Use" button too: it goes back into that form.
 */
class GuideActivity : Base() {
    private var kind = "v2"; private var form = ""
    private lateinit var pane: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        form = intent.getStringExtra("kind") ?: ""
        kind = savedInstanceState?.getString("kind") ?: form.ifEmpty { "v2" }
        val root = LinearLayout(this); root.orientation = LinearLayout.VERTICAL; root.background = pageBg()
        val bar = LinearLayout(this); bar.gravity = Gravity.CENTER_VERTICAL; bar.setPadding(dp(8), dp(8), dp(8), 0)
        bar.addView(Ico(this, "back").also { it.contentDescription = "Back"; it.background = press(0, dp(21).toFloat()); it.setOnClickListener { finish() } }, lp(dp(42), dp(42)))
        bar.addView(label(Words.t(TITLE), 18f, C.text, true), lp(0, WRAP, 1f)); root.addView(bar)
        pane = LinearLayout(this); pane.orientation = LinearLayout.VERTICAL; pane.setPadding(dp(14), dp(2), dp(14), dp(30))
        val sv = ScrollView(this); sv.isVerticalScrollBarEnabled = false; sv.addView(pane); root.addView(sv, lp(MATCH, 0, 1f)); root.safeArea(); setContentView(root)
        draw()
    }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putString("kind", kind) }

    /** A line in the phone's language, in its reading direction. */
    private fun said(v: TextView) = v.also { it.textDirection = if (Words.rtl()) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR }
    private var no = 0
    private fun head(t: String) { no++; pane.addView(said(label("$no. " + Words.t(t), 15f, C.accent, true)).also { it.setPadding(dp(4), dp(18), dp(4), dp(2)) }) }
    private fun line(t: String) = pane.addView(said(label(t, 13.5f, C.text)).also { it.setPadding(dp(4), dp(6), dp(4), 0); it.setLineSpacing(0f, 1.12f) })
    private fun row(k: String, t: String) {
        val r = LinearLayout(this); r.orientation = LinearLayout.VERTICAL; r.setPadding(dp(4), dp(8), dp(4), 0)
        r.addView(said(label(if (k.startsWith("[")) "\u2066$k\u2069" else k, 12.5f, C.gold, true))); r.addView(said(label(t, 13.5f, C.text)).also { it.setPadding(0, dp(1), 0, 0); it.setLineSpacing(0f, 1.12f) }); pane.addView(r, lp(MATCH, WRAP))
    }
    private fun payload(name: String, text: String, caption: String = "") {
        val card = LinearLayout(this); card.orientation = LinearLayout.VERTICAL; card.background = glass(C.key, dp(14).toFloat(), C.ash, dp(1)); card.setPadding(dp(12), dp(9), dp(8), dp(10))
        val top = LinearLayout(this); top.gravity = Gravity.CENTER_VERTICAL
        top.addView(label(name, 13.5f, C.text, true), lp(0, WRAP, 1f))
        fun act(t: String, main: Boolean, go: () -> Unit) = top.addView(label(t, 12.5f, if (main) C.onAccent else C.text, true).also {
            it.gravity = Gravity.CENTER; it.background = if (main) press(C.fill, dp(10).toFloat()) else press(C.card, dp(10).toFloat(), C.ash, dp(1)); it.setPadding(dp(13), dp(7), dp(13), dp(7)); it.contentDescription = "$t $name"; it.setOnClickListener { go() } },
            lp(WRAP, WRAP).also { it.marginStart = dp(7) })
        act("Copy", false) { (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("payload", text)); toast("Payload copied") }
        // an OpenVPN config takes a CONNECT only when it goes through a proxy
        if (form == kind && !(kind == "ovpn" && text.startsWith("CONNECT") && !intent.getBooleanExtra("proxy", false))) act("Use", true) { setResult(RESULT_OK, Intent().putExtra("payload", text)); finish() }
        card.addView(top, lp(MATCH, WRAP))
        if (caption.isNotEmpty()) card.addView(said(label(caption, 12.5f, C.muted)).also { it.setPadding(0, dp(2), dp(4), 0) }, lp(MATCH, WRAP))
        card.addView(label(text, 12f, C.muted).also { it.typeface = android.graphics.Typeface.MONOSPACE; it.setTextIsSelectable(true); it.setPadding(0, dp(7), dp(4), 0); ltr(it) }, lp(MATCH, WRAP))
        pane.addView(card, lp(MATCH, WRAP).also { it.topMargin = dp(9) })
    }
    /** A payload is read from left to right, in Persian and Arabic too. */
    private fun ltr(v: TextView) { v.textDirection = View.TEXT_DIRECTION_LTR; v.gravity = Gravity.LEFT }

    private fun draw() {
        pane.removeAllViews(); no = 0
        val list = when (kind) { "ssh" -> Node.PAYLOADS; "ovpn" -> Node.OVPN_PAYLOADS; else -> Node.V2_PAYLOADS }
        val path = when (kind) { "ssh" -> "/"; "ovpn" -> "/ovpn"; else -> "/v2" }
        val sni = "TLS, SNI"
        line(Words.t(ABOUT))
        head("Before you start")
        line("ReXUI panel: " + Words.t("Turn on 443 mode in Settings → Network ports.")); line(Words.t("First make the config work without a payload. Then add the payload."))
        head("What do you connect with?")
        val tabs = LinearLayout(this)
        listOf("v2" to "V2Ray", "ssh" to "SSH", "ovpn" to "OpenVPN").forEachIndexed { i, (k, t) ->
            val on = k == kind
            tabs.addView(label(t, 13f, if (on) C.onAccent else C.text, true).also { b -> b.gravity = Gravity.CENTER; b.isSelected = on; b.contentDescription = t + if (on) ", on" else ""
                b.background = if (on) press(C.fill, dp(12).toFloat()) else press(C.card, dp(12).toFloat(), C.ash, dp(1)); b.setPadding(dp(4), dp(10), dp(4), dp(10)); b.setOnClickListener { kind = k; draw() } }, lp(0, WRAP, 1f).also { if (i > 0) it.marginStart = dp(6) })
        }
        pane.addView(tabs, lp(MATCH, WRAP).also { it.topMargin = dp(6) })
        row(Words.t("The path") + ":  \u2066" + path + "\u2069", Words.t("The path tells the server what comes after the payload. With the wrong path it does not connect."))
        head("Copy a payload")
        line(Words.t("Start with Simple. When the network does not let it through, try the next one."))
        for (k in EASY) payload(k, list[k]!!)
        head("Without the CDN")
        row(Words.t("Address"), Words.t("Your server, port 443 or 80"))
        row(sni, Words.t("V2Ray: leave TLS and SNI as in the link. SSH: no TLS on port 80, with or without TLS on port 443."))
        head("With the CDN")
        row(Words.t("Address"), Words.t("Your CDN domain, port 80"))
        row(sni, Words.t("V2Ray: TLS stays on, and the SNI is the domain of your server, not the CDN domain. SSH and OpenVPN: no TLS."))
        row("Cloudflare", Words.t("In Cloudflare: Always Use HTTPS off, WebSockets on, SSL/TLS mode Full."))
        payload(CDN, list[CDN]!!)
        if (kind == "v2") row("V2Ray", Words.t("V2Ray through the CDN on port 443 needs no payload. Use the CDN link of the user."))
        else row("SSH, OpenVPN", Words.t("SSH and OpenVPN also work on port 443 with TLS. There the SNI is the CDN domain."))
        head("With an HTTP proxy")
        row(Words.t("Address"), Words.t("Your server, port 443, with TLS"))
        row("HTTP proxy", Words.t("Write the address and port of the proxy into the proxy fields of the app. These two payloads have no path."))
        payload(Node.CONNECTS[Node.CONNECT_PAYLOAD]!!, Node.CONNECT_PAYLOAD, Words.t("Proxy of your network or company"))
        payload(Node.PANEL_CONNECT_NAME, Node.PANEL_CONNECT, Words.t("Proxy of this server") + ", 3128")
        line(Words.t("The proxy of this server runs together with OpenVPN. The panel can not see the real address of a V2Ray user who comes through it, so his device limit and IP bans do not work there."))
        head("Words in a payload")
        for ((k, t) in WORDS) row(k, Words.t(t))
        head("When it does not connect")
        for ((k, t) in WRONG) row(Words.GUIDE[k]?.let { Words.t(k) } ?: k, Words.t(t))
    }

    companion object {
        const val TITLE = "How to set up payloads"
        internal const val ABOUT = "A payload is a short text that the app sends first, so that the network takes the connection for a normal website. Use it only where a direct connection does not work, because it makes everything a little slower."
        internal const val CDN = "CDN (Cloudflare)"
        internal val EASY = listOf("Simple", "Browser", "Full WebSocket", "Split")
        internal val WORDS = listOf("[host]" to "The address in the config", "[host_port]" to "The address with the port", "[crlf]" to "A new line. A payload ends with two of them.", "[ua]" to "The name of a browser", "[split]" to "The rest is sent a moment later")
        internal val WRONG = listOf("101 comes, then it stops" to "The path is wrong, or 443 mode is off.", "301" to "Turn off Always Use HTTPS in Cloudflare.", "400" to "The payload is not complete. Copy it again.",
            "403" to "The proxy does not allow this address. For the proxy of this server the payload must say 127.0.0.1:443.", "407" to "The proxy wants a username and password.",
            "Certificate error" to "The SNI must be the domain of your server.", "Nothing works" to "Try the config without payload and proxy. When that fails too, the payload is not the reason.")
    }
}
