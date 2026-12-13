package com.rex.vpn

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/** ReX colours: dark (neutral grey) or light (white), violet accent. onAccent = text on the accent colour. */
object C {
    var bg = 0; var card = 0; var card2 = 0; var sel = 0; var line = 0; var text = 0; var muted = 0; var logc = 0
    var accent = 0; var deep = 0; var gold = 0; var green = 0; var red = 0; var amber = 0; var coral = 0; var ripple = 0
    var light = false
    const val onAccent = -0x1
    init { set(false) }
    fun set(l: Boolean) {
        light = l
        deep = 0xFF6D5DF6.toInt()
        if (l) {
            bg = 0xFFF4F1FC.toInt(); card = 0xE6FFFFFF.toInt(); card2 = 0xD9EFEAFD.toInt(); sel = 0xE6EDE7FF.toInt(); line = 0x66B9A8E8
            text = 0xFF1E1537.toInt(); muted = 0xFF6B6385.toInt(); logc = 0xFF4B3F72.toInt(); accent = 0xFF7C3AED.toInt()
            gold = 0xFFB45309.toInt(); green = 0xFF0F9F5F.toInt(); red = 0xFFDC2626.toInt(); amber = 0xFFC27803.toInt(); coral = 0xFFC2410C.toInt(); ripple = 0x1F000000
        } else {
            // neutral dark (grey, not purple); the accent stays violet
            bg = 0xFF0E1016.toInt(); card = 0xD91D2029.toInt(); card2 = 0xCC272B36.toInt(); sel = 0xE6262A42.toInt(); line = 0x4D8B7CF8
            text = 0xFFECEEF2.toInt(); muted = 0xFF9AA1AC.toInt(); logc = 0xFFC3C9D3.toInt(); accent = 0xFF8B7CF8.toInt()
            gold = 0xFFFAC775.toInt(); green = 0xFF3FD18B.toInt(); red = 0xFFF26B6B.toInt(); amber = 0xFFF0B44C.toInt(); coral = 0xFFF0997B.toInt(); ripple = 0x22FFFFFF
        }
    }
}

/** Every screen: the chosen theme. A screen opened before a theme change redraws itself when it comes back. */
open class Base : androidx.appcompat.app.AppCompatActivity() {
    private var shown = false
    /** A see-through screen over other apps (the Switch sheet). */
    open val sheet = false
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        Lock.arm(this)   // signature gate before any locked config is parsed
        shown = Store.flag(this, "light", false)
        C.set(shown)
        setTheme(if (sheet) (if (shown) R.style.Theme_RT_Sheet_Light else R.style.Theme_RT_Sheet) else if (shown) R.style.Theme_RT_Light else R.style.Theme_RT)
        super.onCreate(savedInstanceState)
    }
    override fun onResume() {
        super.onResume()
        if (Store.flag(this, "light", false) != shown) recreate()
    }
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun box(color: Int, radius: Float, stroke: Int = 0, strokeW: Int = 0): GradientDrawable = glass(color, radius, stroke, strokeW)

/** Light glass: translucent vertical gradient + soft luminous border (fake blur, cheap on lists). */
fun glass(color: Int, radius: Float, stroke: Int = 0, strokeW: Int = 0): GradientDrawable {
    fun shift(c: Int, f: Float): Int {
        val a = (c ushr 24) and 0xFF
        fun ch(v: Int) = (v + (255 - v) * f).toInt().coerceIn(0, 255)
        return (a shl 24) or (ch((c shr 16) and 0xFF) shl 16) or (ch((c shr 8) and 0xFF) shl 8) or ch(c and 0xFF)
    }
    val g = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(shift(color, if (C.light) 0.05f else 0.10f), color))
    g.cornerRadius = radius
    if (strokeW > 0) g.setStroke(strokeW, stroke)
    return g
}

