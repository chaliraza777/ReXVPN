package com.rex.vpn

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.util.UUID
import java.util.concurrent.Executors

/** Configs with subscription tabs (swipe between subscriptions) and a logs overlay page
 *  above the bottom capsule (Home | Connect | Logs). */
class MainActivity : Base() {
    companion object {
        const val CONNECT = "com.rex.vpn.CONNECT"
        const val TOGGLE = "com.rex.vpn.TOGGLE"
        const val PING = "com.rex.vpn.PING"
        const val GAME = "com.rex.vpn.GAME"
        const val SUPPORT = "https://t.me/ReXUI_Support"
        /** The virtual "All configs" page (Settings toggle); never stored as a group. */
        const val ALL = "__all"
        /** Action chips on the Subscriptions screen: the config cards' look, a little bigger to tap. */
        private const val SUB_ICON_DP = 29
    }
    private val pool = Executors.newFixedThreadPool(6)
    /** Pings wait in their own line: a long "Ping all" does not hold up updates, the leak test or anything else. */
    private val pings = java.util.concurrent.ThreadPoolExecutor(6, 6, 30L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>()).also { it.allowCoreThreadTimeOut(true) }
    /** Background work that never crashes when it lands after the screen closed
     *  (a delayed ping / refresh used to hit the stopped pool and crash the app). */
    private fun bg(on: java.util.concurrent.ExecutorService = pool, job: () -> Unit) {
        if (isFinishing || isDestroyed || on.isShutdown) return
        try { on.execute { try { job() } catch (e: Throwable) { Core.log("Note: " + (e.message ?: e.javaClass.simpleName)) } } }
        catch (e: java.util.concurrent.RejectedExecutionException) { }
    }
    private fun onUi(job: () -> Unit) = runOnUiThread { if (!isFinishing && !isDestroyed) job() }
    /** The config as it is saved now (the row's copy can be from before a refresh / edit). */
    private fun fresh(p: Profile): Profile? = Store.profiles(this).firstOrNull { it.id == p.id }
    private var list = listOf<Profile>()
    private lateinit var tabs: LinearLayout
    private var tabsScroll: HorizontalScrollView? = null
    private val tabChips = LinkedHashMap<String, TextView>()
    private var tabChipKey = ""
    private var frameRef: FrameLayout? = null
    private lateinit var logList: ListView
    /** One pager page per subscription group: free swipe across subscriptions only (logs is an overlay). */
    private class Page(val gid: String, val root: View, val adapter: CfgAd,
                       val empty: TextView, val swipe: androidx.swiperefreshlayout.widget.SwipeRefreshLayout,
                       val subCard: LinearLayout, val lv: ListView)
    private val pageViews = LinkedHashMap<String, Page>()
    private var pageGroups: List<Group> = listOf()
    private val groupLists = HashMap<String, List<Profile>>()
    private lateinit var dotsRow: LinearLayout
    private var logsOverlay: View? = null
    private var logEmptyView: TextView? = null
    private var logsVisible = false
    private var homeSeg: LinearLayout? = null
    private var logsSeg: LinearLayout? = null
    /** Cached selection: rows / drawState must never call Store.selected() (it decrypts every profile). */
    private var selectedId: String? = null
    private var selectedProfile: Profile? = null
    private val groupUsed = HashMap<String, Long>()
    private var lastLogNotify = 0L
    private var logPending = false
    private val logFlush = Runnable {
        logPending = false; lastLogNotify = android.os.SystemClock.uptimeMillis()
        if (logsVisible) { logAd.refresh(); logEmptyView?.visibility = if (logAd.count == 0) View.VISIBLE else View.GONE }
    }
    /** Redraw the rows: calls close together (Ping all: one per config) become one redraw. */
    private fun notifyLists() {
        if (listsPosted) return
        listsPosted = true
        ui.postDelayed(listsDraw, (lastListDraw + 90 - android.os.SystemClock.uptimeMillis()).coerceIn(0, 90))
    }
    private var listsPosted = false
    private var lastListDraw = 0L
    private val listsDraw = Runnable {
        listsPosted = false; lastListDraw = android.os.SystemClock.uptimeMillis()
        pageViews.values.forEach { it.adapter.notifyDataSetChanged() }
    }
    private lateinit var fab: LinearLayout
    private lateinit var fabIcon: Ico
    private lateinit var fabSpin: android.widget.ProgressBar
    private lateinit var status: TextView
    private lateinit var timerChip: TextView
    private lateinit var pillDown: TextView
    private lateinit var pillUp: TextView
    private var fitSpeeds: () -> Unit = {}   // both speeds stay whole: they get a little smaller together
    private var fitTotal: () -> Unit = { }
    private lateinit var pillTotal: TextView
    private lateinit var cfgDot: View
    private lateinit var cfgBadge: TextView
    private lateinit var cfgName: TextView
    private lateinit var cfgPing: TextView
    private lateinit var fabRing: FrameLayout
    private var homeIcon: Ico? = null
    private var logsIcon: Ico? = null
    private lateinit var pill: FrameLayout
    private var dots: List<View> = listOf()
    private val DRAWER_DP = 268
    private val logAd = LogAd()
    private val ui = Handler(Looper.getMainLooper())
    private var lastListState = ""
    private var lastRx = -1L
    private var lastTx = -1L

