package com.rex.vpn

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Speed test (home top bar → speedometer icon): big GO circle, then an
 * open-bottom dial while it runs, PING / JITTER / DOWNLOAD / UPLOAD cards
 * and who the test server saw (ISP + IP, Cloudflare location).
 * Connected, the test runs through the tunnel (see ToolsNet.Speed);
 * disconnected it measures the direct connection and says so.
 */
class SpeedActivity : Base() {
    private lateinit var gauge: SpeedGauge
    private lateinit var chip: TextView
    private lateinit var hint: TextView
    private lateinit var server: TextView
    private lateinit var serverSub: TextView
    private lateinit var cards: LinearLayout
    private lateinit var info: LinearLayout
    private lateinit var ispName: TextView
    private lateinit var ispIp: TextView
    private lateinit var locName: TextView
    private lateinit var locSub: TextView
    private lateinit var again: TextView
    private val vals = HashMap<String, TextView>()
    @Volatile private var run: ToolsNet.Speed? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = pageBg()

        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(8), dp(12), dp(8), dp(4))
        val back = label("←", 22f, C.accent, true)
        back.gravity = Gravity.CENTER
        back.contentDescription = "Back"
        back.setOnClickListener { finish() }
        bar.addView(back, lp(dp(44), dp(44)))
        bar.addView(label("Speed Test", 18f, C.text, true))
        root.addView(bar)

        val pane = LinearLayout(this)
        pane.orientation = LinearLayout.VERTICAL
        pane.gravity = Gravity.CENTER_HORIZONTAL
        pane.setPadding(dp(14), dp(6), dp(14), dp(30))
        val sv = ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(pane)
        root.addView(sv, lp(MATCH, 0, 1f))

        // which config the test goes through (green when connected)
        chip = label("", 13f, C.green, true)
        chip.maxLines = 1; chip.ellipsize = TextUtils.TruncateAt.END
        chip.gravity = Gravity.CENTER
        chip.setPadding(dp(16), dp(8), dp(16), dp(8))
        pane.addView(chip, lp(WRAP, WRAP).also { it.topMargin = dp(6) })

        gauge = SpeedGauge(this)
        gauge.contentDescription = "Start speed test"
        gauge.setOnClickListener { if (run == null) start() }
        val gSize = minOf(resources.displayMetrics.widthPixels - dp(60), dp(320))
        pane.addView(gauge, lp(gSize, gSize).also { it.topMargin = dp(28) })

        hint = label("", 12f, C.muted)
        hint.gravity = Gravity.CENTER
        pane.addView(hint, lp(MATCH, WRAP).also { it.topMargin = dp(4) })

        // test server (before the first run)
        val srv = LinearLayout(this)
        srv.gravity = Gravity.CENTER_VERTICAL
        srv.addView(Ico(this, "globe").also { it.color = C.text; it.glyphScale = 0.8f }, lp(dp(36), dp(36)))
        val sCol = LinearLayout(this); sCol.orientation = LinearLayout.VERTICAL
        server = label("Cloudflare", 17f, C.text)
        serverSub = label("Nearest server", 12.5f, C.muted)
        sCol.addView(server); sCol.addView(serverSub)
        srv.addView(sCol, lp(WRAP, WRAP).also { it.leftMargin = dp(10) })
        pane.addView(srv, lp(WRAP, WRAP).also { it.topMargin = dp(14) })

        // result cards: PING DOWNLOAD / JITTER UPLOAD
        cards = LinearLayout(this)
        cards.orientation = LinearLayout.VERTICAL
        cards.visibility = View.GONE
        fun row(a: Pair<String, String>, b: Pair<String, String>, au: String, bu: String) {
            val r = LinearLayout(this)
            r.addView(card(a.first, a.second, au), lp(0, WRAP, 1f).also { it.rightMargin = dp(5) })
            r.addView(card(b.first, b.second, bu), lp(0, WRAP, 1f).also { it.leftMargin = dp(5) })
            cards.addView(r, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
        }
        row("pulse" to "PING", "down" to "DOWNLOAD", "ms", "Mbps")
        row("jitter" to "JITTER", "up" to "UPLOAD", "ms", "Mbps")
        pane.addView(cards, lp(MATCH, WRAP).also { it.topMargin = dp(8) })

        // who the server saw: ISP + IP, Cloudflare location
        info = LinearLayout(this)
        info.orientation = LinearLayout.VERTICAL
        info.visibility = View.GONE
        info.setPadding(dp(14), dp(6), dp(6), dp(6))
        fun infoRow(icon: String): Pair<TextView, TextView> {
            val r = LinearLayout(this)
            r.gravity = Gravity.CENTER_VERTICAL
            r.addView(Ico(this, icon).also { it.color = C.text; it.glyphScale = 0.8f }, lp(dp(36), dp(36)))
            val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL
            val t = label("", 16f, C.text); t.maxLines = 1; t.ellipsize = TextUtils.TruncateAt.END
            val st = label("", 13f, C.muted); st.maxLines = 1; st.ellipsize = TextUtils.TruncateAt.END
            col.addView(t); col.addView(st)
            r.addView(col, lp(0, WRAP, 1f).also { it.leftMargin = dp(12) })
            info.addView(r, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
            return t to st
        }
        infoRow("wifi").let { ispName = it.first; ispIp = it.second }
        infoRow("globe").let { locName = it.first; locSub = it.second }
        val infoWrap = LinearLayout(this)
        infoWrap.orientation = LinearLayout.HORIZONTAL
        val line = View(this); line.setBackgroundColor(C.line)
        infoWrap.addView(line, lp(dp(3), MATCH))
        infoWrap.addView(info, lp(0, WRAP, 1f))
        pane.addView(infoWrap, lp(MATCH, WRAP).also { it.topMargin = dp(18) })
        infoWrap.visibility = View.GONE
        info.tag = infoWrap

        again = button("Test again", true)
        again.visibility = View.GONE
        again.setOnClickListener { if (run == null) start() }
        pane.addView(again, lp(MATCH, WRAP).also { it.topMargin = dp(22) })

        root.safeArea()
        setContentView(root)
        drawChip()
        idle()
    }

    override fun onDestroy() { run?.cancel(); run = null; super.onDestroy() }

    private fun card(icon: String, title: String, unit: String): View {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = glass(C.card, dp(18).toFloat(), if (C.light) 0x1F000000 else 0x1FFFFFFF, dp(1))
        c.setPadding(dp(14), dp(12), dp(14), dp(12))
        val h = LinearLayout(this)
        h.gravity = Gravity.CENTER_VERTICAL
        h.addView(Ico(this, icon).also { it.color = C.text; it.glyphScale = 0.9f }, lp(dp(20), dp(20)))
        h.addView(label(title, 13f, C.text, true).also { it.letterSpacing = 0.05f }, lp(WRAP, WRAP).also { it.leftMargin = dp(8) })
        c.addView(h)
        val v = label("—", 30f, C.text)
        v.typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
        vals[title] = v
        c.addView(v, lp(WRAP, WRAP).also { it.topMargin = dp(4) })
        c.addView(label(unit, 14f, C.muted))
        return c
    }

    private fun connected() = Core.state == Core.ON && Core.testProxyPort > 0

    private fun drawChip() {
        val on = connected()
        val name = Store.selected(this)?.node?.name?.takeIf { it.isNotBlank() }
        chip.text = if (on) "🛡  " + (name ?: "VPN connected") else "VPN off · direct connection"
        chip.setTextColor(if (on) C.green else C.muted)
        chip.background = box(if (on) (C.green and 0x00FFFFFF) or 0x26000000 else C.card2, dp(20).toFloat())
    }

    private fun idle() {
        gauge.go = true
        hint.text = if (Core.state == Core.ON && Core.testProxyPort == 0)
            "OpenVPN can't route this test through the tunnel: it will show your direct speed."
            else "Tap GO to start · uses mobile data (about 50–400 MB)"
    }

    private fun start() {
        drawChip()
        val sp = ToolsNet.Speed(connected(), Core.testProxyPort, Core.testProxyUser, Core.testProxyPass)
        run = sp
        for (v in vals.values) v.text = "—"
        cards.visibility = View.VISIBLE
        again.visibility = View.GONE
        gauge.go = false
        gauge.set(0.0, "")
        hint.text = "Connecting…"
        Thread {
            fun ui(f: () -> Unit) = runOnUiThread { if (!isFinishing && run === sp) f() }
            try {
                val m = sp.meta()
                ui { showMeta(m) }
                ui { hint.text = "Ping…" }
                val (ping, jit) = sp.latency { ms -> ui { vals["PING"]?.text = ms.toString() } }
                ui { vals["PING"]?.text = if (ping < 0) "—" else ping.toString(); vals["JITTER"]?.text = if (jit < 0) "—" else jit.toString() }
                ui { hint.text = "Download"; gauge.set(0.0, "down") }
                val d = sp.download { v -> ui { gauge.set(v, "down"); vals["DOWNLOAD"]?.text = fmt(v) } }
                ui { vals["DOWNLOAD"]?.text = fmt(d); hint.text = "Upload"; gauge.set(0.0, "up") }
                val u = sp.upload { v -> ui { gauge.set(v, "up"); vals["UPLOAD"]?.text = fmt(v) } }
                ui {
                    vals["UPLOAD"]?.text = fmt(u)
                    gauge.set(d, "down")
                    hint.text = if (sp.viaTunnel) "Measured through the VPN tunnel" else "VPN off: this is your direct connection"
                    finishRun()
                }
            } catch (e: Exception) {
                ui {
                    hint.text = "Test failed: " + (e.message ?: "network error")
                    finishRun()
                }
            }
        }.start()
    }

    private fun finishRun() {
        run = null
        again.visibility = View.VISIBLE
    }

    private fun showMeta(m: ToolsNet.Speed.Meta) {
        val place = listOf(m.city, m.country).filter { it.isNotEmpty() }.joinToString(", ")
        server.text = "Cloudflare"
        serverSub.text = listOf(place, m.colo).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "Nearest server" }
        ispName.text = m.isp.ifEmpty { "Your network" }
        ispIp.text = m.ip.ifEmpty { "IP unknown" }
        locName.text = "Cloudflare" + if (m.colo.isNotEmpty()) " " + m.colo else ""
        locSub.text = place.ifEmpty { "Nearest server" }
        (info.tag as? View)?.visibility = View.VISIBLE
        (server.parent?.parent as? View)?.visibility = View.GONE
    }

    private fun fmt(v: Double): String = when {
        v >= 100 -> v.toInt().toString()
        v >= 10 -> String.format(java.util.Locale.US, "%.1f", v)
        else -> String.format(java.util.Locale.US, "%.2f", v)
    }
}