/** Page backdrop: soft violet-tinted gradient so glass cards have something to float over. */
fun pageBg(): GradientDrawable = GradientDrawable(
    GradientDrawable.Orientation.TL_BR,
    if (C.light) intArrayOf(0xFFF8F5FF.toInt(), 0xFFECE6FB.toInt(), 0xFFE3F4F7.toInt())
    else intArrayOf(0xFF12101E.toInt(), 0xFF0E1016.toInt(), 0xFF0C1418.toInt()))

fun Context.press(color: Int, radius: Float, stroke: Int = 0, strokeW: Int = 0): Drawable =
    android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.ripple), glass(color, radius, stroke, strokeW), box(-0x1, radius))

/** Gentle entrance: fade + rise, staggered by [index]. Cheap, list-safe. */
fun View.enterAnim(index: Int = 0) {
    alpha = 0f; translationY = 14f
    animate().alpha(1f).translationY(0f).setStartDelay((index.coerceIn(0, 8) * 35).toLong())
        .setDuration(260).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
}

/** Smooth background colour morph (connect pill state changes). */
fun View.morphBg(from: Int, to: Int, radius: Float) {
    val anim = android.animation.ValueAnimator.ofArgb(from, to)
    anim.duration = 420
    anim.addUpdateListener { background = glass(it.animatedValue as Int, radius, 0x40FFFFFF, 1) }
    anim.start()
}

fun Context.label(text: CharSequence, size: Float, color: Int, bold: Boolean = false): TextView {
    val t = TextView(this)
    t.text = text
    t.textSize = size
    t.setTextColor(color)
    if (bold) t.setTypeface(t.typeface, android.graphics.Typeface.BOLD)
    return t
}

fun Context.chip(text: String, on: Boolean): TextView {
    val t = label(text, 13f, if (on) C.onAccent else C.text, on)
    t.background = press(if (on) C.accent else C.card, dp(16).toFloat(), if (on) C.accent else C.line, 1)
    t.setPadding(dp(13), dp(7), dp(13), dp(7))
    return t
}

fun Context.input(hint: String, value: String = "", type: Int = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS): android.widget.EditText {
    val e = android.widget.EditText(this)
    e.hint = hint
    e.inputType = type
    e.setText(value)
    e.setTextColor(C.text)
    e.setHintTextColor(C.muted)
    e.textSize = 15f
    e.background = glass(C.card, dp(14).toFloat(), C.line, 1)
    e.setPadding(dp(14), dp(11), dp(14), dp(11))
    return e
}

fun Context.button(text: String, primary: Boolean): TextView {
    val b = label(text, 15f, if (primary) C.onAccent else C.text, true)
    b.gravity = Gravity.CENTER
    b.background = press(if (primary) C.accent else C.card2, dp(14).toFloat())
    b.setPadding(dp(14), dp(13), dp(14), dp(13))
    return b
}

fun Context.pill(text: String, color: Int): TextView {
    val t = label(text, 10f, color, true)
    t.background = box((color and 0x00FFFFFF) or 0x2A000000, dp(8).toFloat())
    t.setPadding(dp(7), dp(2), dp(7), dp(2))
    return t
}

fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Speed like 1.2 MB/s. */
fun speed(bps: Double): String {
    val u = arrayOf("B", "KB", "MB", "GB")
    var v = maxOf(0.0, bps)
    var i = 0
    while (v >= 1024 && i < 3) { v /= 1024; i++ }
    return String.format(Locale.US, if (i > 0 && v < 10) "%.1f %s/s" else "%.0f %s/s", v, u[i])
}

fun size(b: Double): String {
    val u = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = maxOf(0.0, b)
    var i = 0
    while (v >= 1024 && i < 4) { v /= 1024; i++ }
    return String.format(Locale.US, if (i > 0 && v < 10) "%.2f %s" else "%.1f %s", v, u[i])
}

/** A bottom sheet with big rows. */
class Item(val icon: String, val text: String, val color: Int = C.text, val go: () -> Unit)

