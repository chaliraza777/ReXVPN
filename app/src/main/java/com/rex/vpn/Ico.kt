package com.rex.vpn

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import androidx.core.graphics.PathParser

/**
 * The app's icons: thin lines with a light tint inside, all on the same 24 x 24 grid and with the same line
 * width, drawn in code so they are clear on every screen.
 */
class Ico(ctx: Context, kind: String) : View(ctx) {
    /** The back arrow points the other way on a page that is turned around. */
    override fun onRtlPropertiesChanged(d: Int) { super.onRtlPropertiesChanged(d); if (kind == "back") scaleX = if (d == LAYOUT_DIRECTION_RTL) -1f else 1f }
    override fun setContentDescription(d: CharSequence?) = super.setContentDescription(Words.tr(d))
    var kind: String = kind
        set(v) { if (field != v) { field = v; invalidate() } }
    var color = C.accent
        set(v) { field = v; invalidate() }
    /** Glyph size as a fraction of the view box. The bottom capsule sets
     *  this larger so HOME/LOGS read clearly at the edges. */
    var glyphScale = 0.56f
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        // Every icon button gets a spoken name (screen readers said nothing before); callers can set a better one.
        contentDescription = mapOf("paste" to "Paste", "pulse" to "Ping all", "bolt" to "Ping", "watch" to "Ping", "edit" to "Edit",
            "share" to "Share", "trash" to "Delete", "lock" to "Locked config", "copy" to "Copy", "qr" to "QR code", "sort" to "Sort",
            "refresh" to "Refresh", "link" to "Add subscription", "log" to "Logs", "power" to "Connect", "menu" to "Menu",
            "more" to "More", "gear" to "Settings", "add" to "Add subscription", "plus" to "Add config", "game" to "Game mode",
            "close" to "Close", "check" to "Save", "back" to "Back")[kind]
            ?: kind.replaceFirstChar { it.uppercase() }
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val s = minOf(width, height) * glyphScale
        if (s <= 0f) return
        val g = glyph(kind)
        c.save()
        c.translate((width - s) / 2f, (height - s) / 2f)
        c.scale(s / 24f, s / 24f)
        g.fill?.let {
            p.style = Paint.Style.FILL
            p.color = color
            p.alpha = (p.alpha * 0.18f).toInt()
            c.drawPath(it, p)
        }
        p.color = color
        p.style = Paint.Style.STROKE
        p.strokeWidth = g.width
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        c.drawPath(g.line, p)
        c.restore()
    }

    private class Glyph(val line: Path, val fill: Path?, val width: Float)

    companion object {
        private const val RING = "M3.5 12a8.5 8.5 0 1 0 17 0 8.5 8.5 0 1 0 -17 0"
        private const val PAGE = "M7 3h7l5 5v11a2 2 0 0 1 -2 2H7a2 2 0 0 1 -2 -2V5a2 2 0 0 1 2 -2z"
        private const val BOARD = "M7 5h10a2 2 0 0 1 2 2v12a2 2 0 0 1 -2 2H7a2 2 0 0 1 -2 -2V7a2 2 0 0 1 2 -2z"
        private const val PAD = "M7 7h10a5 5 0 0 1 4.9 5.8l-0.6 3.2a2.6 2.6 0 0 1 -4.6 1.1L15 15H9l-1.7 2.1a2.6 2.6 0 0 1 -4.6 -1.1l-0.6 -3.2A5 5 0 0 1 7 7z"
        private const val SHIELD = "M12 3 5 6v5.5c0 4.5 3 7.8 7 9.5 4 -1.7 7 -5 7 -9.5V6z"
        private const val CARD = "M5 5h14a2 2 0 0 1 2 2v10a2 2 0 0 1 -2 2H5a2 2 0 0 1 -2 -2V7a2 2 0 0 1 2 -2z"
        private const val LOCK = "M7 10.5h10a2 2 0 0 1 2 2V19a2 2 0 0 1 -2 2H7a2 2 0 0 1 -2 -2v-6.5a2 2 0 0 1 2 -2z"
        private const val TILE = "M8 7h8a5 5 0 0 1 0 10H8A5 5 0 0 1 8 7z"
        private const val SQUARE = "M8 3h8a5 5 0 0 1 5 5v8a5 5 0 0 1 -5 5H8a5 5 0 0 1 -5 -5V8a5 5 0 0 1 5 -5z"
        private const val GRID = "M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4z"
        private const val MOON = "M20 14.5A8.5 8.5 0 1 1 9.5 4a7 7 0 0 0 10.5 10.5z"
        private const val BOLT = "M13 3 5 13.5h6L10 21l9 -11h-6.5z"
        private const val PEN = "M4 20h4L19 9l-4 -4L4 16z"
        private const val WATCH = "M4.5 13.5a7.5 7.5 0 1 0 15 0 7.5 7.5 0 1 0 -15 0"
        private const val HOUSE = "M5.5 10v8.5a1.5 1.5 0 0 0 1.5 1.5h10a1.5 1.5 0 0 0 1.5 -1.5V10"
        private const val PAPER = "M7 3.5h7.5L19 8v10.5a2 2 0 0 1 -2 2H7a2 2 0 0 1 -2 -2v-13a2 2 0 0 1 2 -2z"
        private const val PIE = "M12 3.5a8.5 8.5 0 1 0 8.5 8.5H12z"

        /** Lines, and the tinted shape inside them (empty = none). Unit-tested: every entry must be readable. */
        internal val SHAPES: Map<String, Pair<String, String>> = mapOf(
            "menu" to ("M3.5 6.5h17M3.5 12h17M3.5 17.5h17" to ""),
            "more" to ("M11.2 5.5a0.8 0.8 0 1 0 1.6 0 0.8 0.8 0 1 0 -1.6 0M11.2 12a0.8 0.8 0 1 0 1.6 0 0.8 0.8 0 1 0 -1.6 0M11.2 18.5a0.8 0.8 0 1 0 1.6 0 0.8 0.8 0 1 0 -1.6 0" to ""),
            "paste" to ("${BOARD}M9 3h6v4H9zM9 12h6M9 16h4" to BOARD),
            "qr" to ("${GRID}M14 14h2v2M20 14v2M14 20h2M18 18h2v2" to GRID),
            "bolt" to (BOLT to BOLT),
            "pulse" to ("M3 12h4l2.5 -6 4.5 12 2.5 -6H21" to ""),
            "plus" to ("M12 8v8M8 12h8$SQUARE" to SQUARE),
            "add" to ("M12 5v14M5 12h14" to ""),
            "link" to ("M10 14a4 4 0 0 0 6 0.4l3 -3a4.2 4.2 0 0 0 -6 -6l-1.5 1.5M14 10a4 4 0 0 0 -6 -0.4l-3 3a4.2 4.2 0 0 0 6 6l1.5 -1.5" to "M8 9h8v6H8z"),
            "globe" to ("${RING}M3.5 12h17M12 3.5c5 5 5 12 0 17M12 3.5c-5 5 -5 12 0 17" to RING),
            "tile" to ("${TILE}M14 12a2 2 0 1 0 4 0 2 2 0 1 0 -4 0" to TILE),
            "usage" to ("${PIE}M16 3.5a8 8 0 0 1 4.5 4.5H16z" to PIE),
            "id" to ("${CARD}M7 10a2 2 0 1 0 4 0 2 2 0 1 0 -4 0M6.5 15.5h5M14.5 10h3M14.5 14h3" to CARD),
            "moon" to (MOON to MOON),
            "sun" to ("M8 12a4 4 0 1 0 8 0 4 4 0 1 0 -8 0M12 2.5v2M12 19.5v2M2.5 12h2M19.5 12h2M5.3 5.3l1.4 1.4M17.3 17.3l1.4 1.4M5.3 18.7l1.4 -1.4M17.3 6.7l1.4 -1.4" to "M8 12a4 4 0 1 0 8 0 4 4 0 1 0 -8 0"),
            "shield" to ("${SHIELD}M9 12l2 2 4 -4" to SHIELD),
            "apps" to ("${GRID}M14 14h6v6h-6z" to "${GRID}M14 14h6v6h-6z"),
            "gear" to ("M4 7h9M17 7h3M4 17h3M11 17h9M13 7a2 2 0 1 0 4 0 2 2 0 1 0 -4 0M7 17a2 2 0 1 0 4 0 2 2 0 1 0 -4 0" to ""),
            "info" to ("${RING}M12 11v5M12 8h0.01" to RING),
            "help" to ("${RING}M9.600 9.700a2.500 2.500 0 1 1 3.700 2.200c-0.900 0.500 -1.300 0.900 -1.300 1.900M12 16.500h0.01" to RING),
            "sort" to ("M4 7h16M4 12h10M4 17h5" to ""),
            "log" to ("${PAGE}M14 3v5h5M9 13h6M9 17h4" to PAGE),
            "share" to ("M12 15V4m-4 4 4 -4 4 4M5 12v6a2 2 0 0 0 2 2h10a2 2 0 0 0 2 -2v-6" to "M5 12h14v8H5z"),
            "trash" to ("M4 7h16M9 7V4h6v3M6 7l1 13h10l1 -13M10 11v5M14 11v5" to "M6 7l1 13h10l1 -13z"),
            "edit" to ("${PEN}M13 7l4 4" to PEN),
            "copy" to ("M9.5 8h9a2 2 0 0 1 2 2v8.5a2 2 0 0 1 -2 2h-9a2 2 0 0 1 -2 -2V10a2 2 0 0 1 2 -2zM16 8V5.500a2 2 0 0 0 -2 -2H5.500a2 2 0 0 0 -2 2V14a2 2 0 0 0 2 2h2" to "M9.5 8h9a2 2 0 0 1 2 2v8.5a2 2 0 0 1 -2 2h-9a2 2 0 0 1 -2 -2V10a2 2 0 0 1 2 -2z"),
            "lock" to ("${LOCK}M8 10.5V8a4 4 0 0 1 8 0v2.5M12 14.5v2.5" to LOCK),
            "refresh" to ("M19.5 9A8 8 0 0 0 5 8.500M4.5 15A8 8 0 0 0 19 15.500M5 4v4.500h4.500M19 20v-4.500h-4.500" to ""),
            "back" to ("M20 12H5m6 -6 -6 6 6 6" to ""),
            "right" to ("M9 6l6 6 -6 6" to ""),
            "down" to ("M6 9l6 6 6 -6" to ""),
            "close" to ("M6 6l12 12M18 6 6 18" to ""),
            "check" to ("M5 13l4.5 4.5L19 7" to ""),
            "home" to ("M3 11.5 12 4l9 7.500${HOUSE}M10 20v-4.500h4V20" to HOUSE),
            "logs" to ("${PAPER}M8.5 11h7M8.5 14h7M8.5 17h4" to PAPER),
            "power" to ("M12 3v9M6.6 6.6a8 8 0 1 0 10.8 0" to ""),
            "game" to ("${PAD}M8 9.500v3M6.5 11h3M15.5 10h0.01M17.5 12h0.01" to PAD),
            "watch" to ("${WATCH}M12 9.500v4l2.5 1.500M9.5 2.500h5" to WATCH),
            "plane" to ("M21 3 10.5 13.500M21 3l-7 18 -3.5 -7.500L3 10z" to "M21 3l-7 18 -3.5 -7.500L3 10z"),
            "hot" to ("M12 14v6M8 20h8M7.5 14.500a6.5 6.5 0 1 1 9 0M10 11.500a2.6 2.6 0 1 1 4 0" to ""),
            "key" to ("M4 15a4 4 0 1 0 8 0 4 4 0 1 0 -8 0M11 12l8 -8M16 7l3 3" to "M4 15a4 4 0 1 0 8 0 4 4 0 1 0 -8 0"),
            "cross" to ("M5 5l14 14M19 5 5 19" to ""),
        )

        private val made = HashMap<String, Glyph>()
        /** Read once per icon, then only scaled (called on the main thread only). */
        private fun glyph(kind: String): Glyph = made.getOrPut(kind) {
            val (l, f) = SHAPES[kind] ?: SHAPES.getValue("info")
            Glyph(PathParser.createPathFromPathData(l) ?: Path(), if (f.isEmpty()) null else PathParser.createPathFromPathData(f),
                if (kind in setOf("power", "add", "back", "right", "down", "close", "check", "menu")) 2.3f else 2f)
        }
    }
}