    private val scan = registerForActivityResult(ScanContract()) { r -> r.contents?.let { importText(it) } }
    private val openFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { u -> u?.let { readUri(it) } }
    private var pendingSave = ""
    private val saveFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")) { u ->
        // Android closed the app while the folder was being chosen: nothing is left to write, and an empty backup would look like a good one
        if (u != null && pendingSave.isEmpty()) { try { android.provider.DocumentsContract.deleteDocument(contentResolver, u) } catch (e: Exception) { }; toast("Not saved, please try again") }
        else if (u != null) try { contentResolver.openOutputStream(u)?.use { it.write(pendingSave.toByteArray()) }; toast("Saved") } catch (e: Exception) { toast("Could not save: " + (e.message ?: "")) }
    }

    /** A config file (txt, conf, rext…) from the file picker, "Open with" or a share. */
    private fun readUri(u: android.net.Uri) {
        val t = readFile(u) ?: return
        importText(t)
    }

    private fun saveText(name: String, text: String) {
        pendingSave = text
        saveFile.launch(name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "config" } + ".txt")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        holdShortcuts()
        Store.tab = Store.str(this, "tab", "default")   // remember the last subscription tab across restarts
        maybeCheckUpdate()
        val frame = FrameLayout(this)
        frame.background = pageBg()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        frame.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))

        // top bar
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(5), dp(6), dp(4), 0)
        bar.addView(ico("menu") { drawer(true) })
        bar.addView(label("ReX VPN", 19f, C.text, true).also {
            it.setPadding(dp(6), 0, 0, 0); it.maxLines = 1; it.gravity = Gravity.CENTER_VERTICAL
            it.setAutoSizeTextTypeUniformWithConfiguration(13, 17, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }, lp(0, dp(30), 1f))
        bar.addView(ico("paste") { importClipboard() })
        bar.addView(ico("qr") { scanQr() })
        bar.addView(ico("pulse") { pingAll() })
        bar.addView(ico("plus") { addMenu() })
        val more = ico("more") { }
        more.setOnClickListener { moreMenu(more) }
        bar.addView(more)
        // narrow phones: slightly tighter icons so the title keeps its room
        if (resources.displayMetrics.widthPixels / resources.displayMetrics.density < 380)
            for (i in 0 until bar.childCount) bar.getChildAt(i).let { v -> if (v is Ico) v.layoutParams = lp(dp(40), dp(44)) }
        root.addView(bar)

        // subscription tabs
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        tabs = LinearLayout(this)
        tabs.gravity = Gravity.CENTER_VERTICAL
        tabs.setPadding(dp(12), dp(4), dp(12), dp(6))
        tabsScroll = hs
        hs.addView(tabs)
        root.addView(hs)
        // page dots (one per subscription page; rebuilt when groups change)
        dotsRow = LinearLayout(this)
        dotsRow.gravity = Gravity.CENTER
        root.addView(dotsRow, lp(MATCH, WRAP).also { it.bottomMargin = dp(4) })

        // logs: its own overlay page (NOT a pager page), capsule stays visible under it
        val p2 = LinearLayout(this)
        p2.orientation = LinearLayout.VERTICAL
        p2.background = pageBg()
        p2.isClickable = true   // swallow touches so the pager underneath never moves
        // NO elevation here: the overlay's drop shadow was the dark strip Ali saw above the capsule.
        p2.visibility = View.GONE
        val lb = LinearLayout(this)
        lb.gravity = Gravity.CENTER_VERTICAL
        lb.setPadding(dp(16), dp(10), dp(8), dp(4))
        lb.addView(label("Logs", 17f, C.text, true), lp(0, WRAP, 1f))
        val lv = Ico(this, "bolt")
        lv.contentDescription = "Continuous ping"
        lv.setOnClickListener { liveTap() }
        liveBtn = lv
        lb.addView(lv, lp(dp(36), dp(36)).also { it.marginEnd = dp(4) })
        lb.addView(rowIco("copy", C.accent) { copyText(synchronized(Core.logs) { Core.logs.joinToString("\n") { BannerHtml.plainLogLine(it) } }) })
        lb.addView(rowIco("trash", C.red) { Core.clearLogs() })
        val logsClose = Ico(this, "close"); logsClose.color = C.muted
        logsClose.contentDescription = "Close logs"
        logsClose.background = press(0x00000000, dp(18).toFloat())
        logsClose.setOnClickListener { showLogs(false) }
        lb.addView(logsClose, lp(dp(38), dp(40)))
        p2.addView(lb)
        logList = ListView(this)
        logList.adapter = logAd
        logList.divider = null
        logList.setPadding(dp(14), 0, dp(14), dp(16))
        logList.clipToPadding = false
        logList.transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL   // follows new lines while at the bottom; reading older lines is not pulled away
        logList.isNestedScrollingEnabled = false
        logList.isVerticalScrollBarEnabled = false
        p2.addView(logList, lp(MATCH, 0, 1f))
        val logEmpty = label("No logs yet.\nConnect a config and the connection log will appear here.", 13.5f, C.muted)
        logEmpty.gravity = Gravity.CENTER
        logEmpty.setPadding(dp(32), dp(48), dp(32), 0)
        logEmpty.visibility = View.GONE
        p2.addView(logEmpty, p2.indexOfChild(logList), lp(MATCH, WRAP))   // above the empty list, near the top
        logEmptyView = logEmpty
        logsOverlay = p2

        // pager: subscription pages only
        val pager = ViewPager2(this)
        pager.offscreenPageLimit = 1   // one neighbour alive: smooth swipe without keeping every page bound
        pager.overScrollMode = View.OVER_SCROLL_NEVER
        (pager.getChildAt(0) as? RecyclerView)?.let { it.itemAnimator = null; it.overScrollMode = View.OVER_SCROLL_NEVER }
        pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = pageGroups.size
            // One view type per page id (not per position): when pages are added or removed
            // (All tab on/off, new subscription) a recycled holder can never show another page.
            override fun getItemViewType(position: Int) = pageType(pageGroups.getOrNull(position)?.id ?: "")
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val v = pageViews[pageTypeIds.getOrNull(viewType)?.substringAfter('|')]?.root ?: View(this@MainActivity)
                (v.parent as? ViewGroup)?.removeView(v)
                v.layoutParams = RecyclerView.LayoutParams(MATCH, MATCH)
                return object : RecyclerView.ViewHolder(v) {}
            }
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
        }
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                // Cheap sync only — NO reload() here (rebuilding tabs/cards/lists mid-swipe was the lag).
                drawDots(position)
                pageGroups.getOrNull(position)?.let { g ->
                    if (Store.tab != g.id) {
                        Store.tab = g.id; Store.setStr(this@MainActivity, "tab", g.id)
                        list = groupLists[g.id] ?: listOf()
                        restyleTabs()
                    }
                }
            }
            override fun onPageScrolled(position: Int, offset: Float, px: Int) {
                // dots glide with the finger instead of jumping (and never change layout size)
                val t = position + offset
                dots.forEachIndexed { i, v ->
                    val d = (1f - kotlin.math.abs(t - i)).coerceIn(0f, 1f)
                    v.scaleX = 1f + 2f * d; v.alpha = 0.45f + 0.55f * d
                }
            }
        })
        this.pager = pager
        root.addView(pager, lp(MATCH, 0, 1f))

        // Bottom capsule (Ali's screenshot design): HOME | glowing power
        // button | status + timer/ping chip, outlined speed pill, config
        // chip (protocol + name, NO config-change arrow) | LOGS with dot.
        // Purple when not connected, deep teal when connected.
        pill = FrameLayout(this)
        pill.background = barBg(Core.OFF)
        pill.elevation = dp(6).toFloat()
        pill.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        pill.clipToOutline = true   // presses and glows stay inside the round capsule
        fun segment(icon: String, text: String, desc: String, dot: Boolean): LinearLayout {
            val seg = LinearLayout(this)
            seg.orientation = LinearLayout.VERTICAL
            // HOME/LOGS sit 7% of capsule width inside the border
            // (Ali-confirmed demo v3 inset), never flush with it
            seg.gravity = Gravity.CENTER_VERTICAL or
                (if (icon == "home") Gravity.START else Gravity.END)
            val inset = CapsuleGeo.segInset(
                (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt())
            if (icon == "home") seg.setPadding(dp(inset), 0, 0, 0)
            else seg.setPadding(0, 0, dp(inset), 0)
            seg.contentDescription = desc
            seg.background = capRipple()
            val iconFrame = FrameLayout(this)
            // transparent clear icon: line glyph, no filled chip behind it
            val ic = Ico(this, icon); ic.color = 0xE6FFFFFF.toInt(); ic.glyphScale = 0.82f
            if (icon == "home") homeIcon = ic else logsIcon = ic
            val iconDp = CapsuleGeo.iconSize(
                (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt())
            iconFrame.addView(ic, FrameLayout.LayoutParams(dp(iconDp), dp(iconDp)))
            if (dot) {
                val d = View(this)
                d.background = box(0xFF2DD4BF.toInt(), dp(5).toFloat(), 0xFF134E4A.toInt(), dp(1))
                iconFrame.addView(d, FrameLayout.LayoutParams(dp(10), dp(10), Gravity.TOP or Gravity.END).also { it.topMargin = dp(1); it.marginEnd = dp(1) })
            }
            seg.addView(iconFrame, lp(dp(iconDp), dp(iconDp)))
            // label exactly under the icon, same width, centred on it
            seg.addView(label(text, 11.5f, 0xE6FFFFFF.toInt(), true).also {
                it.gravity = Gravity.CENTER; it.maxLines = 1; it.letterSpacing = 0.04f
                it.setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }, lp(dp(iconDp), dp(15)))
            return seg
        }
        val screenDp = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt()
        val segW = CapsuleGeo.segWidth(screenDp)
        val home = segment("home", "HOME", "Home, back to Default", false)
        home.setOnClickListener { homeTap() }
        homeSeg = home
        pill.addView(home, FrameLayout.LayoutParams(dp(segW), MATCH, Gravity.START or Gravity.CENTER_VERTICAL))
        val logs = segment("logs", "LOGS", "Logs", true)
        logs.setOnClickListener { showLogs(!logsVisible) }
        logsSeg = logs
        pill.addView(logs, FrameLayout.LayoutParams(dp(segW), MATCH, Gravity.END or Gravity.CENTER_VERTICAL))

        // centre placement (Ali's reference): power ring, then a column
        // whose status row centres over the wide speed pill, config chip
        // centred under it — no empty gap, pills not shifted right.
        val statusRow = LinearLayout(this)
        statusRow.orientation = LinearLayout.HORIZONTAL
        statusRow.gravity = Gravity.CENTER
        status = label("Not Connected", 14f, C.onAccent, true)
        status.maxLines = 1; status.ellipsize = TextUtils.TruncateAt.END
        statusRow.addView(status)
        timerChip = label("", 10.5f, 0xFF5EEAD4.toInt(), true)
        timerChip.maxLines = 1
        timerChip.background = box(0x59000000.toInt(), dp(12).toFloat(), 0x33FFFFFF, dp(1))
        timerChip.setPadding(dp(7), dp(3), dp(7), dp(3))
        timerChip.visibility = View.GONE
        statusRow.addView(timerChip, lp(WRAP, WRAP).also { it.leftMargin = dp(8) })
        // statusRow is added to the pill column below, centred over the pill

        // glowing ring around the normal round power button
        fabRing = FrameLayout(this)
        fabRing.background = ringBg(0x66FFFFFF.toInt())
        fab = LinearLayout(this)
        fab.orientation = LinearLayout.VERTICAL
        fab.gravity = Gravity.CENTER
        fab.contentDescription = "Connect"
        fab.background = fabBg(0xFF7F70F7.toInt(), 0xFF6A35E0.toInt())
        fab.elevation = dp(4).toFloat()
        fabIcon = Ico(this, "power"); fabIcon.color = C.onAccent; fabIcon.glyphScale = 0.72f
        // icon/spinner scale with the button so nothing clips on small screens
        val fabIconDp = (CapsuleGeo.buttonSize(screenDp) * 0.8).toInt()
        fab.addView(fabIcon, lp(dp(fabIconDp), dp(fabIconDp)))
        fabSpin = android.widget.ProgressBar(this)
        fabSpin.isIndeterminate = true
        fabSpin.indeterminateTintList = android.content.res.ColorStateList.valueOf(C.onAccent)
        fabSpin.visibility = View.GONE
        val fabSpinDp = (CapsuleGeo.buttonSize(screenDp) * 0.65).toInt()
        fab.addView(fabSpin, lp(dp(fabSpinDp), dp(fabSpinDp)))
        fab.setOnClickListener { toggle() }
        fab.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    fab.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).start()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    fab.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            }
            false
        }
        fabRing.addView(fab, FrameLayout.LayoutParams(dp(CapsuleGeo.buttonSize(screenDp)), dp(CapsuleGeo.buttonSize(screenDp)), Gravity.CENTER))
        pill.addView(fabRing, FrameLayout.LayoutParams(dp(CapsuleGeo.ringSize(screenDp)), dp(CapsuleGeo.ringSize(screenDp)),
            Gravity.START or Gravity.CENTER_VERTICAL).also { it.leftMargin = dp(CapsuleGeo.ringLeft(screenDp).toInt()) })

        val stack = LinearLayout(this)
        val pillW = dp(CapsuleGeo.stackWidth(screenDp).toInt())
        stack.orientation = LinearLayout.VERTICAL
        stack.gravity = Gravity.CENTER_HORIZONTAL
        // like the config chip below: grows to the right when the time needs it, never over the power button
        // On a narrow phone or with big letters the word gets smaller: the time is never cut.
        val room = pillW + dp(CapsuleGeo.chipExtra(screenDp).toInt())
        val word = CapsuleGeo.wordScale(room, status.paint.measureText(tr("Connected")), timerChip.paint.measureText("00:00:00"), dp(8) + dp(7) * 2 + dp(3))
        status.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, status.textSize * word)
        timerChip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, timerChip.textSize * CapsuleGeo.timeScale(word))
        statusRow.addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ -> v.translationX = minOf((r - l - pillW) / 2f, (pillW + 2 * (room - pillW) - (r - l)) / 2f).coerceAtLeast(0f) }
        stack.addView(statusRow, lp(WRAP, dp(21)))
        // outlined speed pill: speeds on one line, TOTAL under them
        val speedPill = LinearLayout(this)
        speedPill.orientation = LinearLayout.VERTICAL
        speedPill.gravity = Gravity.CENTER
        speedPill.background = box(0x1A000000.toInt(), dp(22).toFloat(), 0x80FFFFFF.toInt(), dp(1))
        speedPill.setPadding(dp(10), dp(3), dp(10), dp(3))
        val speedRow = LinearLayout(this)
        speedRow.orientation = LinearLayout.HORIZONTAL
        speedRow.gravity = Gravity.CENTER
        pillDown = label("↓ 0.0 KB/s", 10f, 0xFF5EEAD4.toInt(), true)
        pillDown.maxLines = 1
        speedRow.addView(pillDown)
        val line = label("  |  ", 10f, 0x99FFFFFF.toInt()); speedRow.addView(line)
        pillUp = label("↑ 0.0 KB/s", 10f, 0xFF5EEAD4.toInt(), true)
        pillUp.maxLines = 1
        speedRow.addView(pillUp)
        val full = android.text.TextPaint(pillDown.paint); val fits = pillW - dp(22)
        fitSpeeds = {
            val need = full.measureText(pillDown.text.toString() + line.text + pillUp.text); val px = Math.round(full.textSize * minOf(1f, fits / need) * 4) / 4f - (if (need > fits) 0.25f else 0f)
            if (px != pillUp.textSize) for (x in listOf(pillDown, line, pillUp)) x.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
        }
        speedPill.addView(speedRow)
        pillTotal = label("TOTAL  0.0 MB", 10f, 0xFFFDE68A.toInt(), true)
        pillTotal.gravity = Gravity.CENTER
        pillTotal.maxLines = 1
        val fullTotal = android.text.TextPaint(pillTotal.paint)
        fitTotal = {   // big letters or a narrow phone: smaller, never cut
            val need = fullTotal.measureText(pillTotal.text.toString()); val px = Math.round(fullTotal.textSize * minOf(1f, fits / need) * 4) / 4f - (if (need > fits) 0.25f else 0f)
            if (px != pillTotal.textSize) pillTotal.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
        }
        speedPill.addView(pillTotal)
        stack.addView(speedPill, lp(pillW, WRAP))
        // config chip: status dot + protocol badge + name (no arrow, no switcher)
        val cfgChip = LinearLayout(this)
        cfgChip.orientation = LinearLayout.HORIZONTAL
        cfgChip.gravity = Gravity.CENTER_VERTICAL
        cfgChip.background = box(0x26000000.toInt(), dp(14).toFloat(), 0x33FFFFFF, dp(1))
        cfgChip.setPadding(dp(8), dp(3), dp(8), dp(3))
        cfgDot = View(this)
        cfgDot.background = box(0xB3FFFFFF.toInt(), dp(4).toFloat())
        cfgChip.addView(cfgDot, lp(dp(8), dp(8)))
        cfgBadge = label("", 10f, C.onAccent, true)
        cfgBadge.maxLines = 1; cfgBadge.ellipsize = TextUtils.TruncateAt.END; cfgBadge.maxWidth = dp(CapsuleGeo.badgeMax(screenDp))
        cfgBadge.background = box(0x66000000.toInt(), dp(7).toFloat())
        cfgBadge.setPadding(dp(6), dp(2), dp(6), dp(2))
        cfgChip.addView(cfgBadge, lp(WRAP, WRAP).also { it.leftMargin = dp(6) })
        cfgName = label("", 12f, C.onAccent)
        cfgName.maxLines = 1; cfgName.ellipsize = TextUtils.TruncateAt.END; cfgName.maxWidth = dp(maxOf(56, CapsuleGeo.stackWidth(screenDp).toInt() - 78))
        cfgName.visibility = View.GONE   // the chip shows the protocol only
        cfgChip.addView(cfgName, lp(0, WRAP, 1f).also { it.leftMargin = dp(7) })
        // the ping, right after the protocol: the same number as on the card and in the log
        cfgPing = label("", 10.5f, 0xFF5EEAD4.toInt(), true)
        cfgPing.maxLines = 1; cfgPing.visibility = View.GONE
        cfgChip.addView(cfgPing, lp(WRAP, WRAP).also { it.leftMargin = dp(5) })
        // wider than the pills above it: it grows to the right, never over the power button
        cfgChip.addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ -> v.translationX = ((r - l - pillW) / 2f - dp(2)).coerceAtLeast(0f) }
        stack.addView(cfgChip, lp(WRAP, WRAP).also { it.topMargin = dp(4) })
        // pill column centred exactly on the capsule centre: status,
        // speed/TOTAL and config text sit in the middle, never to a side
        // The column itself is wider than the pills on both sides (only the chip uses that); it takes
        // no touches, so the power button under its edge works as before.
        val side = dp(CapsuleGeo.chipExtra(screenDp).toInt())
        pill.addView(stack, FrameLayout.LayoutParams(pillW + 2 * side, WRAP,
            Gravity.START or Gravity.CENTER_VERTICAL).also { it.leftMargin = dp(CapsuleGeo.stackLeft(screenDp).toInt()) - side })
        root.addView(pill, lp(MATCH, dp(CapsuleGeo.HEIGHT)).also { it.setMargins(dp(CapsuleGeo.EDGE), dp(2), dp(CapsuleGeo.EDGE), dp(CapsuleGeo.BOTTOM)) })
        drawSegments()
        pill.translationY = 14f; pill.animate().translationY(0f).setDuration(260).start()   // comes up a little, but is there from the first picture on: on a slow phone it was missing for a moment

        // 🎮 Game mode inside the capsule, right beside LOGS (mirrors the power button on the left)
        val gm = Ico(this, "game")
        gm.setOnClickListener { gameTap() }
        gm.setOnLongClickListener { gameInfo(); true }
        gameBtn = gm
        val gmSize = CapsuleGeo.gameSize(screenDp)
        pill.addView(gm, FrameLayout.LayoutParams(dp(gmSize), dp(gmSize), Gravity.END or Gravity.CENTER_VERTICAL)
            .also { it.rightMargin = dp(segW + 2) })
        drawGame()
        frameRef = frame
        // overlay pages stop above the bottom bar so Home always stays visible/tappable
        // Overlay bottom is flush with the capsule top (HEIGHT + BOTTOM):
        // the old +14 left a 2dp gap strip where config cards underneath
        // peeked through as a glitch line above the capsule (Ali).
        logsOverlay?.let { frame.addView(it, FrameLayout.LayoutParams(MATCH, MATCH).also { p -> p.bottomMargin = dp(CapsuleGeo.OVERLAY_BOTTOM) }) }

        // Settings changed while connected and not applied yet: the same Apply bar, above the capsule.
        applyBar = ApplyBar(this, frame, dp(CapsuleGeo.OVERLAY_BOTTOM))
        rootFrame = frame
        drawerView = buildDrawer(frame)
        frame.safeArea()
        setContentView(frame)
        Core.live = Store.flag(this, "live", false)
        drawLive()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
        if (savedInstanceState == null) handleIntent(intent)   // a recreate must not re-ask/re-import the launch link
    }

    private var pager: ViewPager2? = null
    /** Page id per RecyclerView view type (see the pager adapter). */
    private val pageTypeIds = mutableListOf<String>()
    private var pageGen = 0
    /** "generation|id": rebuilt pages get new types, so an old recycled page view is never reused. */
    private fun pageType(id: String): Int { val k = "$pageGen|$id"; val i = pageTypeIds.indexOf(k); if (i >= 0) return i; pageTypeIds.add(k); return pageTypeIds.size - 1 }
    /** Subscription id → name, for the small "📂 name" on the All page. */
    private var groupNames: Map<String, String> = mapOf()
    private var gameBtn: Ico? = null

    /** 🎮 Game mode on / off. Connected: reconnects with the new settings in a second. */
    private fun gameTap() {
        val on = !Core.game(this)
        Store.setFlag(this, "game", on)
        drawGame()
        refreshSelected()
        val n = selectedProfile?.node
        toast(if (!on) "Game mode off" else if (n != null && n.type in Node.DNS) "Game mode on · this SSH DNS config can not carry games: use WireGuard / Hysteria2" else "Game mode on: low ping")
        Core.log(if (on) "Game mode on" else "Game mode off")
        if (Core.state != Core.OFF) TunService.restart(this)
    }

    private fun gameInfo() {
        Dlg(this).setTitle("🎮 Game mode").setMessage(
            "Low ping first, for PUBG, Free Fire, COD…\n\n• SSH: a game packet does not wait behind a download or video (Fast engine)\n• Wi-Fi stays awake while you play\n• Mux off\n• Fragment off\n• UDP never blocked\n• Smaller packets (MTU 1400)\n• Live ping on the main screen\n\nBest: WireGuard, Hysteria2, UDP Custom. Good: VLESS, VMess, Trojan, Shadowsocks, SSH (the server needs UDPGW). SSH over DNS can not carry games.\n\nTurning it off brings back your own settings.")
            .setPositiveButton("OK", null).show()
    }

    private fun drawGame() {
        val b = gameBtn ?: return
        val on = Core.game(this)
        // inside the capsule: gold when on, soft white when off
        b.color = if (on) 0xFFFFE08A.toInt() else C.onAccent
        b.background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x40FFFFFF),
            box(if (on) 0xFF7A4C06.toInt() else 0x1FFFFFFF, dp(20).toFloat(), if (on) 0xFFFFE08A.toInt() else 0x59FFFFFF, dp(1)), null)
        b.contentDescription = if (on) "Game mode, on" else "Game mode"
    }
    private var liveBtn: Ico? = null

    /** ⚡ in the log header: continuous ping (every 2 s through the tunnel, written in the log) on / off. */
    private fun liveTap() {
        Core.live = !Core.live
        Store.setFlag(this, "live", Core.live)
        if (!Core.live) Core.livePing = -1
        Core.log(if (Core.live) "[ping] Continuous ping on" + (if (Core.state != Core.ON) " (starts when connected)" else "") else "[ping] Continuous ping off")
        drawLive()
    }

    private var lastLive: Boolean? = null
    private fun drawLive() {
        val b = liveBtn ?: return
        if (lastLive == Core.live) return   // drawState runs per log line; don't realloc the bg each time
        lastLive = Core.live
        b.color = if (Core.live) (if (C.light) C.onAccent else 0xFF2A1D00.toInt()) else C.amber
        b.background = box(if (Core.live) C.amber else C.soft(C.amber), dp(18).toFloat())
    }
    private var drawerView: FrameLayout? = null
    private val errs = HashMap<String, String>()
    private var flags = Flags(this) { listOf() }
    private val geoBusy = HashSet<String>()             // hosts with a lookup already running

    /** Hold the app icon: Connect / Stop, Switch config, Ping all (from the manifest) and Game mode. They carry
     *  this app's own token, so they work at once, and no other app can use them. */
    private fun holdShortcuts() {
        try {
            val sm = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
            fun one(id: String, t: String, icon: Int, i: Intent, rank: Int) = android.content.pm.ShortcutInfo.Builder(this, id)
                .setShortLabel(t).setLongLabel(t).setIcon(android.graphics.drawable.Icon.createWithResource(this, icon)).setRank(rank)
                .setIntent(i.putExtra("rx_token", Store.internalToken(this)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).build()
            sm.dynamicShortcuts = listOf(
                one("quick_connect", "Connect / Stop", R.drawable.ic_sc_connect, Intent(this, ToggleActivity::class.java).setAction(TOGGLE), 0),
                one("quick_switch", "Switch config", R.drawable.ic_sc_switch, Intent(this, SwitchActivity::class.java).setAction(Intent.ACTION_VIEW), 1),
                one("quick_game", "Game mode", R.drawable.ic_sc_game, Intent(this, MainActivity::class.java).setAction(GAME), 2))
        } catch (e: Exception) { }
    }

    /** Logo hold / drawer item: pin Rex Toggle on the home screen.
     *  Uses the EXISTING manifest shortcut (a fresh ShortcutInfo with the same
     *  id is silently refused by some launchers) and a result callback, so we
     *  only claim success when the launcher actually pinned it. */
    private fun pinRexToggle() {
        try {
            val sm = getSystemService(android.content.pm.ShortcutManager::class.java)
            if (sm != null && sm.isRequestPinShortcutSupported) {
                val pinned = sm.getShortcuts(android.content.pm.ShortcutManager.FLAG_MATCH_PINNED)
                if (pinned.any { it.id == "toggle" || it.id == "rex_toggle_pin" }) { toast("Rex Toggle is already on your home screen"); return }
                val existing = sm.getShortcuts(
                    android.content.pm.ShortcutManager.FLAG_MATCH_MANIFEST or
                    android.content.pm.ShortcutManager.FLAG_MATCH_DYNAMIC).firstOrNull { it.id == "toggle" }
                val info = existing ?: android.content.pm.ShortcutInfo.Builder(this, "rex_toggle_pin")
                    .setShortLabel("Rex Toggle")
                    .setLongLabel("Rex Toggle")
                    .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_toggle_off))
                    .setIntent(Intent(this, ToggleActivity::class.java).setAction(TOGGLE)
                        .putExtra("rx_token", Store.internalToken(this))
                        .addCategory(Intent.CATEGORY_DEFAULT))
                    .build()
                val cb = android.app.PendingIntent.getBroadcast(this, 77,
                    Intent(this, ShortcutPinReceiver::class.java).setAction("com.rex.vpn.PINNED"),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
                if (sm.requestPinShortcut(info, cb.intentSender)) {
                    toast("Rex Toggle: tap Add on the launcher prompt"); return
                }
            }
        } catch (e: Exception) { }
        Dlg(this).setTitle("Add Rex Toggle")
            .setMessage("Your launcher did not accept the add request.\n\nAdd the Rex Toggle widget instead:\n1. Hold an empty spot on the home screen\n2. Tap Widgets\n3. Choose ReX VPN \u2192 Rex Toggle")
            .setPositiveButton("OK", null).show()
    }

    private fun ico(kind: String, go: () -> Unit): View {
        val v = Ico(this, kind)
        v.background = press(0x00000000, dp(20).toFloat())
        v.setOnClickListener { go() }
        v.layoutParams = lp(dp(44), dp(44))
        return v
    }

    /** A menu row: icon on its soft square + text (used by the ⋮ menu and the side menu). */
    private fun menuRow(kind: String, t: String, sub: String = "", tint: Int = C.accent, go: () -> Unit): View {
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPaddingRelative(dp(8), dp(6), dp(10), dp(6))
        r.background = press(0x00000000, dp(13).toFloat())
        r.layoutDirection = side()
        r.addView(iconBox(kind, tint, 31))
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPaddingRelative(dp(12), 0, 0, 0)
        c.addView(label(t, 14.5f, if (tint == C.red && sub.isEmpty()) C.red else C.text))
        if (sub.isNotEmpty()) c.addView(label(sub, 11f, C.muted).also { it.maxLines = 1; it.ellipsize = TextUtils.TruncateAt.END })
        r.addView(c, lp(0, WRAP, 1f))
        r.setOnClickListener { go() }
        return r
    }

    /** ⋮ menu (top right): rounded card with icons. */
    private fun moreMenu(anchor: View) {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = glass(C.sheet, dp(20).toFloat(), C.line, 1)
        col.elevation = dp(12).toFloat()
        col.setPadding(dp(6), dp(6), dp(6), dp(6))
        val pw = android.widget.PopupWindow(col, dp(232), WRAP, true)
        fun add(k: String, t: String, tint: Int = C.accent, go: () -> Unit) = col.addView(menuRow(k, t, "", tint) { pw.dismiss(); go() }, lp(MATCH, WRAP))
        val g = Store.groups(this).firstOrNull { it.id == Store.tab && it.id in subIds }
        if (testing.size > 1) add("close", "Stop ping", C.red) { stopPing() } else add("bolt", "Ping all", C.green) { pingAll() }
        add("sort", "Sort by ping") { sortByPing() }
        if (g != null) add("refresh", "Update subscription", C.green) { update(g) }
        add("link", "Add subscription") { addSub() }
        add("add", "New tab", C.gold) { newTab() }
        add("log", "Import from file", C.blue) { openFile.launch(arrayOf("*/*")) }
        add("share", "Export this tab to file", C.blue) {
            val lines = list.filter { it.node?.locked != true && !Lock.isLockedLink(it.link) }.mapNotNull { it.node?.toLink() ?: it.link }   // locked configs are never exported (by node or by raw link)
            if (lines.isEmpty()) toast("Nothing to export here") else saveText(Store.groups(this).firstOrNull { it.id == Store.tab }?.name ?: "configs", lines.joinToString("\n"))
        }
        add("trash", "Delete configs that failed", C.red) { deleteFailed() }
        pw.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        pw.elevation = dp(12).toFloat()
        pw.animationStyle = android.R.style.Animation_Dialog
        pw.showAsDropDown(anchor, -dp(188), -dp(4))
    }

    /** Settings → "All configs in Default". */
    private fun allInDefault() = Store.flag(this, "all_tab", false)

    private fun sortByPing() {
        val all = Store.profiles(this)
        if (Store.tab == "default" && allInDefault()) {   // Default shows everything: sort everything
            val subs = all.count { it.group in subIds }
            val go = { Store.editProfiles(this) { l -> l.sortBy { if (it.ping > 0) it.ping else Int.MAX_VALUE } }; reload() }
            if (subs == 0) go() else Dlg(this).setTitle("Sort all configs?")
                .setMessage("Default shows every config right now, so this also sorts $subs config(s) from your subscriptions.")
                .setPositiveButton("Sort all") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
            return
        }
        Store.editProfiles(this) { l ->
            val mine = l.filter { it.group == Store.tab }.sortedBy { if (it.ping > 0) it.ping else Int.MAX_VALUE }
            val rest = l.filter { it.group != Store.tab }
            l.clear(); l.addAll(rest + mine)
        }
        reload()
    }

    /** The VPN runs (or starts) this config right now. */
    private fun inUse(id: String) = Core.state != Core.OFF && Core.runningId.ifEmpty { selectedId ?: "" } == id

    private fun deleteFailed() {
        val failed = list.filter { (it.ping == 0 || errs.containsKey(it.id)) && errs[it.id] != Core.UDP_SILENT }   // no ping reply over UDP says nothing about the config
        val bad = failed.filter { !inUse(it.id) }   // never the one the VPN is using
        if (bad.isEmpty()) { toast(if (failed.isEmpty()) "Run Ping all first" else "Only the connected config failed, it stays"); return }
        val subs = bad.count { it.group in subIds }
        val names = bad.take(8).joinToString("\n") { "• " + (it.node?.name?.ifEmpty { null } ?: "Config") } + if (bad.size > 8) "\n…" else ""
        Dlg(this).setMessage("Delete " + bad.size + " config(s) that failed the ping test?" + "\n\n" + names +
            if (subs > 0) "\n\n$subs of them are from subscriptions. They stay deleted when the subscription refreshes." else "")
            .setPositiveButton("Delete") { _, _ ->
            Store.deleteProfiles(this, bad.map { it.id }.toSet()); reload()
        }.setNegativeButton("Cancel", null).show()
    }

    /** Side menu from the left: header card (status + selected config), then rows with icons. */
    private var drawerHead: LinearLayout? = null
    private fun buildDrawer(frame: FrameLayout): FrameLayout {
        val over = FrameLayout(this)
        over.setBackgroundColor(0x80000000.toInt())
        over.visibility = View.GONE
        over.setOnClickListener { drawer(false) }
        val panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        val pbg = android.graphics.drawable.GradientDrawable().also { it.setColor(C.sheet); val r = dp(22).toFloat(); it.cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f) }
        panel.background = pbg
        panel.isClickable = true
        panel.elevation = dp(16).toFloat()
        panel.setPadding(dp(10), dp(30), dp(10), dp(12))
        val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }

        // header
        val head = LinearLayout(this)
        head.orientation = LinearLayout.VERTICAL
        head.background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF6456EE.toInt(), 0xFF7434E4.toInt())).also { it.cornerRadius = dp(17).toFloat() }
        head.setPadding(dp(13), dp(13), dp(13), dp(13))
        val hr = LinearLayout(this)
        hr.gravity = Gravity.CENTER_VERTICAL
        val logo = ImageView(this)
        logo.setImageResource(R.drawable.logo)   // rounded-square vector; no extra chip/padding (that made square corners stick out)
        logo.scaleType = ImageView.ScaleType.FIT_CENTER
        logo.contentDescription = "ReX VPN"
        // Hold the logo: pin the Rex Toggle shortcut to the home screen.
        logo.setOnLongClickListener { pinRexToggle(); true }
        hr.addView(logo, lp(dp(40), dp(40)))
        val tc = LinearLayout(this)
        tc.orientation = LinearLayout.VERTICAL
        tc.setPadding(dp(12), 0, 0, 0)
        tc.addView(label("ReX VPN", 19f, C.onAccent, true))
        tc.addView(label("v$v", 12f, 0xCCFFFFFF.toInt()))
        hr.addView(tc, lp(0, WRAP, 1f))
        head.addView(hr)
        val st = LinearLayout(this)
        st.orientation = LinearLayout.VERTICAL
        st.background = box(0x521E0A5A, dp(11).toFloat())
        st.setPadding(dp(11), dp(8), dp(11), dp(8))
        st.layoutDirection = side()
        head.addView(st, lp(MATCH, WRAP).also { it.topMargin = dp(11) })
        drawerHead = st
        panel.addView(head, lp(MATCH, WRAP))

        val items = LinearLayout(this)
        items.orientation = LinearLayout.VERTICAL
        items.setPadding(0, dp(2), 0, 0)
        items.layoutDirection = side()
        fun item(k: String, t: String, sub: String = "", tint: Int = C.accent, go: () -> Unit) = items.addView(menuRow(k, t, sub, tint) { drawer(false); go() }, lp(MATCH, WRAP))
        fun sec(t: String) = items.addView(label(t, 11f, C.muted, true).also { it.setPaddingRelative(dp(8), dp(9), 0, dp(2)) })
        sec("Configs")
        item("link", "Subscriptions", "Update, share, edit, delete") { showSubs() }
        val er = menuRow("bolt", "SSH engine", engineText(), C.green) { setEngine(if (engine() == "Fast") "Classic" else "Fast") } as LinearLayout
        engineSub = (er.getChildAt(1) as ViewGroup).getChildAt(1) as TextView
        engineButton = twoWay("Fast", "Classic", engine()) { setEngine(it) }.also { b ->
            val col = er.getChildAt(1) as LinearLayout; val t = col.getChildAt(0) as TextView; b.measure(0, 0)
            // long words (Russian, big letters): the button goes under the title, in place of the small line
            if (t.paint.measureText(t.text.toString()) + b.measuredWidth > dp(DRAWER_DP - 74)) { engineSub?.visibility = View.GONE; col.addView(b, lp(WRAP, WRAP).also { it.topMargin = dp(5) }) } else er.addView(b, lp(WRAP, WRAP))
        }
        items.addView(er, lp(MATCH, WRAP))
        sec("Tools")
        item("pulse", "Network test", "Host, DNS, port, ping, SNI", C.accent) { startActivity(Intent(this, NetTestActivity::class.java)) }
        item("edit", "Payload generator", "SSH, V2Ray, OpenVPN, CDN", C.gold) { startActivity(Intent(this, PayloadActivity::class.java)) }
        item("help", Words.t(GuideActivity.TITLE), "V2Ray, SSH, OpenVPN, CDN", C.gold) { startActivity(Intent(this, GuideActivity::class.java)) }
        item("globe", "IP + DNS leak test", "IP, country, ISP and DNS", C.green) { myIp() }
        item("tile", "Add quick toggle", "Connect from the quick panel") { QuickTile.askAdd(this) { toast(it) } }
        item("tile", "Add Rex Toggle", "Shortcut on the home screen", C.green) { pinRexToggle() }
        item("log", "Logs", "What the VPN is doing", C.blue) { showLogs(true) }
        item("usage", "Usage", "Day, week and month", C.gold) { startActivity(Intent(this, UsageActivity::class.java)) }
        item("id", "My device ID", "For configs locked to this phone", C.blue) { showDeviceId() }
        sec("App")
        item(if (C.light) "moon" else "sun", if (C.light) "Dark theme" else "Light theme", if (C.light) "Pure black background" else "White background") { Store.setFlag(this, "light", !C.light); recreate() }
        item("shield", "Rules", "Block ads, choose sites", C.red) { startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", "rules")) }
        item("apps", "App filter", "Which apps use the VPN", C.blue) { startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", "apps")) }
        item("gear", "Settings", "Connection, network, look") { startActivity(Intent(this, SettingsActivity::class.java)) }
        item("share", "Support group", "Help and bug reports on Telegram", C.blue) { try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(SUPPORT))) } catch (e: Exception) { copyText(SUPPORT) } }
        item("info", "About", "Version and updates", C.gold) {
            Dlg(this).setTitle("ReX VPN $v")
                .setMessage("A simple VPN client for your own servers (any V2Ray panel).\nOpen source: github.com/chaliraza777/ReXVPN")
                .setPositiveButton("OK", null).show()
        }
        val sv = android.widget.ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(items)
        panel.addView(sv, lp(MATCH, 0, 1f))
        over.addView(panel, FrameLayout.LayoutParams(dp(DRAWER_DP), MATCH, Gravity.START))
        frame.addView(over, FrameLayout.LayoutParams(MATCH, MATCH))
        return over
    }

    private fun drawHead() {
        val st = drawerHead ?: return
        st.removeAllViews()
        val n = selectedProfile?.node
        val (t, col) = when (Core.state) { Core.ON -> (if (Core.noReply) "● No internet through this config" else if (Core.partly) "● Connected · only some addresses" else "● Connected") to 0xFF7CF5BE.toInt(); Core.CONNECTING -> "● Connecting…" to 0xFFFFD98A.toInt(); Core.BLOCKED -> "🛡 Blocked · kill switch" to 0xFFF0B44C.toInt(); else -> "○ Not connected" to C.onAccent }
        st.addView(label(t, 13f, col, true))
        st.addView(label(n?.name?.ifEmpty { "No name" } ?: "No config selected", 13.5f, C.onAccent, true).also { it.maxLines = 1; it.ellipsize = TextUtils.TruncateAt.END })
        if (n != null) st.addView(label(n.label + (if (Core.state == Core.ON) "  ·  " + Store.size(Core.sessRx + Core.sessTx) else ""), 11f, 0xCCFFFFFF.toInt()))
    }

    private fun drawer(open: Boolean) {
        val o = drawerView ?: return
        val panel = o.getChildAt(0)
        if (open) {
            drawHead(); showEngine()
            o.visibility = View.VISIBLE
            panel.translationX = -dp(DRAWER_DP).toFloat()
            panel.animate().translationX(0f).setDuration(180).start()
            o.alpha = 0f; o.animate().alpha(1f).setDuration(180).start()
        } else {
            panel.animate().translationX(-dp(DRAWER_DP).toFloat()).setDuration(160).start()
            o.animate().alpha(0f).setDuration(160).withEndAction { o.visibility = View.GONE }.start()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawerView?.visibility == View.VISIBLE) { drawer(false); return }
        if (subsScreen != null) { closeSubs(); return }
        if (logsVisible) { showLogs(false); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }
    private var applyBar: ApplyBar? = null
    private var seenPing: Pair<String, Int>? = null
    /** Subscription saves seen by this screen (an automatic update in the background reloads the lists). */
    private var seenSubs = Core.subsVersion
    private var storageTold = false
    private var seenSess = -1
    private fun sessKey() = Core.sessNo * 2 + (if (Core.state == Core.OFF) 0 else 1)
    /** This session's data that is already inside the configs' saved figures: session number, down, up. */
    private var savedPart = Triple(-1, 0L, 0L)
    private var lockedDlg: AlertDialog? = null
    /** The phone's secure storage failed: say it on the screen, not only in the log. */
    private fun storageWarn() {
        if (isFinishing) return
        val lost = Store.lostNote(this)
        if (!Store.unreadable) lockedDlg?.let { try { it.dismiss() } catch (e: Exception) { }; lockedDlg = null; if (!lost) toast("Your configs are back") }
        if (lost) Dlg(this).setTitle("Saved configs could not be opened")
            .setMessage("The phone lost the key that locks your configs, so the old list can not be opened any more.\n\nPaste your subscription link again to get them back.")
            .setPositiveButton("OK", null).show()
        if (Store.unreadable) {
            if (Store.unreadableLong && lockedDlg == null) lockedDlg = Dlg(this).setTitle("Your configs are safe")
                .setMessage("The phone's secure storage does not open them right now. ReX VPN keeps trying, and they come back by themselves.\n\nIf it takes long, restart the phone.")
                .setPositiveButton("OK", null)
                .setNeutralButton("Start with an empty list") { _, _ ->
                    Dlg(this).setTitle("Start with an empty list?").setMessage("The saved configs and subscriptions can not be opened after this. Try restarting the phone first.")
                        .setPositiveButton("Start empty") { _, _ -> lockedDlg = null; Store.startFresh(applicationContext) }.setNegativeButton("Cancel", null).show()
                }.show()
            return
        }
        if (!Store.storageBroken) { storageTold = false; return }
        if (storageTold || isFinishing) return
        storageTold = true
        Dlg(this).setTitle("Changes are not saved yet")
            .setMessage("The phone's secure storage is not working right now. Your changes are kept only while ReX VPN stays open, and are saved by themselves as soon as it works again.\n\nKeep the app open, or restart the phone if this message comes back.")
            .setPositiveButton("OK", null).show()
    }
    private val onCore: () -> Unit = {
        applyBar?.sync()
        storageWarn()
        if (Core.subsVersion != seenSubs) { seenSubs = Core.subsVersion; reload() }
        else if (sessKey() != seenSess) reload()   // connected / disconnected: the saved usage figures are new
        // the log's "Ping … ms" of the connected config: the same number on its card
        Core.tunnelPingNews?.let { pn -> if (pn !== seenPing) { seenPing = pn
            var hit = false
            groupLists.values.forEach { l -> l.forEach { if (it.id == pn.first && it.ping != -2) { it.ping = pn.second; hit = true } } }
            selectedProfile?.takeIf { it.id == pn.first }?.ping = pn.second
            errs.remove(pn.first)
            if (hit) notifyLists()
            drawChipPing() } }
        drawState()
        // Coalesce log redraws: only while logs are on screen, at most every ~100 ms.
        // Hidden logs cost nothing; the snapshot refreshes when the overlay opens.
        if (logsVisible) {
            val now = android.os.SystemClock.uptimeMillis()
            if (!logPending) { logPending = true; ui.postDelayed(logFlush, (lastLogNotify + 100 - now).coerceIn(0, 100)) }
        }
    }

    override fun onResume() {
        super.onResume(); Core.listen(onCore); applyBar?.sync(); SubSync.autoAll(this, now0 = true); seenSubs = Core.subsVersion; reload(); drawState(true); ui.post(tick); drawGame(); storageWarn(); autoUsage(); autoAdList()
    }

    /** Block ads is ON by default: fetch the ad list (~2 MB) once in the background, then apply it. */
    private fun autoAdList() {
        if (!Store.flag(this, "r_ads", true) || Core.hasGeo(this)) return
        val now = System.currentTimeMillis()
        if (now - (Store.str(this, "geo_try", "0").toLongOrNull() ?: 0) < 6 * 3600_000L) return   // one try per 6 h
        Store.setStr(this, "geo_try", now.toString())
        val c = applicationContext
        Thread {
            val err = Core.downloadGeo(c)
            if (err == null) { Core.log("Ad list ready: ads are blocked"); if (Core.state == Core.ON) TunService.restart(c) }
        }.start()
    }

    /** Data used / limit / days left from the panel, refreshed quietly (configs are not touched). */
    private fun autoUsage() {
        val now = System.currentTimeMillis()
        val due = Store.groups(this).filter { it.id != "default" && it.url.isNotEmpty() && it.auto && SubSync.autoOn(this) && now - (Store.str(this, "usage_at_" + it.id, "0").toLongOrNull() ?: 0) > 30 * 60_000L }
        if (due.isEmpty()) return
        due.forEach { Store.setStr(this, "usage_at_" + it.id, now.toString()) }
        bg {
            for (g in due) {   // quietly, one at a time
                val info = try { Core.fetchSub(g.url, g.pin); Core.subInfo }
                    catch (e: Core.CertConfirm) { runOnUiThread { if (!isFinishing) toast("Panel certificate changed for " + g.name + " — refresh the subscription to confirm it") }; null }
                    catch (e: Throwable) { null } ?: continue
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    drawSubCard(Store.editGroups(this) { gs -> gs.firstOrNull { it.id == g.id && it.url == g.url }
                        ?.also { x -> x.up = info[0]; x.down = info[1]; x.total = info[2]; x.expire = info[3] } })
                }
            }
        }
    }
    override fun onPause() {
        super.onPause(); Core.unlisten(onCore); ui.removeCallbacks(tick); ui.removeCallbacks(logFlush); logPending = false; if (listsPosted) { ui.removeCallbacks(listsDraw); listsPosted = false }
    }
    override fun onDestroy() {
        // app cleared/closed while disconnected: logs go with it (never while connected)
        if (isFinishing && Core.shouldClearLogsOnTaskRemoved(Core.state)) Core.clearLogs()
        ui.removeCallbacksAndMessages(null)
        super.onDestroy(); pool.shutdownNow(); pings.shutdownNow()
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    /**
     * Links shared to the app (or opened from a browser).
     * CONNECT / TOGGLE / PING are only obeyed with this app's own token (widget, tile);
     * from anywhere else (another app, a launcher shortcut) the user confirms first.
     * Imported configs from outside always need confirmation before they are added.
     */
    private fun handleIntent(i: Intent?) {
        val stream = if (i?.action == Intent.ACTION_SEND) @Suppress("DEPRECATION") (i.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)) else null
        if (stream != null) { confirmFile(stream); return }
        if (i?.action == Intent.ACTION_VIEW && (i.data?.scheme == "content" || i.data?.scheme == "file")) { i.data?.let { confirmFile(it) }; return }
        when (i?.action) {
            CONNECT, TOGGLE, PING, GAME -> {
                val act = i.action
                val run = {
                    when (act) {
                        CONNECT -> if (Core.state == Core.OFF) toggle()
                        TOGGLE -> toggle()
                        GAME -> gameTap()
                        else -> ui.postDelayed({ pingAll() }, 300)
                    }
                }
                if (i.getStringExtra("rx_token") == Store.internalToken(this)) run()
                else Dlg(this).setTitle("ReX VPN")
                    .setMessage(if (act == PING) "Ping all configs?" else if (act == GAME) "Turn Game mode on or off?" else if (Core.state == Core.OFF) "Connect the VPN?" else "Disconnect the VPN?")
                    .setPositiveButton("Yes") { _, _ -> run() }.setNegativeButton("No", null).show()
                return
            }
        }
        val t = i?.getStringExtra(Intent.EXTRA_TEXT) ?: i?.dataString ?: return
        if (t.contains("://")) confirmImport(t)
    }

    /** A config arriving from another app / a link: show what it is and ask before adding it. */
    private fun confirmImport(t: String) {
        val s = t.trim()
        if (s.startsWith("https://") || (s.startsWith("http://") && Node.parse(s) == null)) { addSub(s); return }
        val nodes = Node.parseMany(s)
        if (nodes.isEmpty()) { toast("No config found in that link"); return }
        val what = nodes.take(5).joinToString("\n") { "• " + it.name.ifEmpty { "(no name)" } + " " + it.label + if (it.locked) "" else " · " + it.addr + ":" + it.port } +
            (if (nodes.size > 5) "\n• …and " + (nodes.size - 5) + " more" else "")
        Dlg(this).setTitle("Add " + nodes.size + " config(s)?")
            .setMessage(what + "\n\nOnly add configs from a server you own or trust: your traffic will go through it.")
            .setPositiveButton("Add") { _, _ -> importText(s) }.setNegativeButton("Cancel", null).show()
    }

    /** The text of a config file, or null after saying why. A file that is too big is refused, never cut. */
    private fun readFile(u: android.net.Uri): String? {
        val b = try { contentResolver.openInputStream(u)?.use { readCapped(it, 8_000_001) } } catch (e: Exception) { null }
        if (b != null && b.size > 8_000_000) { toast("The file is too big (more than 8 MB)"); return null }
        val t = b?.let { String(it, Charsets.UTF_8) }
        if (t.isNullOrBlank()) { toast("Could not read the file"); return null }
        return t
    }

    /** Read at most [max] bytes (a huge shared file must not OOM the app). */
    private fun readCapped(i: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536)
        while (out.size() < max) { val k = i.read(buf, 0, minOf(buf.size, max - out.size())); if (k < 0) break; out.write(buf, 0, k) }
        return out.toByteArray()
    }

    private fun confirmFile(u: android.net.Uri) {
        val t = readFile(u) ?: return
        confirmImport(t)
    }

    private fun icon(t: String, go: () -> Unit): TextView {
        val v = label(t, 18f, C.accent)
        v.gravity = Gravity.CENTER
        v.background = press(0x00000000, dp(20).toFloat())
        v.setOnClickListener { go() }
        v.layoutParams = lp(dp(40), dp(40))
        return v
    }

    private fun drawDots(p: Int) {
        // fixed-size dots, scaled not resized: changing layout width mid-swipe caused a visible jump
        dots.forEachIndexed { i, v ->
            v.background = box(C.fill, dp(3).toFloat())
            v.animate().scaleX(if (i == p) 3f else 1f).alpha(if (i == p) 1f else 0.45f).setDuration(180).start()
        }
    }

    /** Auto update check on launch (throttled 6 h): a newer version pops up in-app.
     *  "Later" snoozes 24 h, "Skip" hides that version; never pops while connecting. */
    private fun maybeCheckUpdate() {
        val now = System.currentTimeMillis()
        val last = Store.str(this, "upchk", "0").toLongOrNull() ?: 0
        if (!Update.checkDue(last, now)) return
        Update.check(this) { info ->
            if (info != null) Store.setStr(this, "upchk", now.toString())   // stamp only on success: offline must not suppress checks
            if (isFinishing || info == null) return@check
            val snooze = Store.str(this, "upsnooze", "0").toLongOrNull() ?: 0
            if (!Update.shouldPopup(info.newer, info.latest, Store.str(this, "upskip", ""), snooze, System.currentTimeMillis())) return@check
            fun show() {
                if (isFinishing) return
                if (Core.state == Core.CONNECTING) { ui.postDelayed({ show() }, 20_000); return }   // don't interrupt a connection attempt
                updatePopup(info,
                    onLater = { Store.setStr(this, "upsnooze", (System.currentTimeMillis() + Update.SNOOZE_MS).toString()) },
                    onSkip = { Store.setStr(this, "upskip", info.latest) })
            }
            show()
        }
    }

    // ---- list ----
    /** Build one subscription page: usage card + pull-refresh config list + empty text. */
    private fun buildPage(g: Group): Page {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        col.addView(card, lp(MATCH, WRAP).also { it.setMargins(dp(14), 0, dp(14), dp(6)) })
        val ad = CfgAd(g.id)
        val lv = ListView(this)
        lv.adapter = ad
        lv.divider = null
        lv.dividerHeight = 0
        lv.setPadding(dp(12), 0, dp(12), dp(16))
        lv.clipToPadding = false
        lv.setSelector(android.R.color.transparent)
        lv.isVerticalScrollBarEnabled = false   // no thick line at the right edge
        lv.overScrollMode = View.OVER_SCROLL_NEVER
        lv.isNestedScrollingEnabled = false   // the pager owns horizontal swipes
        val empty = label("", 14f, C.muted)
        empty.gravity = Gravity.CENTER
        empty.setPadding(dp(30), dp(60), dp(30), 0)
        val frame = FrameLayout(this)
        val swipe = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this)
        swipe.setColorSchemeColors(C.accent)
        swipe.setProgressBackgroundColorSchemeColor(C.card)
        swipe.addView(lv)
        swipe.setOnRefreshListener {
            val grp = Store.groups(this).firstOrNull { it.id == g.id && it.url.isNotEmpty() }
            if (grp != null) update(grp) else { pingAll(); swipe.isRefreshing = false }
        }
        frame.addView(swipe, FrameLayout.LayoutParams(MATCH, MATCH))
        frame.addView(empty, FrameLayout.LayoutParams(MATCH, WRAP))
        col.addView(frame, lp(MATCH, 0, 1f))
        return Page(g.id, col, ad, empty, swipe, card, lv)
    }


    /** Read the selection once and cache it (Store.selected decrypts all profiles). */
    private fun refreshSelected() {
        val sel = Store.selected(this)
        selectedProfile = sel; selectedId = sel?.id
    }

    /** Switch subscription tab/page without a reload: chips, dots and list var only. */
    private fun selectTab(id: String, animate: Boolean = true) {
        Store.tab = id; Store.setStr(this, "tab", id)
        list = groupLists[id] ?: listOf()
        restyleTabs()
        val at = pageGroups.indexOfFirst { it.id == id }
        if (at >= 0 && pager?.currentItem != at) pager?.setCurrentItem(at, animate)
        if (at >= 0) drawDots(at)
    }

    /** Home segment (normal tap): close overlays, back to the Default page. */
    private fun homeTap() {
        if (logsVisible) showLogs(false)
        // Ali: HOME goes to the tab of the config that is running (or chosen), not always Default
        val g = selectedProfile?.group.takeIf { !allInDefault() }   // Default lists everything: stay there
        selectTab(if (g != null && pageGroups.any { it.id == g }) g else "default", true)
        drawSegments()
    }

    /** Logs overlay page in/out (slide + fade); capsule stays visible below it. */
    private fun showLogs(show: Boolean) {
        val o = logsOverlay ?: return
        if (show) {
            logsVisible = true
            logAd.refresh()   // one snapshot on open; live updates are coalesced in onCore
            logEmptyView?.visibility = if (logAd.count == 0) View.VISIBLE else View.GONE
            o.visibility = View.VISIBLE
            o.alpha = 0f; o.translationY = dp(28).toFloat()
            o.animate().alpha(1f).translationY(0f).setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        } else if (logsVisible || o.visibility == View.VISIBLE) {
            logsVisible = false
            o.animate().alpha(0f).translationY(dp(28).toFloat()).setDuration(180)
                .withEndAction { if (!logsVisible) o.visibility = View.GONE }.start()
        }
        drawSegments()
    }

    /** Capsule segments: transparent glass icons, active one simply bright
     *  white (no box/chip behind it), inactive slightly faded. */
    private fun drawSegments() {
        fun style(seg: LinearLayout?, active: Boolean) {
            seg ?: return
            val col = if (active) C.onAccent else 0xB3FFFFFF.toInt()
            (if (seg === homeSeg) homeIcon else logsIcon)?.color = col
            (seg.getChildAt(1) as? TextView)?.setTextColor(col)
            seg.background = capRipple()   // soft white ripple, clipped to the capsule
        }
        style(homeSeg, !logsVisible)
        style(logsSeg, logsVisible)
    }

    /** Restyle cached tab chips for the current selection (no rebuild, no reload). */
    private fun restyleTabs() {
        for ((id, chip) in tabChips) {
            chipLook(chip, id == Store.tab)
        }
        // keep the selected chip on screen when swiping pages
        val chip = tabChips[Store.tab] ?: return
        val hs = tabsScroll ?: return
        hs.post {
            if (chip.left < hs.scrollX || chip.right > hs.scrollX + hs.width)
                hs.smoothScrollTo((chip.left - dp(12)).coerceAtLeast(0), 0)
        }
    }

    /** The tabs with a subscription behind them (not Default, not the user's own ones). */
    private var subIds = setOf<String>()

    private fun reload() {
        refreshSelected()
        lastListState = ""   // selection may have been renamed/edited elsewhere: let drawState redraw once
        val realGroups = Store.groups(this)
        groupNames = realGroups.associate { it.id to it.name }
        subIds = realGroups.filter { it.url.isNotEmpty() }.map { it.id }.toSet()
        // Settings → "All configs in Default": the Default tab also lists every subscription's configs
        val groups = realGroups
        val allIn = allInDefault()
        if (groups.none { it.id == Store.tab }) Store.tab = "default"
        Store.setStr(this, "tab", Store.tab)
        // Rebuild pager pages only when the group set changes (add/delete subscription),
        // never on ordinary reloads — rebuilding mid-swipe was the old splash.
        if (groups.map { it.id } != pageGroups.map { it.id }) {
            pageGroups = groups
            pageViews.clear()
            for (g in groups) pageViews[g.id] = buildPage(g)
            pageGen++   // pages were rebuilt: fresh view types, no stale recycled page
            (pager?.getChildAt(0) as? RecyclerView)?.recycledViewPool?.clear()
            pager?.adapter?.notifyDataSetChanged()
            // dots: one per subscription page, fixed size, scaled not resized
            dotsRow.removeAllViews()
            val ds = ArrayList<View>()
            for (i in groups.indices) {
                val d = View(this)
                d.background = box(C.fill, dp(3).toFloat())
                dotsRow.addView(d, lp(dp(6), dp(6)).also { if (i < groups.size - 1) it.marginEnd = dp(14) })
                ds.add(d)
            }
            dots = ds
            val at = groups.indexOfFirst { it.id == Store.tab }.coerceAtLeast(0)
            pager?.setCurrentItem(at, false)
            drawDots(at)
        } else {
            pageGroups = groups   // fresh usage figures, same pages
            // the group was changed outside this screen (Switch list): show its page, not only its marked tab
            val at = groups.indexOfFirst { it.id == Store.tab }
            if (at >= 0 && pager?.currentItem != at) { pager?.setCurrentItem(at, false); drawDots(at) }
        }
        // Tab chips: rebuild only when the group set/names change; selection just restyles.
        val chipKey = groups.joinToString("|") { it.id + ":" + it.name }
        if (chipKey != tabChipKey && !tabHeld) {
            tabChipKey = chipKey
            tabs.removeAllViews(); tabChips.clear()
            val add = Ico(this, "add"); add.color = C.onAccent
            add.background = press(C.fill, dp(11).toFloat())
            add.setOnClickListener { addSub() }
            tabs.addView(add, lp(dp(32), dp(32)).also { it.marginEnd = dp(8) })
            for (g in groups) {
                val c = chip(g.name, g.id == Store.tab)
                c.setOnClickListener { selectTab(g.id, true) }
                if (g.id != "default") movable(c, g)
                tabChips[g.id] = c
                tabs.addView(c, lp(WRAP, WRAP).also { it.marginEnd = dp(6) })
            }
        }
        restyleTabs()
        seenSess = sessKey()
        val all = Store.profiles(this)   // decrypted once here; rows/cards use the caches below
        flags = Flags(this) { all }
        savedPart = Triple(Core.sessNo, Core.histSavedRx, Core.histSavedTx)
        for (p in all) if (p.id in testing) p.ping = -2   // its test still runs
        groupLists.clear(); groupUsed.clear()
        for (g in groups) {
            val mine = if (g.id == "default" && allIn) all else all.filter { it.group == g.id }
            groupLists[g.id] = mine
            groupUsed[g.id] = mine.sumOf { it.used }
        }
        list = groupLists[Store.tab] ?: listOf()
        for (g in groups) {
            drawSubCard(g)
            val page = pageViews[g.id] ?: continue
            val mine = groupLists[g.id] ?: listOf()
            page.empty.text = if (mine.isEmpty()) (if (g.id == "default") "No configs yet.\n\nCopy a link (vless, vmess, trojan, ss, hysteria2, wireguard, rexssh, UDP Custom) or a WireGuard file and tap 📋,\nscan a QR (▦), or add a subscription with ＋." else if (g.own) "This tab is empty.\n\nCopy a config and tap 📋: what you paste while this tab is open stays here." else "This subscription is empty. Long press its tab to update it.") else ""
            page.empty.visibility = if (mine.isEmpty()) View.VISIBLE else View.GONE
        }
        notifyLists()
        subsList?.let { drawSubs(it) }
    }

    /** A round gradient background for the connect button, with a soft ring. background for the connect button, with a soft ring. */
    private fun fabBg(a: Int, b: Int): android.graphics.drawable.GradientDrawable {
        val g = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(a, b))
        g.shape = android.graphics.drawable.GradientDrawable.OVAL
        g.setStroke(dp(2), 0x33FFFFFF)
        return g
    }

    /** Press feedback inside the capsule: a soft white ripple from the touch point (clipped to the capsule). */
    private fun capRipple(): android.graphics.drawable.RippleDrawable =
        android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x40FFFFFF), null,
            android.graphics.drawable.ColorDrawable(-0x1))   // bounded to the segment, never projected outside

    /** Capsule background: purple not-connected, deep teal connected,
     *  blue connecting, dark red while the kill switch holds. */
    private fun barBg(state: Int): android.graphics.drawable.GradientDrawable {
        val colors = when (state) {
            Core.ON -> intArrayOf(0xFF11766B.toInt(), 0xFF0B5A51.toInt(), 0xFF06302F.toInt())
            NO_REPLY -> intArrayOf(0xFFB45309.toInt(), 0xFF8A3F08.toInt(), 0xFF4A2004.toInt())
            Core.CONNECTING -> intArrayOf(0xFF2563C9.toInt(), 0xFF1A4796.toInt(), 0xFF0D2656.toInt())
            Core.BLOCKED -> intArrayOf(0xFF991B1B.toInt(), 0xFF7F1D1D.toInt(), 0xFF450A0A.toInt())
            else -> intArrayOf(0xFF6A5AF0.toInt(), 0xFF5038C4.toInt(), 0xFF2D1B85.toInt())
        }
        val g = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR, colors)
        g.cornerRadius = dp(CapsuleGeo.HEIGHT / 2).toFloat()
        g.setStroke(dp(1), 0x55FFFFFF)
        return g
    }

    /** Soft glowing ring around the power button. */
    private fun ringBg(stroke: Int): android.graphics.drawable.GradientDrawable {
        val g = android.graphics.drawable.GradientDrawable()
        g.shape = android.graphics.drawable.GradientDrawable.OVAL
        g.setColor(0x14FFFFFF)
        g.setStroke(dp(1), stroke)
        return g
    }

    /** Short protocol badge for the config chip, e.g. TCP-TLS, SSH-TLS, VLESS-WS. */
    private fun protoBadge(n: Node?): String {
        n ?: return "—"
        if (n.locked) return "LOCKED"
        return when {
            n.type in setOf("vless", "vmess", "trojan", "ss") && (n.net == "tcp" || n.net == "raw") && n.sec == "tls" -> "TCP-TLS"
            n.type in setOf("vless", "vmess", "trojan", "ss") && (n.net == "tcp" || n.net == "raw") && n.sec == "reality" -> "TCP-REALITY"
            else -> n.label.trim('(', ')').replace(" + ", "-").replace(" · ", "-").replace(" ", "-").uppercase()
        }
    }

    /** Config chip in the capsule: dot + protocol badge + name, no arrow. */
    private fun drawCfgChip() {
        val n = selectedProfile?.node
        // narrow phones: "SLIPSTREAM" instead of a cut "SSH-SLIPS…"
        cfgBadge.text = protoBadge(n).let { if (resources.displayMetrics.widthPixels / resources.displayMetrics.density < 400 && n?.type in Node.DNS) it.removePrefix("SSH-") else it }
        cfgName.text = n?.name?.takeIf { it.isNotEmpty() } ?: if (n == null) "No config" else "No name"
        cfgDot.background = box(when (Core.state) {
            Core.ON -> 0xFF2DD4BF.toInt()
            Core.CONNECTING -> 0xFFFBBF24.toInt()
            Core.BLOCKED -> 0xFFF87171.toInt()
            else -> 0xB3FFFFFF.toInt()
        }, dp(4).toFloat())
    }

    /** One ping everywhere: the last one measured on this connection (log, card and here). */
    private fun drawChipPing() {
        val pn = Core.tunnelPingNews
        val ms = if (Core.state == Core.ON && pn != null && pn.first == Core.runningId) pn.second else 0
        val t = if (ms > 0) "$ms ms" else ""
        if (cfgPing.text.toString() != tr(t)) cfgPing.text = t
        val v = if (ms > 0) View.VISIBLE else View.GONE
        if (cfgPing.visibility != v) {
            cfgPing.visibility = v
            val w = CapsuleGeo.badgeMax((resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt())
            cfgBadge.maxWidth = dp(if (ms > 0) w else w + 40)   // no ping yet: the name may use its place
        }
    }

    private fun drawSpeeds(down: Long, up: Long, total: Long) {
        pillDown.text = "↓ " + speed(down.toDouble())
        pillUp.text = "↑ " + speed(up.toDouble())
        fitSpeeds()
        pillTotal.text = "TOTAL  " + size(total.toDouble()); fitTotal()
    }

    private var partTold = -1
    private fun drawState(force: Boolean = false) {
        // Runs on every core/log event: bail out cheaply when nothing visible changed
        // (no Store.selected decrypt, no row rebuild, no spinner restart per log line).
        val listKey = Core.state.toString() + "|" + Core.switching + "|" + Core.noReply + "|" + (selectedId ?: "")
        if (!force && listKey == lastListState) return
        lastListState = listKey
        notifyLists()
        // Capsule colour follows the state (purple / blue / deep teal / red);
        // the round power button glows inside its ring.
        fab.animate().cancel(); fab.scaleX = 1f; fab.scaleY = 1f
        pill.background = barBg(Core.state)
        fab.background = when (Core.state) {
            Core.ON -> if (Core.noReply) fabBg(0xFFF59E0B.toInt(), 0xFFB45309.toInt()) else fabBg(0xFF18B5A4.toInt(), 0xFF0F7D72.toInt())
            Core.CONNECTING -> fabBg(0xFF3B82F6.toInt(), 0xFF1D4ED8.toInt())
            Core.BLOCKED -> fabBg(0xFFEF4444.toInt(), 0xFFB91C1C.toInt())
            else -> fabBg(0xFF7F70F7.toInt(), 0xFF6A35E0.toInt())
        }
        fabRing.background = ringBg(when (Core.state) {
            Core.ON -> if (Core.noReply) 0xFFFCD34D.toInt() else 0xFF5EEAD4.toInt()
            Core.CONNECTING -> 0xFFA9D0FF.toInt()
            Core.BLOCKED -> 0xFFFCA5A5.toInt()
            else -> 0xFFCFC7FF.toInt()
        })
        val connecting = Core.state == Core.CONNECTING
        fabIcon.visibility = if (connecting) View.GONE else View.VISIBLE
        fabSpin.visibility = if (connecting) View.VISIBLE else View.GONE
        drawCfgChip(); drawChipPing()
        when (Core.state) {
            Core.OFF -> {
                fab.contentDescription = "Connect"
                status.text = "Not Connected"
                timerChip.visibility = View.GONE
                drawSpeeds(0, 0, 0)
            }
            Core.CONNECTING -> {
                fab.contentDescription = "Connecting, tap to stop"
                status.text = if (Core.switching) "Switching…" else "Connecting…"
                timerChip.visibility = View.GONE
                drawSpeeds(0, 0, 0)
            }
            Core.BLOCKED -> {
                fab.contentDescription = "Disconnect and restore internet"
                status.text = "🛡 Blocked"
                timerChip.text = "kill switch"
                timerChip.visibility = View.VISIBLE
                drawSpeeds(0, 0, Core.sessRx + Core.sessTx)
            }
            else -> {
                fab.contentDescription = "Disconnect"
                status.text = onWord(); if (Core.noReply) pill.background = barBg(NO_REPLY)
                if (Core.noReply && noReplyTold != Core.sessNo) { noReplyTold = Core.sessNo; android.widget.Toast.makeText(this, tr("Connected, but no internet comes through this config. The server may be down, or its login or data has ended."), android.widget.Toast.LENGTH_LONG).show() }
                timerChip.visibility = View.VISIBLE
                if (Core.partly && partTold != Core.sessNo) { partTold = Core.sessNo; android.widget.Toast.makeText(this, tr("This server takes only some addresses into the VPN. Everything else goes out directly."), android.widget.Toast.LENGTH_LONG).show() }
            }
        }
        if (drawerView?.visibility == View.VISIBLE) drawHead()
        drawLive()
    }

    /** Connected and nothing answers through the config: never only "Connected". */
    private fun onWord() = if (Core.noReply) "No internet" else "Connected"
    private var noReplyTold = -1
    private val NO_REPLY = 99

    private val tick = object : Runnable {
        override fun run() {
            if (Core.state == Core.ON) {
                val s = (System.currentTimeMillis() - Core.since) / 1000
                status.text = onWord()
                timerChip.text = fmtElapsed(s)
                drawChipPing()
                timerChip.visibility = View.VISIBLE
                drawSpeeds(Core.rxSpeed, Core.txSpeed, Core.sessRx + Core.sessTx)
            } else lastRx = -1
            ui.postDelayed(this, 1000)
        }
    }

    // ---- connect ----
    private fun toggle() {
        if (Core.state != Core.OFF) { TunService.stop(this); return }
        refreshSelected()
        if (selectedProfile == null) { toast("Choose a config first"); return }
        val i = VpnService.prepare(this)
        if (i != null) {
            @Suppress("DEPRECATION") startActivityForResult(i, 7)
        } else go()
    }

    private fun go() {   // stay on the main page; logs via the capsule Logs segment
        TunService.start(this)
        // Asked once, by Android's own window: without it many phones stop the VPN soon after the screen goes off.
        if (!Core.batteryFree(this) && !Store.flag(this, "batt_asked", false)) {
            Store.setFlag(this, "batt_asked", true)
            @Suppress("BatteryLife")
            try { startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName"))) } catch (e: Exception) { }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7 && resultCode == RESULT_OK) go()
    }

    // ---- import ----
    private fun importClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
        if (t.isBlank()) { toast("The clipboard is empty"); return }
        importText(t)
    }

    /** Take the user to what was just added: open its page, scroll to it and blink it three times. */
    private fun showAdded(gid: String, ids: Set<String>) {
        if (logsVisible) showLogs(false)
        closeSubs()
        selectTab(gid, true)
        blink(tabChips[gid])
        val at = (groupLists[gid] ?: return).indexOfFirst { it.id in ids }
        if (at < 0) return
        val lv = pageViews[gid]?.lv ?: return
        // after the page has slid in and the rows are drawn
        ui.postDelayed({
            if (isFinishing) return@postDelayed
            lv.setSelection((at - 1).coerceAtLeast(0))
            ui.postDelayed({
                for (i in 0 until lv.childCount) {
                    val h = lv.getChildAt(i)?.tag as? RowHolder ?: continue
                    if (h.profile?.id in ids) blink(h.card)
                }
            }, 120)
        }, 380)
    }

    private fun blink(v: View?) {
        v ?: return
        val a = android.animation.ObjectAnimator.ofFloat(v, "alpha", 1f, 0.2f, 1f, 0.2f, 1f, 0.2f, 1f)
        a.duration = 1500
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(x: android.animation.Animator) { v.alpha = 1f }
        })
        a.start()
    }

    private fun importText(t: String) {
        val s = t.trim()
        if ((s.startsWith("http://") && Node.parse(s) == null) || s.startsWith("https://")) { addSub(s); return }
        val nodes = Node.parseMany(s)
        if (nodes.isEmpty()) { toast("No config found (vless, vmess, trojan, ss, hysteria2, wireguard, .ovpn)"); return }
        val g = pasteTab()
        Store.add(this, g, nodes)
        Store.tab = g
        Core.log("Imported " + nodes.size + " config(s)")
        if (nodes.size > 1) toast("Imported " + nodes.size + " configs")
        reload()
        showAdded(g, Store.profiles(this).takeLast(nodes.size).map { it.id }.toSet())
        if (nodes.size == 1 && nodes[0].type == "ovpn") {
            // while the VPN runs, the running config stays the chosen one
            if (Core.state == Core.OFF) { Store.profiles(this).lastOrNull()?.let { Store.select(this, it.id) }; refreshSelected(); notifyLists() }
            // a file from the internet that needs a login: open the editor so the user can write it
            if (Node.ovpnNeedsAuth(nodes[0].extra) && Node.ovpnCreds(nodes[0].extra) == null) {
                toast("This OpenVPN file needs a username and password")
                Store.profiles(this).lastOrNull()?.let { startActivity(Intent(this, EditActivity::class.java).putExtra("id", it.id)) }
            } else toast("Imported: " + nodes[0].name.ifEmpty { "OpenVPN config" })
        }
        // Ali: an import just shows that it was imported, no editor / popup
        else if (nodes.size == 1) toast("Imported: " + nodes[0].name.ifEmpty { "config" } + if (nodes[0].locked) " 🔒" else "")
    }

    private fun scanQr() {
        scan.launch(ScanOptions().setPrompt("Scan a config or subscription QR").setBeepEnabled(false).setOrientationLocked(true).setCaptureActivity(Scan::class.java))
    }

    /** The + button: the protocols right away, and the ways to import on top. */
    private fun addMenu() {
        fun look(t: String) = when (t) {
            "ssh" -> "lock" to C.gold; "ovpn" -> "shield" to C.gold
            "hy2", "wg", "udp" -> "pulse" to C.green
            in Node.TUNNELS -> "globe" to C.blue
            "socks", "http" -> "link" to C.blue
            else -> "bolt" to C.accent
        }
        // the ones used most come first; short names, the form has the long ones
        val names = listOf("ssh" to "SSH", "dnstt" to "SlowDNS", "vay" to "VayDNS", "slip" to "Slipstream", "ovpn" to "OpenVPN", "wg" to "WireGuard", "hy2" to "Hysteria2", "udp" to "UDP Custom",
            "vless" to "VLESS", "vmess" to "VMess", "trojan" to "Trojan", "ss" to "SS", "v2dns" to "V2Ray DNS", "socks" to "SOCKS5", "http" to "HTTP")
        popup("Add config", listOf(
            Item("link", "Subscription") { addSub() },
            Item("paste", "Clipboard", tint = C.green) { importClipboard() },
            Item("qr", "QR code", tint = C.blue) { scanQr() },
            Item("log", "File", tint = C.gold) { openFile.launch(arrayOf("*/*")) }), "Choose the protocol",
            (names + EditActivity.PROTOCOLS.filter { p -> names.none { it.first == p.first } }).map { (t, name) -> look(t).let { (i, c) -> Item(i, name, tint = c) { manual(t) } } })
    }

    /** The side bar's SSH engine row: Fast | Classic, one tap to change it. */
    private var engineSub: TextView? = null
    private var engineButton: LinearLayout? = null
    private fun engine() = if (Store.str(this, "sshengine", "Fast") == "Classic") "Classic" else "Fast"
    private fun engineText() = if (engine() == "Classic") "The old one" else "Full speed"
    private fun showEngine() { engineSub?.text = engineText(); engineButton?.paintTwoWay(engine()) }
    private fun setEngine(e: String) {
        if (engine() == e) return
        Store.setStr(this, "sshengine", e)
        showEngine()
        applyBar?.changed()
    }

    private fun manual(type: String) { startActivity(Intent(this, EditActivity::class.java).putExtra("type", type).putExtra("group", pasteTab())) }

    /** Where a new config goes: into the user's own tab when it is open, else (Default or a subscription) into Default. */
    private fun pasteTab() = Store.groups(this).firstOrNull { it.id == Store.tab && it.own }?.id ?: "default"

    private fun nameBox(hint: String, now: String): Pair<LinearLayout, android.widget.EditText> {
        val box = LinearLayout(this); box.setPadding(dp(20), dp(8), dp(20), 0)
        val e = input(hint, now); e.isSingleLine = true; box.addView(e, lp(MATCH, WRAP)); return box to e
    }

    private fun newTab() {
        val (box, e) = nameBox("Tab name (for example Work)", "")
        Dlg(this).setTitle("New tab").setView(box).ask("Create") {
            val t = e.text.toString().trim().take(30)
            if (t.isEmpty()) { toast("Write a name"); false }
            else { val g = Group(UUID.randomUUID().toString(), t, ""); Store.editGroups(this) { it.add(g) }; Store.tab = g.id; reload(); toast("What you paste here now stays in this tab"); true }
        }
    }

    private fun renameTab(g: Group) {
        val (box, e) = nameBox("Name", g.name)
        Dlg(this).setTitle("Rename tab").setView(box).ask("Save") {
            val t = e.text.toString().trim().take(30)
            if (t.isEmpty()) { toast("Write a name"); false } else { Store.editGroups(this) { l -> l.firstOrNull { it.id == g.id }?.name = t }; reload(); true }
        }
    }

    private fun deleteTab(g: Group) {
        val n = Store.profiles(this).count { it.group == g.id }
        if (n == 0) { Store.deleteGroup(this, g.id); Store.tab = "default"; reload(); return }
        Dlg(this).setTitle("Delete this tab?").setMessage("There are $n config(s) in it.")
            .setPositiveButton("Move them to Default") { _, _ -> Store.dissolve(this, g.id); Store.tab = "default"; reload() }
            .setNeutralButton("Delete all") { _, _ -> deleteSub(g) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun addSub(url0: String = "") {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        val nm = input("Name (for example Greencloud)")
        val url = input("Subscription link (https://…/sub/…)", url0, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        box.addView(nm)
        box.addView(url, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
        Dlg(this).setTitle("Add subscription").setView(box)
            .ask("Add") {
                val u = url.text.toString().trim()
                if (!u.startsWith("https://") || !Store.validSubUrl(u)) { toast("The link must start with https://"); return@ask false }
                // the same link again: open the one that is there instead of adding a second copy
                Store.groups(this).firstOrNull { it.id != "default" && it.url == u }?.let { old ->
                    toast("Already added: " + old.name)
                    showAdded(old.id, setOf())
                    update(old) { showAdded(old.id, groupLists[old.id].orEmpty().map { it.id }.toSet()) }
                    return@ask true
                }
                val g = Group(UUID.randomUUID().toString(), nm.text.toString().trim().ifEmpty { try { java.net.URL(u).host.substringBefore('.') } catch (e: Exception) { "Sub" } }, u)
                Store.editGroups(this) { it.add(g) }
                Store.tab = g.id
                reload()
                showAdded(g.id, setOf())   // its page at once; its configs blink when they have arrived
                update(g) { if (Store.tab == g.id) showAdded(g.id, groupLists[g.id].orEmpty().map { it.id }.toSet()) }
                true
            }
    }

    private fun update(g: Group, after: (() -> Unit)? = null) {
        if (SubSync.busy(g.id)) {
            pageViews.values.forEach { it.swipe.isRefreshing = false }
            toast(g.name + " is already updating"); return
        }
        toast("Updating " + g.name + "…")
        bg {
            val res = SubSync.run(applicationContext, g)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                pageViews.values.forEach { it.swipe.isRefreshing = false }
                if (res == null) { toast(g.name + " is already updating"); return@runOnUiThread }
                val pin = res.certPin
                if (pin != null) {
                    Dlg(this).setTitle(if (g.pin.isEmpty()) "Trust this panel certificate?" else "The panel certificate has changed")
                        .setMessage((if (g.pin.isEmpty()) "" else "It is not the one you trusted before. This is normal after you renewed it on your panel. If you did not, tap Cancel.\n\n") + g.name + " uses a self-signed certificate.\n\nSHA-256 fingerprint:\n" + pin.chunked(8).joinToString(" ") +
                            "\n\nOnly trust it if this is your own panel and the fingerprint matches the one on your server. " +
                            "If you trust it, it is pinned: a different certificate later will be refused.")
                        .setPositiveButton("Trust and update") { _, _ ->
                            Store.editGroups(this) { gs -> gs.firstOrNull { it.id == g.id }?.pin = pin }
                            g.pin = pin
                            Core.log("Pinned the panel certificate of " + g.name + " (confirmed by you)")
                            update(g, after)
                        }.setNegativeButton("Cancel", null).show()
                    return@runOnUiThread
                }
                if (res.nodes == null) { toast("Update failed: " + res.error); after?.invoke(); return@runOnUiThread }
                res.message?.let { toast(it) }
                seenSubs = Core.subsVersion
                reload()
                after?.invoke()
            }
        }
    }

    /** Edit a subscription's name and link together; configs, usage and the tab stay as they are. */
    private fun editSub(g0: Group) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        val nm = input("Name", g0.name)
        val url = input("Subscription link (https://…/sub/…)", g0.url, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        box.addView(nm)
        box.addView(url, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
        val dlg = Dlg(this).setTitle("Edit subscription").setView(box)
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val u = url.text.toString().trim()
                if (!Store.validSubUrl(u) || !u.startsWith("https://", true)) { toast("Write a valid subscription link (https://…)"); return@setOnClickListener }
                val linkChanged = u != g0.url
                val g = Store.editGroups(this) { gs -> Store.editGroup(gs, g0.id, nm.text.toString(), u) }
                if (g == null) { toast("Could not save: subscription not found"); dlg.dismiss(); return@setOnClickListener }
                if (linkChanged) Store.setStr(this, "usage_at_" + g.id, "0")   // usage figures belong to the old link; refresh them
                dlg.dismiss()
                reload()
                if (linkChanged) Dlg(this).setTitle("Link changed")
                    .setMessage("Update " + g.name + " from the new link now? Its configs stay until the update succeeds.")
                    .setPositiveButton("Update now") { _, _ -> update(g) }
                    .setNegativeButton("Later", null).show()
                else toast("Saved")
            }
        }
        dlg.show()
    }

    // ---------------------------------------------------------------- Subscriptions screen (side bar)

    private var rootFrame: FrameLayout? = null
    private var subsScreen: View? = null
    private var subsList: LinearLayout? = null

    /** Full screen list of subscriptions: name, link, usage, last update, update / share / edit /
     *  delete, and a switch for its automatic update. */
    private fun showSubs() {
        val frame = rootFrame ?: return
        closeSubs()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = pageBg()
        root.isClickable = true   // nothing under this screen reacts to taps
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(8), dp(12), dp(8), dp(4))
        bar.addView(ico("back") { closeSubs() }.also { it.contentDescription = "Back" })
        bar.addView(label("Subscriptions", 18f, C.text, true), lp(0, WRAP, 1f))
        val upAll = chip("Update all", false)
        upAll.setTextColor(C.accent)
        upAll.setOnClickListener { updateAll() }
        bar.addView(upAll, lp(WRAP, WRAP))
        bar.addView(ico("plus") { addSub() }.also { it.contentDescription = "Add subscription" })
        root.addView(bar)
        val list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(dp(12), dp(8), dp(12), dp(24))
        val sv = android.widget.ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(list)
        root.addView(sv, lp(MATCH, 0, 1f))
        frame.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
        subsScreen = root
        subsList = list
        drawSubs(list)
        root.translationX = dp(40).toFloat(); root.alpha = 0f
        root.animate().translationX(0f).alpha(1f).setDuration(180).start()
    }

    private var updatingAll = false
    /** "Update all" on the Subscriptions screen: one after another, each card shows its own state. */
    private fun updateAll() {
        if (updatingAll) { toast("Already updating"); return }
        if (Store.groups(this).none { it.id != "default" && it.url.isNotEmpty() }) { toast("No subscriptions yet"); return }
        updatingAll = true
        toast("Updating all subscriptions…")
        val c = applicationContext
        bg {
            try {
                val (ok, bad) = SubSync.updateAll(c) { onUi { subsList?.let { drawSubs(it) } } }
                onUi {
                    seenSubs = Core.subsVersion; reload()
                    toast(if (bad.isEmpty()) "All $ok updated" else "$ok updated · failed: " + bad.joinToString(", ") + " (tap its update icon)")
                }
            } finally { updatingAll = false }
        }
        ui.postDelayed({ subsList?.let { drawSubs(it) } }, 150)
    }

    private fun closeSubs() {
        val v = subsScreen ?: return
        subsScreen = null; subsList = null
        rootFrame?.removeView(v)
    }

    private fun drawSubs(list: LinearLayout) {
        list.removeAllViews()
        val gs = Store.groups(this).filter { it.url.isNotEmpty() }
        if (gs.isEmpty()) {
            list.addView(label("No subscriptions yet.\nTap + to add one.", 14f, C.muted).also { it.gravity = Gravity.CENTER; it.setPadding(0, dp(40), 0, 0) }, lp(MATCH, WRAP))
            return
        }
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        for (g in gs) {
            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.background = box(C.card, dp(16).toFloat(), C.line, 1)
            card.setPadding(dp(12), dp(9), dp(10), dp(10))
            // name + automatic update switch
            val top = LinearLayout(this)
            top.gravity = Gravity.CENTER_VERTICAL
            top.addView(label(g.name, 16f, C.text, true).also { it.maxLines = 1; it.ellipsize = TextUtils.TruncateAt.END }, lp(0, WRAP, 1f))
            top.addView(label("Auto update", 12f, C.muted).also { it.setPadding(dp(8), 0, dp(8), 0) })
            val sw = switchView(g.auto && SubSync.autoOn(this))
            sw.contentDescription = "Auto update " + g.name
            sw.setOnClickListener {
                if (!SubSync.autoOn(this)) { toast("Turn on Auto update subscription in Settings first"); return@setOnClickListener }
                val now = Store.editGroups(this) { all -> all.firstOrNull { it.id == g.id }?.let { it.auto = !it.auto; it.auto } } ?: return@setOnClickListener
                g.auto = now
                sw.paintSwitch(now)
            }
            top.addView(sw)
            card.addView(top, lp(MATCH, WRAP))
            card.addView(label(g.url, 12f, C.muted).also { it.maxLines = 2; it.ellipsize = TextUtils.TruncateAt.END; it.setPadding(0, dp(4), 0, 0) }, lp(MATCH, WRAP))
            val busy = SubSync.busy(g.id)
            card.addView(label(when {
                busy -> "Updating…"
                g.updated > 0 -> "Updated " + fmt.format(java.util.Date(g.updated))
                else -> "Not updated yet"
            }, 12f, if (busy) C.accent else C.muted).also { it.setPadding(0, dp(4), 0, 0) }, lp(MATCH, WRAP))
            // usage box left, the same action chips as on the config cards right
            val bottom = LinearLayout(this)
            bottom.gravity = Gravity.CENTER_VERTICAL
            val use = label(Store.size(g.up + g.down) + " / " + (if (g.total > 0) Store.size(g.total) else "Unlimited"), RowStyle.USAGE_SP, C.gold, true)
            use.maxLines = 1; use.setPadding(dp(7), dp(3), dp(7), dp(3)); smallBox(use, C.gold)
            bottom.addView(use, lp(WRAP, WRAP))
            bottom.addView(View(this), lp(0, 1, 1f))
            fun act(kind: String, desc: String, color: Int, go: () -> Unit) {
                val v = rowChip(kind, color, desc)
                v.setOnClickListener { go() }
                bottom.addView(v, lp(dp(SUB_ICON_DP), dp(SUB_ICON_DP)).also { it.marginStart = dp(7) })
            }
            act("refresh", "Update", C.green) { update(g) { subsList?.let { drawSubs(it) } }; ui.postDelayed({ subsList?.let { drawSubs(it) } }, 150) }
            act("edit", "Edit", C.accent) { editSub(g) }
            act("share", "Share", C.accent) {
                try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, g.url), null)) } catch (e: Exception) { }
            }
            act("trash", "Delete", C.red) { deleteSub(g) }
            card.addView(bottom, lp(MATCH, WRAP).also { it.topMargin = dp(6) })
            list.addView(card, lp(MATCH, WRAP).also { it.topMargin = dp(8) })
        }
    }

    private fun deleteSub(g: Group) {
        fun inUse() = Store.profiles(this).any { it.group == g.id && inUse(it.id) }
        Dlg(this).setMessage("Delete " + g.name + " and its configs?" + if (inUse()) "\n\nThe VPN is using one of them now, so it will disconnect." else "").setPositiveButton("Delete") { _, _ ->
            if (inUse()) TunService.stop(this)
            Store.deleteGroup(this, g.id)
            Store.tab = "default"; reload()
        }.setNegativeButton("Cancel", null).show()
    }

    /** A tab is held by the finger right now: the row is not built again meanwhile. */
    private var tabHeld = false

    /** Hold a tab and move it left or right; hold it and let go = its menu. Default stays the first one. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun movable(c: View, g: Group) {
        var held = false; var moved = false; var x0 = 0f; var x = 0f; var left0 = 0; var scroll0 = 0; var waiting = false
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        fun place() {
            val hs = tabsScroll ?: return
            val want = left0 + (x - x0) + (hs.scrollX - scroll0)
            c.translationX = want - c.left
            if (waiting) return
            val i = tabs.indexOfChild(c); val mid = want + c.width / 2
            // child 0 is the + button, child 1 is Default
            val by = tabs.getChildAt(i - 1)?.takeIf { i > 2 && mid < it.left + it.width / 2 }?.let { it to i } ?: tabs.getChildAt(i + 1)?.takeIf { mid > it.left + it.width / 2 }?.let { it to i } ?: return
            waiting = true   // the neighbour changes its place, the held tab stays under the finger
            tabs.removeView(by.first); tabs.addView(by.first, by.second)
        }
        c.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (held && moved) { c.translationX = left0 + (x - x0) + ((tabsScroll?.scrollX ?: scroll0) - scroll0) - c.left; c.post { waiting = false; if (held) place() } } else waiting = false }   // never moves a neighbour while the row is being laid out
        val edge = object : Runnable { override fun run() {   // at the edge the row goes on by itself
            val hs = tabsScroll ?: return; if (!held) return
            if (moved) { val at = IntArray(2); hs.getLocationOnScreen(at); val r = x - at[0]
                val step = if (r < dp(44)) -dp(5) else if (r > hs.width - dp(44)) dp(5) else 0
                if (step != 0) { hs.scrollBy(step, 0); place() } }
            c.postOnAnimation(this) } }
        c.setOnLongClickListener {
            held = true; moved = false; tabHeld = true; x0 = x; left0 = c.left; scroll0 = tabsScroll?.scrollX ?: 0
            c.parent.requestDisallowInterceptTouchEvent(true)
            c.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            c.animate().scaleX(1.08f).scaleY(1.08f).setDuration(120).start(); c.translationZ = dp(6).toFloat()
            c.postOnAnimation(edge); true
        }
        c.setOnTouchListener { _, e ->
            x = e.rawX
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> { if (held) { if (!moved && kotlin.math.abs(x - x0) > slop) moved = true; if (moved) place() }; held }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> if (!held) false else {
                    held = false; tabHeld = false; c.isPressed = false; c.translationZ = 0f
                    c.animate().translationX(0f).scaleX(1f).scaleY(1f).setDuration(140).start()
                    if (moved) {
                        val ids = (0 until tabs.childCount).mapNotNull { i -> tabChips.entries.firstOrNull { it.value === tabs.getChildAt(i) }?.key }
                        Store.editGroups(this) { l -> val o = Store.ordered(l, ids); l.clear(); l.addAll(o) }
                        c.postDelayed({ if (!isFinishing && !tabHeld) reload() }, 160)
                    } else if (e.actionMasked == android.view.MotionEvent.ACTION_UP) groupMenu(g)
                    true
                }
                else -> false
            }
        }
    }

    private fun groupMenu(g: Group) {
        if (g.id == "default") return
        if (g.own) { sheet(g.name, listOf(Item("edit", "Rename") { renameTab(g) }, Item("trash", "Delete", C.red) { deleteTab(g) })); return }
        sheet(g.name, listOf(
            Item("refresh", "Update") { update(g) },
            Item("edit", "Edit") { editSub(g) },
            Item("copy", "Copy link") { copyText(g.url) },
            Item("trash", "Delete", C.red) { deleteSub(g) },
        ))
    }

    @Volatile private var pingRound = 0
    /** Pings that really run now; the others in [testing] still wait for their turn. */
    private val pinging = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** The ones that wait are let go at once, the few under way finish by themselves. */
    private fun stopPing() {
        pingRound++; pings.queue.clear()
        val wait = testing.filter { it !in pinging }; testing.removeAll(wait.toSet())
        reload(); toast("Ping stopped")
    }

    private fun pingAll() {
        val l = list
        if (l.isEmpty()) return
        Core.log("Ping test: " + l.size + " config(s)")
        val now = Store.profiles(this).associateBy { it.id }   // read once, not once per config
        for (p in l) pingOne(p, notify = false, latest = now)
        notifyLists()
    }

    /** Stopwatch on a row: real-delay ping of just this config (same locked gating as Ping all). */
    private fun pingOne(p0: Profile, notify: Boolean = true, latest: Map<String, Profile>? = null) {
        if (p0.id in testing) return   // already testing this one
        // ping the config as saved now (after a refresh its server can be different)
        val p = (if (latest != null) latest[p0.id] else fresh(p0)) ?: run { if (notify) { toast("This config was removed"); reload() }; return }
        testing.add(p.id)
        showPing(p.id, -2)
        errs.remove(p.id)
        if (notify) notifyLists()
        val round = pingRound
        bg(pings) {
          try {
            if (round != pingRound) return@bg   // "Stop ping" just before its turn: it is no longer in the list
            pinging.add(p.id)
            // Pinging connects to the server, so a locked config's rules gate it exactly like connecting.
            val lk = p.node
            val lockedWhy = when {
                Lock.isLockedLink(p.link) && lk?.lock == null -> "locked: " + (lk?.lockWhy?.ifEmpty { Lock.ORIGINAL_WHY } ?: Lock.ORIGINAL_WHY)
                lk?.lock != null -> Lock.check(this, lk.lock!!)?.let { "locked: $it" }
                else -> null
            }
            if (lockedWhy != null) {
                runOnUiThread { testing.remove(p.id); errs[p.id] = lockedWhy; showPing(p.id, 0); notifyLists() }
                return@bg
            }
            val n = Core.pinned(this, p)
            // The connected config is pinged through the running tunnel, exactly like the log's
            // "Ping … ms", so the card and the log always show the same number.
            val busy = Core.state == Core.ON && Core.runningId == p.id && n != null && (n.type == "ovpn" || Core.running != null)
            val (ms, why) = if (n == null) -1 to "bad link" else if (busy) (if (n.type == "ovpn") Core.tcpPing(n).first else Core.tunnelPing(this)).let { it to (if (it > 0) "" else "timeout") } else Core.pingWhy(this, n)
            if (busy && ms > 0) Core.tunnelPingNews = p.id to ms
            if (busy) Core.log(if (ms > 0) "Ping $ms ms" else "Ping test failed (the server may still work)")
            val v = if (ms > 0) ms else if (why == Core.UDP_SILENT) -1 else 0   // 0 = failed (kept), -1 = not tested
            // saved here, in the background: on the main thread every finished ping froze the list for a moment
            Store.editProfiles(this) { all -> all.firstOrNull { it.id == p.id }?.ping = v }
            runOnUiThread {
                testing.remove(p.id)
                if (ms <= 0) errs[p.id] = why.ifEmpty { "timeout" } else errs.remove(p.id)
                showPing(p.id, v); notifyLists()
                // the server's country for the row flag, looked up now (pinging reaches the server anyway),
                // never while scrolling the list
                n?.let { lookupFlag(p, it) }
            }
          } catch (e: Throwable) {   // never leave it at "testing"
            Core.log("Ping: " + (e.message ?: e.javaClass.simpleName))
            runOnUiThread { testing.remove(p.id); errs[p.id] = "error"; showPing(p.id, 0); notifyLists() }
          } finally { pinging.remove(p.id) }
        }
    }
    /** Configs being pinged right now (main thread only). By id: the list can be read again meanwhile. */
    private val testing = HashSet<String>()
    private fun showPing(id: String, v: Int) {
        groupLists.values.forEach { l -> l.forEach { if (it.id == id) it.ping = v } }
        selectedProfile?.takeIf { it.id == id }?.ping = v
    }

    private fun copyText(t: String) {
        val clip = ClipData.newPlainText("ReXVPN", t)
        if (Build.VERSION.SDK_INT >= 33)   // hide config links/passwords from the clipboard preview
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < 33) toast("Copied")
    }

    private fun share(p: Profile) {
        val n = p.node
        if (n?.locked == true) { lockInfo(n); return }   // a locked config is never shareable or copyable
        if (Lock.isLockedLink(p.link)) { toast("Locked config: it can't be shared from this build"); return }   // blob that doesn't open here
        val link = n?.toLink() ?: p.link
        if (n?.type == "ovpn") {   // OpenVPN: the .ovpn file itself
            // Ali: the saved login goes with the export (many .ovpn files need it); none saved = plain file
            val bare = n.extra
            val shareLink = n.toLink()
            sheet(n.name, listOf(
                Item("edit", "Edit (login, config)") { startActivity(Intent(this, EditActivity::class.java).putExtra("id", p.id)) },
                Item("log", "Save as .ovpn file") { pendingSave = bare; saveFile.launch(n.name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "config" } + ".ovpn") },
                Item("share", "Share link") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareLink), null)) },
            ))
            return
        }
        val items = mutableListOf(
            Item("copy", "Copy link") { copyText(link) },
            Item("qr", "Show QR") { showQr(link) },
            Item("share", "Share") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), null)) },
            Item("log", "Save to file") { saveText(n?.name ?: "config", link) },
        )
        if (n != null) items.add(Item("lock", "Export locked config", C.amber) { exportLocked(n) })
        sheet(n?.name ?: "", items)
    }

    /** Hold a config: move it, or connect / stop exactly this one (Rex Toggle). */
    private fun holdMenu(p: Profile, n: Node?, card: View) {
        val running = inUse(p.id)
        val items = mutableListOf(
            Item("power", if (running) "Rex Toggle: stop" else "Rex Toggle: connect this", if (running) C.red else C.green) {
                if (running) TunService.stop(this)
                else { Store.select(this, p.id); selectedId = p.id; selectedProfile = p; drawState(true)
                       if (Core.state != Core.OFF) TunService.switchTo(this) else toggle() }
            },
            Item("sort", "Move up") { moveConfig(p, -1) },
            Item("sort", "Move down") { moveConfig(p, 1) },
            Item("sort", "Move to top") { moveConfig(p, Int.MIN_VALUE) },
        )
        sheet(n?.name?.ifEmpty { "Config" } ?: "Config", items)
        card.postDelayed({ card.animate().scaleX(1f).scaleY(1f).setDuration(200).start() }, 350)
    }

    /** Reorder inside its own subscription (or Default); other groups keep their places. */
    private fun moveConfig(p: Profile, by: Int) {
        val moved = Store.editProfiles(this) { l ->
            Store.moveInGroup(l, p.id, by, whole = Store.tab == "default" && allInDefault())?.also { l.clear(); l.addAll(it) } != null
        }
        if (!moved) { toast(if (by < 0) "Already at the top" else "Already at the bottom"); return }
        reload()
    }

    private fun lockInfo(n: Node) {
        val o = n.lock ?: run {
            Dlg(this).setTitle("🔒 " + n.name.ifEmpty { "Locked config" })
                .setMessage(n.lockWhy.ifEmpty { Lock.ORIGINAL_WHY } + ". Its server details stay sealed in this build.")
                .setPositiveButton("OK", null).show(); return
        }
        val t = Lock.rules(o).joinToString("\n") { "• $it" } + (if (o.optString("note").isNotEmpty()) "\n\nNote: " + o.optString("note") else "")
        Dlg(this).setTitle("🔒 " + n.name.ifEmpty { "Locked config" }).setMessage(t).setPositiveButton("OK", null).show()
    }

    private fun showDeviceId() {
        val id = Lock.deviceId(this)
        Dlg(this).setTitle("My device ID").setMessage(id + "\n\nSend this to the config owner if your config must be locked to this phone.")
            .setPositiveButton("Copy") { _, _ -> copyText(id) }.setNegativeButton("Close", null).show()
    }

    /** NetMod-style export: the link is sealed (server hidden) with the rules you tick. */
    private fun exportLocked(n0: Node) {
        if (!Lock.arm(this)) { toast("Locked configs can only be created in the original ReX VPN app"); return }
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(20), dp(6), dp(20), dp(4))
        fun cap(t: String) = col.addView(label(t, 12f, C.muted, true).also { it.setPadding(dp(2), dp(12), 0, dp(4)) })
        cap("NAME")
        val nm = input("Config name", n0.name); col.addView(nm)
        cap("LOCKS")
        fun cb(t: String, on: Boolean = false): android.widget.CheckBox {
            val b = android.widget.CheckBox(this); b.text = tr(t); b.isChecked = on; b.setTextColor(C.text); b.textSize = 15f
            b.buttonTintList = android.content.res.ColorStateList.valueOf(C.accent)
            col.addView(b); return b
        }
        cb("Hide server details from normal users — obfuscation, not strong secrecy (always on)", true).isEnabled = false
        cb("Original app only: modded APKs are refused by the check, but a skilled reverse engineer can patch it (always on)", true).isEnabled = false
        val root = cb("Block rooted phones")
        val snf = cb("Block packet sniffers (HttpCanary, PCAPdroid…)")
        val vm = cb("Block virtual apps (VMOS, Parallel Space, emulators)")
        val lg = cb("Hide logs")
        val wf = cb("Mobile data only (block Wi-Fi)")
        val hwB = cb("Lock to device ID")
        val hw = input("Device ID(s), comma separated"); hw.visibility = View.GONE; col.addView(hw)
        hwB.setOnCheckedChangeListener { _, on -> hw.visibility = if (on) View.VISIBLE else View.GONE }
        val exB = cb("Set expiry")
        val days = input("Days from today", "30", InputType.TYPE_CLASS_NUMBER); days.visibility = View.GONE; col.addView(days)
        exB.setOnCheckedChangeListener { _, on -> days.visibility = if (on) View.VISIBLE else View.GONE }
        cap("NOTE (OPTIONAL)")
        val note = input("Shown to the user when connecting"); col.addView(note)
        col.addView(label("Stops normal users from seeing or copying your server. A skilled reverse engineer can still break it.", 11f, C.muted).also { it.setPadding(dp(2), dp(12), 0, 0) })
        val sv = android.widget.ScrollView(this); sv.addView(col)
        Dlg(this).setTitle("Export locked config").setView(sv)
            .ask("Create") {
                if (hwB.isChecked && hw.text.isBlank()) { toast("Write the device ID, or untick Lock to device ID"); return@ask false }
                if (exB.isChecked && (days.text.toString().toIntOrNull() ?: 0) <= 0) { toast("Write the expiry in days (1 or more), or untick Set expiry"); return@ask false }
                val n = Node.parse(n0.toLink()) ?: return@ask true
                n.name = nm.text.toString().trim().ifEmpty { n0.name }
                val o = org.json.JSONObject().put("l", n.toLink())   // Lock.seal stamps app + format version
                if (root.isChecked) o.put("root", true)
                if (snf.isChecked) o.put("snf", true)
                if (vm.isChecked) o.put("vm", true)
                if (lg.isChecked) o.put("log", true)
                if (wf.isChecked) o.put("wifi", true)
                if (hwB.isChecked && hw.text.isNotBlank()) o.put("hw", hw.text.toString().uppercase().replace(" ", ""))
                if (exB.isChecked) (days.text.toString().toIntOrNull() ?: 0).takeIf { it > 0 }?.let { o.put("exp", System.currentTimeMillis() + it * 86_400_000L) }
                if (note.text.isNotBlank()) o.put("note", note.text.toString().trim())
                val blob = Lock.seal(o) + "#" + Node.enc(n.name)   // display name for builds that can't open the blob
                sheet("🔒 " + n.name, listOf(
                    Item("copy", "Copy locked link") { copyText(blob) },
                    Item("qr", "Show QR") { showQr(blob) },
                    Item("share", "Share") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, blob), null)) },
                    Item("log", "Save to file") { saveText(n.name + " locked", blob) },
                ))
                true
            }
    }

    private fun showQr(t: String) {
        val bm = try { com.journeyapps.barcodescanner.BarcodeEncoder().encodeBitmap(t, com.google.zxing.BarcodeFormat.QR_CODE, 700, 700) } catch (e: Exception) { null }
            ?: run { toast("This config is too long for a QR code; copy or save it instead"); return }
        val iv = ImageView(this)
        iv.setImageBitmap(bm)
        iv.setBackgroundColor(-0x1)
        iv.setPadding(dp(12), dp(12), dp(12), dp(12))
        Dlg(this).setView(iv).setPositiveButton("OK", null).show()
    }

    /** IP + DNS leak test: public IP/country/ISP and the DNS actually used, with a verdict.
     *  Connected, the checks run through the tunnel (authenticated loopback SOCKS inbound)
     *  because this app itself is excluded from its own TUN; disconnected they show the
     *  real IP/DNS so the difference is visible. */
    private fun myIp() {
        val connected = Core.state == Core.ON
        val blocked = Core.state == Core.BLOCKED
        val viaTunnel = connected && Core.testProxyPort > 0 // OpenVPN has no test inbound; app traffic bypasses its own TUN
        if (connected && !viaTunnel) {   // asking from here would show, and send, the phone's own address
            Dlg(this).setTitle("IP + DNS check")
                .setMessage("With OpenVPN this app itself is outside the VPN, so it can not check from here. Open a check page in your browser: that one goes through the VPN.")
                .setPositiveButton("Open browser") { _, _ -> try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://ipleak.net"))) } catch (e: Exception) { toast("No browser found") } }
                .setNegativeButton("Close", null).show()
            return
        }
        toast("Checking IP + DNS…")
        bg {
            val session = Core.testProxyPass; val ran = Core.runningId; val link = Core.runningLink
            val r = ToolsNet.leak(viaTunnel, Core.testProxyPort, Core.testProxyUser, Core.testProxyPass, Core.dns(this))
            // DNS servers on the active (VPN or underlying) network, as Android reports them
            val dnsServers = try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                val net = if (connected) cm.allNetworks.firstOrNull {
                    cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
                } ?: cm.activeNetwork else cm.activeNetwork
                ToolsNet.behind(cm.getLinkProperties(net)?.dnsServers?.mapNotNull { it.hostAddress } ?: listOf(), Core.dns(this))
            } catch (e: Exception) { listOf<String>() }
            val sel = selectedProfile ?: Store.selected(this)
            // a locked config's server is not looked up or named; then the phone's own address decides alone
            val server = sel?.node?.takeIf { viaTunnel && !it.locked && !Lock.isLockedLink(sel.link) }?.let { try { Geo.resolve(it.addr.trim().trim('[', ']')) } catch (e: Exception) { null } } ?: ""
            val own = if (viaTunnel && r.ip.isNotEmpty() && !ToolsNet.sameIp(r.ip, server)) ToolsNet.ownIp(r.ip.contains(':')) else ""
            val otherFlag = viaTunnel && r.countryCode.isNotEmpty() && sel?.let { flagCode(it, it.node) }?.let { it != Geo.CDN && it != r.countryCode.uppercase() } == true
            // behind a CDN only the other end tells the country
            if (viaTunnel && sel != null && sel.id == ran && Core.testProxyPass == session && Core.runningId == ran && Core.runningLink == link && !Core.switching && !Geo.isCloudflare(r.ip)) Geo.normCode(r.countryCode)?.let { Store.putExitCode(this, sel.id, it) }
            val (vOk, vDetail) = ToolsNet.verdict(viaTunnel, r.ip, server, own, dnsServers, Core.dns(this), r.dnsEgressIp.isNotEmpty())
            val ok = vOk
            val failed = connected && r.ip.isEmpty()   // no answer is not "no leak"
            val detail = if (failed) "⚠ The check did not work, so it says nothing about a leak. Try again in a moment." else vDetail
            val flag = Geo.flag(r.countryCode.ifEmpty { null })
            val msg = buildString {
                if (blocked) append("🛡 Kill switch is holding traffic blocked.\n\n")
                if (r.error.isNotEmpty() && r.ip.isEmpty()) append("Could not check: " + r.error + "\n")
                else {
                    append(flag + "  " + r.ip + "\n")
                    append(listOf(r.country, r.isp).filter { it.isNotEmpty() }.joinToString(" · ") + "\n")
                }
                append("\nDNS servers: " + dnsServers.ifEmpty { listOf("unknown") }.joinToString(", "))
                if (r.dnsEgressIp.isNotEmpty()) append("\nDNS resolver seen as: " + Geo.flag(r.dnsEgressCountryCode.ifEmpty { null }) + " " + r.dnsEgressIp)
                append("\n\n" + detail)
                if (otherFlag && ok && !failed) append("\n\nThe list can show another flag: websites do not agree about the country of an address. That is no leak.")
                append(if (viaTunnel) "\n(Checked through the VPN tunnel.)" else if (connected) "" else "\n(VPN is off — this is your real connection.)")
            }
            runOnUiThread {
                if (!isFinishing) Dlg(this)
                    .setTitle(if (failed) "Could not check" else if (ok && vDetail.startsWith("⚠")) "⚠ Only partly checked" else if (ok) "✅ No leak detected" else "❌ Leak test")
                    .setMessage(msg).setPositiveButton("OK", null)
                    .setNeutralButton("Copy") { _, _ -> copyText(msg) }.show()
            }
        }
    }

    /** The flag of a row ([Flags]). Scrolling the list never contacts any server; the lookup runs when the config is pinged ([lookupFlag]). */
    private fun flagCode(p: Profile, n: Node?): String? = flags.code(p, n)

    /** Country lookup for one config's flag, after a ping (through the tunnel when connected). */
    private fun lookupFlag(p: Profile, n: Node) {
        if (n.locked || Lock.isLockedLink(p.link) || Geo.codeFromName(n.name) != null) return
        val host = n.frontAddr.trim(); if (host.isEmpty()) return
        val cached = Store.geoCache(this, host)
        if (cached != null && cached.fresh) return
        if (Geo.isCloudflare(host) || !synchronized(geoBusy) { geoBusy.add(host) }) return
        bg {
            try {
                val code = Geo.lookupCode(host)
                Store.putGeoCache(this, host, code)
                flags.put(host, code)
                onUi { notifyLists() }
            } finally { synchronized(geoBusy) { geoBusy.remove(host) } }
        }
    }

    /** Small coloured box for one bottom-line item (protocol / ms / usage / flag):
     *  each item gets its own colour — soft tint fill, same-colour thin edge,
     *  small rounded rectangle, never a circle. */
    private fun smallBox(t: TextView, color: Int) {
        t.setTextColor(color)
        t.background = box(C.soft(color), dp(RowStyle.CHIP_RADIUS_DP).toFloat(), C.edge(color), 1)
    }

    /** Row action chip: line icon on a soft accent-tint rounded square (a little highlighted). */
    private fun rowChip(kind: String, color: Int, desc: String): View {
        val v = Ico(this, kind)
        v.color = color
        v.glyphScale = 0.6f
        v.contentDescription = desc
        v.background = press(C.soft(color), dp(9).toFloat(), C.edge(color), 1)
        v.layoutParams = lp(dp(RowStyle.ICON_DP), dp(RowStyle.ICON_DP))
        return v
    }

    private fun rowIco(kind: String, color: Int, go: () -> Unit): View {
        val v = Ico(this, kind)
        v.color = color
        v.background = press(0x00000000, dp(18).toFloat())
        v.setOnClickListener { go() }
        v.layoutParams = lp(dp(38), dp(40))
        return v
    }

    /** Subscription usage (from the panel's Subscription-Userinfo): used / limit, bar, days left. */
    private fun drawSubCard(g: Group?, cfgUsed: Long = groupUsed[g?.id] ?: 0L) {
        val subCard = (g?.let { pageViews[it.id]?.subCard }) ?: return
        subCard.removeAllViews()
        if (g == null || g.id == "default" || g.own) { subCard.visibility = View.GONE; return }
        val panelUsed = g.up + g.down
        if (panelUsed == 0L && g.total == 0L && g.expire == 0L && cfgUsed == 0L) { subCard.visibility = View.GONE; return }
        subCard.visibility = View.VISIBLE
        subCard.background = glass(C.card, dp(16).toFloat(), C.line, 1)
        subCard.setPadding(dp(12), dp(8), dp(12), dp(8))
        val top = LinearLayout(this)
        top.gravity = Gravity.CENTER_VERTICAL
        val used = if (panelUsed > 0 || g.total > 0) panelUsed else cfgUsed
        top.addView(label(Store.size(used) + (if (g.total > 0) "  /  " + Store.size(g.total) else "  used"), 14f, C.text, true), lp(0, WRAP, 1f))
        if (g.expire > 0) {
            val remainMs = g.expire * 1000 - System.currentTimeMillis()
            val days = if (remainMs <= 0) -1 else (remainMs + 86_399_999L) / 86_400_000L
            top.addView(pill(if (days < 0) "expired" else if (days == 1L) "ends today" else "$days days left", if (days < 3) C.red else if (days < 7) C.amber else C.green))
        } else if (g.total == 0L && panelUsed > 0) top.addView(pill("unlimited", C.green))
        subCard.addView(top)
        if (g.total > 0) {
            val f = (used.toDouble() / g.total).coerceIn(0.0, 1.0)
            val track = FrameLayout(this)
            track.background = box(C.line, dp(3).toFloat())
            val fill = View(this)
            fill.background = box(if (f > 0.9) C.red else if (f > 0.7) C.amber else C.fill, dp(3).toFloat())
            track.addView(fill, FrameLayout.LayoutParams(0, MATCH))
            track.post { fill.layoutParams = FrameLayout.LayoutParams((track.width * f).toInt().coerceAtLeast(dp(4)), MATCH) }
            subCard.addView(track, lp(MATCH, dp(6)).also { it.topMargin = dp(8) })
        }
        val det = mutableListOf<String>()
        if (panelUsed > 0) det.add("↓ " + Store.size(g.down) + "  ↑ " + Store.size(g.up))
        if (g.total > 0) det.add(Store.size((g.total - used).coerceAtLeast(0)) + " left")
        if (cfgUsed > 0) det.add("this phone " + Store.size(cfgUsed))
        if (det.isNotEmpty()) subCard.addView(label(det.joinToString("   ·   "), 11f, C.muted).also { it.setPadding(0, dp(6), 0, 0) })
    }

    // ---- rows ----
    /** Recycled row views: built once per convertView, then only bound. Listeners read the
     *  holder's current profile, so a recycled row can never act on a stale config. */
    private class RowHolder(
        val wrap: FrameLayout, val card: LinearLayout,
        val name: TextView, val live: View, val host: TextView, val proto: TextView,
        val ping: TextView, val usage: TextView, val flag: TextView,
        val watchB: View, val shareB: View, val editB: View, val lockB: View, val trashB: View
    ) {
        var profile: Profile? = null
        var node: Node? = null
        var nodeKey = ""
        var flagCode: String? = null
        var flagKey: String? = null
        var lastSel: Boolean? = null
        var lastPingText: String? = null
        var lastProtoText: String? = null
    }

    inner class CfgAd(private val gid: String) : BaseAdapter() {
        private val items get() = groupLists[gid] ?: listOf()
        override fun getCount() = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int) = position.toLong()

        /** Compact row inside our glass card (Ali): remarks/name, then
         *  address:port below; bottom line = protocol chip, then separate
         *  small coloured boxes [ms] [usage] [plain rectangular flag], then
         *  the watch/edit/share/lock/delete icons on the right. user:pass
         *  is NEVER shown in the list — a shared screenshot must not leak
         *  the password; it lives only in the editor, under Remarks. */
        private fun buildRow(): RowHolder {
            val c = this@MainActivity
            val card = LinearLayout(c)
            card.orientation = LinearLayout.VERTICAL
            card.setPadding(dp(10), dp(7), dp(9), dp(8))

            val nm = label("", RowStyle.NAME_SP, C.text, true)
            nm.maxLines = 1; nm.ellipsize = TextUtils.TruncateAt.END
            val live = label("● Connected", 10.5f, C.green, true)
            live.maxLines = 1; live.visibility = View.GONE
            // a long name gets shorter, "Connected" beside it stays whole
            val nameRow = object : LinearLayout(c) {
                override fun onMeasure(w: Int, h: Int) {
                    val room = MeasureSpec.getSize(w)
                    var used = 0
                    if (live.visibility == View.VISIBLE) { live.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED); used = live.measuredWidth + dp(7) }
                    val most = (room - used).coerceAtLeast(0)
                    if (nm.maxWidth != most) nm.maxWidth = most
                    super.onMeasure(w, h)
                }
            }
            nameRow.gravity = Gravity.CENTER_VERTICAL
            nameRow.addView(nm, lp(WRAP, WRAP))
            nameRow.addView(live, lp(WRAP, WRAP).also { it.marginStart = dp(7) })
            card.addView(nameRow, lp(MATCH, WRAP))
            val h = label("", RowStyle.HOST_SP, C.muted)
            h.maxLines = 1; h.ellipsize = TextUtils.TruncateAt.END
            card.addView(h, lp(MATCH, WRAP).also { it.topMargin = dp(1) })

            // Bottom line: each item its own small coloured box, compact.
            fun bottomBox(size: Float, color: Int, bold: Boolean, maxDp: Int): TextView {
                val t = label("", size, color, bold)
                t.maxLines = 1; t.ellipsize = TextUtils.TruncateAt.END
                t.gravity = Gravity.CENTER
                t.maxWidth = dp(maxDp)
                t.setPadding(dp(5), dp(3), dp(5), dp(3))
                smallBox(t, color)
                return t
            }
            // Protocol box shrinks (ellipsises) first on narrow screens so
            // ms/usage/flag and the right-side icons are never clipped.
            val screenDp = (c.resources.displayMetrics.widthPixels /
                c.resources.displayMetrics.density).toInt()
            val protoMax = (screenDp - 44 - 124 - 12 - 30 - 44 - 50).coerceIn(32, 104)
            val proto = bottomBox(RowStyle.PROTO_SP, C.accent, true, protoMax)
            val ping = bottomBox(RowStyle.PING_SP, C.green, true, 56)
            val usage = bottomBox(RowStyle.USAGE_SP, C.gold, true, 60)
            // The flag as it is — no box, no circle, no ring.
            val flag = bottomBox(RowStyle.FLAG_SP, C.text, false, 44)
            flag.background = null
            flag.setPadding(dp(3), 0, dp(3), 0)

            val bottom = LinearLayout(c)
            bottom.gravity = Gravity.CENTER_VERTICAL
            for ((i, b) in listOf(proto, ping, usage, flag).withIndex())
                bottom.addView(b, lp(WRAP, WRAP).also { if (i > 0) it.marginStart = dp(RowStyle.CHIP_GAP_DP) })
            bottom.addView(View(c), lp(0, 1, 1f))   // spacer: icons stay right
            val watchB = rowChip("watch", C.green, "Ping this config")
            val editB = rowChip("edit", C.accent, "Edit config")
            val shareB = rowChip("share", C.accent, "Share config")
            val lockB = rowChip("lock", C.amber, "Locked config info")
            val trashB = rowChip("trash", C.red, "Delete config")
            for (b in listOf(watchB, editB, shareB, lockB, trashB))
                bottom.addView(b, lp(dp(RowStyle.ICON_DP), dp(RowStyle.ICON_DP)).also { it.marginStart = dp(5) })
            card.addView(bottom, lp(MATCH, WRAP).also { it.topMargin = dp(3) })

            val wrap = FrameLayout(c)
            wrap.setPadding(0, dp(3), 0, dp(3))
            wrap.addView(card)
            val holder = RowHolder(wrap, card, nm, live, h, proto, ping, usage, flag, watchB, shareB, editB, lockB, trashB)
            wrap.tag = holder
            flag.setOnClickListener { toast(Geo.countryName(holder.flagCode).ifEmpty { "Server country unknown" }) }
            watchB.setOnClickListener { holder.profile?.let { pingOne(it) } }
            shareB.setOnClickListener { holder.profile?.let { p -> fresh(p)?.let { share(it) } ?: run { toast("This config was removed"); reload() } } }
            editB.setOnClickListener { holder.profile?.let { p -> if (fresh(p) == null) { toast("This config was removed"); reload() } else startActivity(Intent(c, EditActivity::class.java).putExtra("id", p.id)) } }
            lockB.setOnClickListener {
                val p = holder.profile; val n = holder.node
                if (n?.locked == true) lockInfo(n)
                else if (p != null) toast("Locked config: " + (n?.lockWhy?.ifEmpty { Lock.ORIGINAL_WHY } ?: Lock.ORIGINAL_WHY))
            }
            trashB.setOnClickListener {
                val p = holder.profile ?: return@setOnClickListener
                val cur = fresh(p) ?: run { toast("This config was already removed"); reload(); return@setOnClickListener }
                val nm = cur.node?.name ?: "this config"
                Dlg(c).setMessage("Delete $nm?" + if (cur.group in subIds) "\n\nIt is from a subscription: it stays deleted when the subscription refreshes." else "")
                    .setPositiveButton("Delete") { _, _ ->
                    if (inUse(cur.id)) TunService.stop(c)   // never keep running a deleted config
                    Store.deleteProfiles(c, setOf(cur.id)); reload()
                }.setNegativeButton("Cancel", null).show()
            }
            card.setOnLongClickListener {
                val p = holder.profile?.let { fresh(it) } ?: run { reload(); return@setOnLongClickListener true }
                // lift the card a little while its menu is open
                card.animate().scaleX(1.03f).scaleY(1.03f).setDuration(140).start()
                holdMenu(p, p.node, card)
                true
            }
            card.setOnClickListener {
                val p = holder.profile ?: return@setOnClickListener
                // the running config: leave it alone, no reconnect
                if (Core.alreadyRunning(Core.state, Core.runningId, Core.runningLink, selectedId, p.id, p.link)) {
                    if (selectedId != p.id) { Store.select(c, p.id); selectedId = p.id; selectedProfile = p; drawState() }
                    toast(if (Core.state == Core.ON) "Already connected" else "Already connecting"); return@setOnClickListener
                }
                Store.select(c, p.id)
                selectedId = p.id; selectedProfile = p   // cache, no decrypt on redraw
                if (Core.state != Core.OFF) { toast("Switching to " + (holder.node?.name ?: "")); TunService.switchTo(c) }
                drawState()
            }
            return holder
        }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val p = items[position]
            val holder = (convertView?.tag as? RowHolder) ?: buildRow()
            holder.profile = p
            // Profile.node re-parses the link on every access: parse once per config, reuse on rebind.
            val key = p.id + "|" + p.link.hashCode()
            if (holder.nodeKey != key) { holder.nodeKey = key; holder.node = p.node }
            val n = holder.node
            val sel = selectedId == p.id   // cached selection, never Store.selected() per row
            val locked = n?.locked == true || Lock.isLockedLink(p.link)
            holder.name.text = n?.name?.ifEmpty { "No name" } ?: "Unknown link"
            holder.host.text = (if (locked) "🔒 Locked config" else RowStyle.addrLine(n)) +
                (if (gid == "default" && p.group != "default") "  ·  📂 " + (groupNames[p.group] ?: "Subscription") else "")
            // Bottom line, left to right: protocol chip, [ms] box, [usage]
            // box, [plain rectangular flag] box — each its own colour.
            val protoText = RowStyle.protoLabel(n)
            val protoColor = RowStyle.protoColor(n)
            if (holder.lastProtoText != protoText + protoColor) {
                holder.lastProtoText = protoText + protoColor
                holder.proto.text = protoText
                smallBox(holder.proto, protoColor)
                holder.proto.visibility = if (protoText.isEmpty()) View.GONE else View.VISIBLE
            }
            // ms box: green when measured, amber timeout, red error, muted otherwise
            val why = errs[p.id]
            val pingText = RowStyle.pingLabel(p.ping, why)
            val pingColor = when {
                p.ping > 0 -> C.green
                why != null && p.ping != -2 -> C.red
                p.ping == 0 -> C.amber
                else -> C.muted
            }
            if (holder.lastPingText != pingText + pingColor) {
                holder.lastPingText = pingText + pingColor
                holder.ping.text = pingText
                smallBox(holder.ping, pingColor)
            }
            // usage box: one compact total (live session folded in for the
            // connected config; a pre-split lifetime total shows as-is)
            val live = Core.state == Core.ON && Core.runningId == p.id
            holder.live.visibility = if (live) View.VISIBLE else View.GONE
            // only what is not in the saved figures yet (they get this session's data every 30 s)
            val (no, inDown, inUp) = savedPart
            val same = no == Core.sessNo
            val up = p.usedUp + if (live) (Core.sessTx - if (same) inUp else 0L).coerceAtLeast(0) else 0L
            val down = p.usedDown + if (live) (Core.sessRx - if (same) inDown else 0L).coerceAtLeast(0) else 0L
            holder.usage.text = RowStyle.usageLabel(up, down, p.used)
            // Plain rectangular flag emoji in its own box (no circle, no ring);
            // tap says the country. Locked configs: name-only flag, their
            // server is never looked up (flagCode enforces it).
            val code = flagCode(p, n)
            holder.flagCode = code
            if (holder.flagKey != (code ?: "")) {
                holder.flagKey = code ?: ""
                holder.flag.text = Geo.flag(code)
                holder.flag.contentDescription = Geo.countryName(code).ifEmpty { "Server country unknown" }
            }
            // locked configs can't be shared/edited, only viewed and deleted
            holder.lockB.visibility = if (locked) View.VISIBLE else View.GONE
            holder.shareB.visibility = if (locked) View.GONE else View.VISIBLE
            holder.editB.visibility = if (!locked) View.VISIBLE else View.GONE
            if (holder.lastSel != sel) {   // glass card + green selected border, only when selection flips
                holder.lastSel = sel
                holder.card.background = press(if (sel) C.sel else C.card, dp(16).toFloat(), if (sel) C.live else C.line, if (sel) dp(3) / 2 else 1)
            }
            holder.card.isSelected = sel
            return holder.wrap
        }
    }

    inner class LogAd : BaseAdapter() {
        /** Cached snapshot, refreshed once per (coalesced) notify: getCount/getItem/getView are O(1). */
        private var snap: List<String> = listOf()
        private val monoBold = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
        /** Rendered lines (bold / colours / banner HTML), at most ~600 kept. */
        private val styled = object : LinkedHashMap<String, CharSequence>(256, 0.75f, true) {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<String, CharSequence>?) = size > 600
        }
        private var seen = -1L
        /** The log starts clean at every new connection, so everything in it belongs to this one. */
        fun refresh() {
            if (Core.logVersion == seen) return   // nothing new: no copy, no redraw
            snap = synchronized(Core.logs) { seen = Core.logVersion; ArrayList(Core.logs) }   // sidha: oldest top, newest bottom
            notifyDataSetChanged()
        }
        override fun getCount() = snap.size
        override fun getItem(position: Int): Any = snap[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val s = snap.getOrNull(position) ?: ""
            // Important lines stand out: bold + colour by kind (LogStyle). Ordinary
            // lines stay regular log colour; copy-log is plain text either way.
            val kind = LogStyle.kind(s)
            val col = when (kind) {
                LogStyle.Kind.SUCCESS -> C.green
                LogStyle.Kind.ERROR -> C.red
                LogStyle.Kind.WARN -> C.amber
                LogStyle.Kind.INFO -> C.accent
                LogStyle.Kind.KEY -> C.text
                LogStyle.Kind.DISCONNECTED -> C.coral
                LogStyle.Kind.SEPARATOR -> C.muted
                LogStyle.Kind.NORMAL -> C.logc
            }
            val t = (convertView as? TextView) ?: label(s, 11f, col).also {
                it.setPadding(0, dp(2), 0, dp(2))   // compact logs
                it.setLineSpacing(0f, 1.0f)
                it.setTextIsSelectable(false)   // selectable text ate horizontal swipes; copy button copies all
            }
            // Server-message lines: only the label is bold (below); the banner
            // itself keeps whatever bold/colour the panel sent.
            t.typeface = if (kind in setOf(LogStyle.Kind.SUCCESS, LogStyle.Kind.ERROR, LogStyle.Kind.WARN, LogStyle.Kind.DISCONNECTED) && !s.contains("Server message: "))
                monoBold
            else android.graphics.Typeface.MONOSPACE
            t.gravity = if (kind == LogStyle.Kind.SEPARATOR) android.view.Gravity.CENTER
                        else android.view.Gravity.START
            t.setTextColor(col); t.setOnClickListener(null)
            // Styled text is built once per line and kept: scrolling and new lines no longer
            // re-parse every visible line (that made the log screen stutter).
            t.text = styled.getOrPut(s + "|" + C.light) {
                var cur: CharSequence = s
                // Zaroori cheezein bold + coloured inside the line: server:port,
                // config name, Connected, DNS, proxy address, SNI, numbers.
                val hls = LogStyle.highlights(s)
                if (hls.isNotEmpty()) {
                    val sp = android.text.SpannableString(s)
                    val hc = if (kind == LogStyle.Kind.SUCCESS) C.green else C.accent
                    for (hl in hls) {
                        sp.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                            hl.start, hl.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sp.setSpan(android.text.style.ForegroundColorSpan(hc),
                            hl.start, hl.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    cur = sp
                }
                // Server banner HTML (panels send coloured markup) renders in colour, NetMod-style.
                val marker = "Server message: "
                val at = s.indexOf(marker)
                if (at >= 0) {
                    val parsed = BannerHtml.parse(s.substring(at + marker.length))
                    val prefix = s.substring(0, at + marker.length)
                    val sp = android.text.SpannableString(prefix + parsed.text)
                    // "Server message:" label bold; banner colours kept, except near-white
                    // on the light theme / near-black on dark, which would be invisible.
                    sp.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                        at, at + marker.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    for (st in parsed.spans) {
                        val a = prefix.length + st.start
                        val b = prefix.length + st.end
                        st.color?.let { sp.setSpan(android.text.style.ForegroundColorSpan(
                            BannerHtml.readableColor(it, C.light, C.text)), a, b, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                        if (st.bold || st.italic) sp.setSpan(
                            android.text.style.StyleSpan(
                                (if (st.bold) android.graphics.Typeface.BOLD else 0) or
                                (if (st.italic) android.graphics.Typeface.ITALIC else 0)),
                            a, b, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        if (st.underline) sp.setSpan(android.text.style.UnderlineSpan(), a, b, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        if (st.scale != 1f) sp.setSpan(android.text.style.RelativeSizeSpan(st.scale), a, b, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    cur = sp
                }
                // the time stays quiet grey, the message keeps its colour
                if (kind != LogStyle.Kind.SEPARATOR && s.startsWith("[")) {
                    val e = s.indexOf(']')
                    if (e in 1..12) {
                        val sp = android.text.SpannableString(cur)
                        sp.setSpan(android.text.style.ForegroundColorSpan(C.muted), 0, e + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        cur = sp
                    }
                }
                cur
            }
            if (s.contains("Proxy tethering ·")) {
                t.setTextColor(C.accent)
                t.setOnClickListener { copyText(s.substringAfter("Proxy tethering · ").replace(" · ", "\n")); toast("Proxy copied") }
            }
            return t
        }
    }
}