fun android.app.Activity.sheet(title: String, items: List<Item>) {
    val d = android.app.Dialog(this)
    d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val root = LinearLayout(this)
    root.orientation = LinearLayout.VERTICAL
    val bg = GradientDrawable()
    bg.colors = intArrayOf(C.card, C.card2)
    val r = dp(22).toFloat()
    bg.cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    root.background = bg
    root.setPadding(dp(16), dp(12), dp(16), dp(18))
    val h = View(this)
    h.background = box(C.line, dp(3).toFloat())
    root.addView(h, lp(dp(40), dp(5)).also { it.gravity = Gravity.CENTER_HORIZONTAL; it.bottomMargin = dp(12) })
    if (title.isNotEmpty()) root.addView(label(title, 17f, C.text, true).also { it.setPadding(dp(4), 0, 0, dp(6)) })
    for (it in items) {
        val row = LinearLayout(this)
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = press(C.card2, dp(12).toFloat())
        row.setPadding(dp(12), dp(10), dp(14), dp(10))
        if (it.icon.matches(Regex("[a-z]+"))) {
            val tint = if (it.color == C.text) C.accent else it.color
            val ib = android.widget.FrameLayout(this)
            ib.background = box((tint and 0x00FFFFFF) or 0x22000000, dp(10).toFloat())
            ib.addView(Ico(this, it.icon).also { v -> v.color = tint }, android.widget.FrameLayout.LayoutParams(dp(32), dp(32)))
            row.addView(ib, lp(dp(32), dp(32)))
        } else {
            val ic = label(it.icon, 16f, it.color)
            ic.gravity = Gravity.CENTER
            row.addView(ic, lp(dp(30), WRAP))
        }
        row.addView(label(it.text, 15f, it.color), lp(0, WRAP, 1f).also { l -> l.marginStart = dp(8) })
        row.setOnClickListener { _ -> d.dismiss(); it.go() }
        root.addView(row, lp(MATCH, WRAP).also { l -> l.topMargin = dp(8) })
    }
    val sv = android.widget.ScrollView(this)
    sv.addView(root)
    d.setContentView(sv)
    d.window?.let { w ->
        w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        w.setGravity(Gravity.BOTTOM)
        w.setLayout(MATCH, WRAP)
    }
    d.show()
    root.translationY = 60f; root.alpha = 0f
    root.animate().translationY(0f).alpha(1f).setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
}

fun Context.toast(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_SHORT).show()

/** Free Host / SNI (NetMod / HTTP Custom style): any hostname is allowed, on any domain.
 *  Only basic sanity is checked so the value can't break headers or link parsing:
 *  letters, digits, dots, hyphens, underscores, an optional "*." wildcard prefix, an
 *  optional trailing dot, and an optional :port (or [IPv6]:port). Empty = allowed. */
fun validHostName(h: String): Boolean {
    val a = h.trim()
    if (a.isEmpty()) return true
    return Regex("^\\[[0-9a-fA-F:]+\\](:[0-9]{1,5})?$").matches(a) ||
        Regex("^(\\*\\.)?[A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?(\\.[A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?)*\\.?(:[0-9]{1,5})?$").matches(a)
}

/** Keep the screen clear of the status and navigation bars (Android 15+ draws apps edge to edge). */
fun View.safeArea() {
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            i
        }
    } else fitsSystemWindows = true
}

/** Elapsed session time like 01:23:45 (hours grow past 24). */
fun fmtElapsed(sec: Long): String {
    val s = maxOf(0L, sec)
    return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
}

/** Pill speed line: down first, then up (like the old status line). */
fun speedLine(rxBps: Long, txBps: Long): String = "↓ " + speed(rxBps.toDouble()) + "   ↑ " + speed(txBps.toDouble())

/** Pill usage line shown under the speed. */
fun usageLine(sessRx: Long, sessTx: Long): String = "Usage  ↓ " + size(sessRx.toDouble()) + "  ↑ " + size(sessTx.toDouble())