/**
 * The dial: a big GO circle when idle; while testing, an open-bottom 270° arc
 * with a non-linear scale (0 1 5 10 20 30 50 75 100, or ×10 past 100 Mbps),
 * a glowing needle and the live value under it.
 */
class SpeedGauge(ctx: Context) : View(ctx) {
    var go = true
        set(v) { field = v; invalidate() }
    private var target = 0.0
    private var shown = 0.0
    private var phase = ""
    private var max = 100.0
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    fun set(v: Double, ph: String) {
        if (ph != phase) { phase = ph; shown = 0.0; max = 100.0 }
        target = v.coerceAtLeast(0.0)
        if (target > max) max = scaleMax(target)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2; val cy = h / 2
        val r = minOf(w, h) / 2 - dp(6)
        if (go) {
            p.shader = null
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(4).toFloat()
            p.color = if (C.light) 0xFFFFFFFF.toInt() else C.text
            c.drawCircle(cx, cy, r, p)
            p.style = Paint.Style.FILL; p.color = C.text
            p.textAlign = Paint.Align.CENTER
            p.textSize = r * 0.42f
            p.typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
            c.drawText("GO", cx, cy - (p.descent() + p.ascent()) / 2, p)
            return
        }
        // ease the needle towards the live value
        shown += (target - shown) * 0.25
        if (kotlin.math.abs(target - shown) > 0.01) postInvalidateOnAnimation()
        val thick = r * 0.17f
        val ar = r - thick / 2
        val oval = RectF(cx - ar, cy - ar, cx + ar, cy + ar)
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = thick; p.strokeCap = Paint.Cap.BUTT
        p.color = if (C.light) 0x1F000000 else 0x33FFFFFF
        c.drawArc(oval, 135f, 270f, false, p)
        val f = frac(shown, max).toFloat()
        val col = if (phase == "up") C.accent else 0xFF2DD4BF.toInt()
        p.color = col
        if (f > 0) c.drawArc(oval, 135f, 270f * f, false, p)
        // scale labels
        p.style = Paint.Style.FILL; p.color = C.muted
        p.textAlign = Paint.Align.CENTER; p.textSize = r * 0.1f
        p.typeface = android.graphics.Typeface.DEFAULT
        val ticks = ticksFor(max)
        val lr = r - thick - r * 0.13f
        ticks.forEachIndexed { i, t ->
            val a = Math.toRadians(135.0 + 270.0 * i / (ticks.size - 1))
            val tx = cx + lr * Math.cos(a).toFloat(); val ty = cy + lr * Math.sin(a).toFloat()
            c.drawText(if (t >= 1000) "1G" else t.toInt().toString(), tx, ty - (p.descent() + p.ascent()) / 2, p)
        }
        // needle: fades from the centre out to the tip
        val a = Math.toRadians(135.0 + 270.0 * f)
        val nx = cx + (r - thick * 1.4f) * Math.cos(a).toFloat(); val ny = cy + (r - thick * 1.4f) * Math.sin(a).toFloat()
        val sx = cx + r * 0.12f * Math.cos(a).toFloat(); val sy = cy + r * 0.12f * Math.sin(a).toFloat()
        p.shader = LinearGradient(sx, sy, nx, ny, 0x00FFFFFF and C.text, C.text, Shader.TileMode.CLAMP)
        p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.06f; p.strokeCap = Paint.Cap.ROUND
        c.drawLine(sx, sy, nx, ny, p)
        p.shader = null
        // live value + unit under the centre, inside the open bottom
        p.style = Paint.Style.FILL; p.color = C.text
        p.textSize = r * 0.26f
        p.typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
        val txt = if (shown >= 100) shown.toInt().toString() else String.format(java.util.Locale.US, "%.1f", shown)
        c.drawText(txt, cx, cy + r * 0.62f, p)
        p.textSize = r * 0.1f; p.color = C.muted
        c.drawText((if (phase == "up") "↑ " else if (phase == "down") "↓ " else "") + "Mbps", cx, cy + r * 0.8f, p)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density)

    companion object {
        private val LOW = doubleArrayOf(0.0, 1.0, 5.0, 10.0, 20.0, 30.0, 50.0, 75.0, 100.0)
        private val HIGH = doubleArrayOf(0.0, 5.0, 10.0, 50.0, 100.0, 250.0, 500.0, 750.0, 1000.0)
        /** Dial range: 100 Mbps, or 1 Gbps once the speed goes past 100. */
        fun scaleMax(v: Double): Double = if (v > 100.0) 1000.0 else 100.0
        fun ticksFor(max: Double): DoubleArray = if (max > 100.0) HIGH else LOW
        /** Position 0..1 on the dial: ticks equally spaced, linear between them. */
        fun frac(v: Double, max: Double): Double {
            val t = ticksFor(max)
            if (v <= 0) return 0.0
            if (v >= t.last()) return 1.0
            for (i in 1 until t.size) if (v <= t[i]) {
                return ((i - 1) + (v - t[i - 1]) / (t[i] - t[i - 1])) / (t.size - 1)
            }
            return 1.0
        }
    }
}