/** Battery gate for notification reposts (pure, unit-tested): never repost while the screen
 *  is off, and never repost identical content. The chronometer keeps time by itself, so an
 *  unchanged card needs no work at all. */
object NotifGate {
    fun shouldPost(screenInteractive: Boolean, contentChanged: Boolean): Boolean =
        screenInteractive && contentChanged
}

/** Notification / switch title with the server flag in front, globe when unknown. */
fun flagTitle(code: String?, title: String): String = Geo.flag(code) + "  " + title

/** Professional glass update popup: logo, new version, highlights, Update now / Later / Skip. */
fun android.app.Activity.updatePopup(info: Update.Info, onLater: () -> Unit, onSkip: () -> Unit) {
    val d = android.app.Dialog(this)
    d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val root = LinearLayout(this)
    root.orientation = LinearLayout.VERTICAL
    root.gravity = Gravity.CENTER_HORIZONTAL
    root.background = glass(C.card, dp(26).toFloat(), C.line, 1)
    root.setPadding(dp(24), dp(24), dp(24), dp(18))
    val logo = android.widget.ImageView(this)
    logo.setImageResource(R.drawable.logo)
    root.addView(logo, lp(dp(72), dp(72)))
    root.addView(label("🎉 New update available", 19f, C.text, true).also { it.gravity = Gravity.CENTER; it.setPadding(0, dp(14), 0, 0) })
    root.addView(label("ReX VPN v" + info.latest + "  ·  you have v" + info.current, 13f, C.muted).also { it.gravity = Gravity.CENTER; it.setPadding(0, dp(5), 0, 0) })
    val hl = Update.highlights(info.notes)
    if (hl.isNotEmpty()) root.addView(label(hl, 13f, C.text).also { it.setPadding(0, dp(14), 0, 0); it.setLineSpacing(0f, 1.25f) })
    val upd = button("⬇  Update now", true)
    upd.setOnClickListener { d.dismiss(); try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(info.url))) } catch (e: Exception) { } }
    root.addView(upd, lp(MATCH, WRAP).also { it.topMargin = dp(20) })
    val row = LinearLayout(this); row.gravity = Gravity.CENTER
    val later = label("Later", 14f, C.accent, true); later.setPadding(dp(18), dp(12), dp(18), dp(6))
    later.setOnClickListener { d.dismiss(); onLater() }
    val skip = label("Skip this version", 14f, C.muted); skip.setPadding(dp(18), dp(12), dp(18), dp(6))
    skip.setOnClickListener { d.dismiss(); onSkip() }
    row.addView(later); row.addView(skip)
    root.addView(row)
    d.setContentView(root)
    d.window?.let { w ->
        w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        w.setLayout((resources.displayMetrics.widthPixels * 0.88).toInt(), WRAP)
    }
    d.show()
    root.alpha = 0f; root.scaleX = 0.92f; root.scaleY = 0.92f
    root.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260)
        .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
}


/**
 * Bottom-bar geometry (dp), shared by MainActivity and unit-tested so the raised
 * connect button can never be clipped by the bar again (the v1.0.10 bug: pill
 * elevation 16 sat above button elevation 12 and cut the START label).
 * Bar area [WRAP_H] tall; pill [PILL_H] at its bottom; ring box [RING] at the top
 * with the [BUTTON] circle centred in it; three text lines under the button.
 */
object BarGeo {
    const val WRAP_H = 158
    const val PILL_H = 76
    const val RING = 100
    const val BUTTON = 84
    const val ICON = 34
    const val PILL_ELEV = 6
    const val CENTER_ELEV = 18
    val pillTop get() = WRAP_H - PILL_H
    val buttonTop get() = (RING - BUTTON) / 2
    val buttonBottom get() = buttonTop + BUTTON
    val textTop get() = RING
    /** Segment width at a screen width: 4 segments (0.9) + centre spacer (1.55),
     *  bar margins 12+12 and pill padding 6+6. */
    fun segmentWidth(screenDp: Int): Double {
        val inner = screenDp - 24 - 12
        return inner * 0.9 / (4 * 0.9 + 1.55)
    }
}

/**
 * Animated ring around the round connect button, like the reference bar:
 *  - mode 0 (disconnected): soft purple halo gently pulsing
 *  - mode 1 (connecting): pale track ring with a bright blue dot orbiting it
 *  - mode 2 (connected): soft green halo, calm slow pulse
 *  - mode 3 (kill-switch blocked): soft red halo
 * Animations pause when the view leaves the window / activity pauses
 * ([setAnimating] false) so they cost no battery in the background.
 */
class ConnectRingView(c: Context) : View(c) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var anim: android.animation.ValueAnimator? = null
    private var phase = 0f          // 0..1 pulse / orbit phase
    private var running = true
    /** 0 halo, 1 orbiting dot, 2 green halo, 3 red halo. */
    var mode = 0
        set(v) { if (field != v) { field = v; restart() } }
    init { isClickable = false; isFocusable = false }
    fun setAnimating(on: Boolean) { if (running != on) { running = on; restart() } }
    private fun restart() {
        anim?.cancel(); anim = null; phase = 0f
        if (!running || !isAttachedToWindow) { invalidate(); return }
        val dur = when (mode) { 1 -> 1100L; 2 -> 2400L; else -> 1600L }
        anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = dur
            repeatCount = android.animation.ValueAnimator.INFINITE
            if (mode != 1) repeatMode = android.animation.ValueAnimator.REVERSE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { phase = it.animatedValue as Float; invalidate() }
            start()
        }
        invalidate()
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); restart() }
    override fun onDetachedFromWindow() { anim?.cancel(); anim = null; super.onDetachedFromWindow() }
    override fun onDraw(cv: android.graphics.Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val rOut = minOf(width, height) / 2f
        when (mode) {
            1 -> {
                // pale track + orbiting blue dot with a short trailing arc
                val r = rOut - context.dp(7)
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = context.dp(3).toFloat()
                paint.color = 0x5538BDF8
                cv.drawCircle(cx, cy, r, paint)
                val ang = -90f + phase * 360f
                paint.color = 0xFF0284C7.toInt()
                paint.strokeCap = android.graphics.Paint.Cap.ROUND
                cv.drawArc(android.graphics.RectF(cx - r, cy - r, cx + r, cy + r), ang - 55f, 55f, false, paint)
                val a = Math.toRadians(ang.toDouble())
                paint.style = android.graphics.Paint.Style.FILL
                cv.drawCircle(cx + r * kotlin.math.cos(a).toFloat(), cy + r * kotlin.math.sin(a).toFloat(),
                    context.dp(6).toFloat(), paint)
            }
            else -> {
                val col = when (mode) { 2 -> 0xFF22C55E.toInt(); 3 -> 0xFFEF4444.toInt(); else -> 0xFF8B5CF6.toInt() }
                val pulse = 0.5f + 0.5f * kotlin.math.sin(phase * Math.PI).toFloat()
                // two soft halo rings breathing outward
                paint.style = android.graphics.Paint.Style.STROKE
                for (i in 0..1) {
                    val f = (pulse + i * 0.45f) % 1f
                    val r = rOut - context.dp(16) + f * context.dp(13)
                    paint.strokeWidth = context.dp(7 - i * 2).toFloat()
                    paint.color = (col and 0x00FFFFFF) or (((1f - f) * 90).toInt() shl 24)
                    cv.drawCircle(cx, cy, r, paint)
                }
                paint.strokeWidth = context.dp(2).toFloat()
                paint.color = (col and 0x00FFFFFF) or 0x66000000
                cv.drawCircle(cx, cy, rOut - context.dp(15), paint)
            }
        }
    }
}
