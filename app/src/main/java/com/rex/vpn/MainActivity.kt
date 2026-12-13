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

/** Configs with subscription tabs (swipe between subscriptions), logs + speed test as overlay
 *  pages above the bottom bar (Home | Logs | raised Connect | Speedtest | Settings). */
class MainActivity : Base() {
    companion object {
        const val CONNECT = "com.rex.vpn.CONNECT"
        const val TOGGLE = "com.rex.vpn.TOGGLE"
        const val PING = "com.rex.vpn.PING"
    }
    private val pool = Executors.newFixedThreadPool(6)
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
                       val subCard: LinearLayout)
    private val pageViews = LinkedHashMap<String, Page>()
    private var pageGroups: List<Group> = listOf()
    private val groupLists = HashMap<String, List<Profile>>()
    private lateinit var dotsRow: LinearLayout
    private var logsOverlay: View? = null
    private var logsVisible = false
    private var speedVisible = false
    private var homeSeg: LinearLayout? = null
    private var logsSeg: LinearLayout? = null
    private var speedSeg: LinearLayout? = null
    private var settingsSeg: LinearLayout? = null
    /** Cached selection: rows / drawState must never call Store.selected() (it decrypts every profile). */
    private var selectedId: String? = null
    private var selectedProfile: Profile? = null
    private val groupUsed = HashMap<String, Long>()
    private var lastLogNotify = 0L
    private var logPending = false
    private val logFlush = Runnable {
        logPending = false; lastLogNotify = System.currentTimeMillis()
        if (logsVisible) logAd.refresh()
    }
    private fun notifyLists() { pageViews.values.forEach { it.adapter.notifyDataSetChanged() } }
    private lateinit var fab: LinearLayout
    private lateinit var fabIcon: Ico
    private lateinit var fabLabel: TextView
    private lateinit var fabSpin: TextView
    private lateinit var fabRing: SpinRingView
    private lateinit var status: TextView
    private lateinit var pillSpeed: TextView
    private lateinit var pillUsage: TextView
    private lateinit var pill: LinearLayout
    private var pillColor = 0
    private var dots: List<View> = listOf()
    private val logAd = LogAd()
    private val ui = Handler(Looper.getMainLooper())
    private var lastListState = ""
    private var lastRx = -1L
    private var lastTx = -1L

    private val scan = registerForActivityResult(ScanContract()) { r -> r.contents?.let { importText(it) } }
    private val openFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { u -> u?.let { readUri(it) } }
    private var pendingSave = ""
    private val saveFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")) { u ->
        if (u != null) try { contentResolver.openOutputStream(u)?.use { it.write(pendingSave.toByteArray()) }; toast("Saved") } catch (e: Exception) { toast("Could not save: " + (e.message ?: "")) }
    }

    /** A config file (txt, conf, rext…) from the file picker, "Open with" or a share. */
    private fun readUri(u: android.net.Uri) {
        val t = try { contentResolver.openInputStream(u)?.use { String(readCapped(it, 2_000_000), Charsets.UTF_8) } } catch (e: Exception) { null }
        if (t.isNullOrBlank()) { toast("Could not read the file"); return }
        importText(t)
    }

    private fun saveText(name: String, text: String) {
        pendingSave = text
        saveFile.launch(name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "config" } + ".txt")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        bar.setPadding(dp(6), dp(10), dp(4), dp(4))
        bar.addView(ico("menu") { drawer(true) })
        bar.addView(label("ReX VPN", 19f, C.text, true).also { it.setPadding(dp(8), 0, 0, 0) }, lp(0, WRAP, 1f))
        bar.addView(ico("paste") { importClipboard() })
        bar.addView(ico("qr") { scanQr() })
        bar.addView(ico("pulse") { pingAll() })
        bar.addView(ico("plus") { addMenu() })
        val more = ico("more") { }
        more.setOnClickListener { moreMenu(more) }
        bar.addView(more)
        root.addView(bar)

        // subscription tabs
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        tabs = LinearLayout(this)
        tabs.gravity = Gravity.CENTER_VERTICAL
        tabs.setPadding(dp(12), dp(6), dp(12), dp(6))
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
        p2.elevation = dp(10).toFloat()
        p2.visibility = View.GONE
        val lb = LinearLayout(this)
        lb.gravity = Gravity.CENTER_VERTICAL
        lb.setPadding(dp(16), dp(10), dp(8), dp(4))
        lb.addView(label("Logs", 17f, C.text, true), lp(0, WRAP, 1f))
        val lv = label("⚡", 17f, C.amber, true)
        lv.gravity = Gravity.CENTER
        lv.contentDescription = "Continuous ping"
        lv.setOnClickListener { liveTap() }
        liveBtn = lv
        lb.addView(lv, lp(dp(36), dp(36)).also { it.marginEnd = dp(4) })
        lb.addView(rowIco("copy", C.accent) { copyText(synchronized(Core.logs) { Core.logs.joinToString("\n") { BannerHtml.plainLogLine(it) } }) })
        lb.addView(rowIco("trash", C.red) { synchronized(Core.logs) { Core.logs.clear() }; logAd.refresh(); Core.changed() })
        val logsClose = label("✕", 17f, C.muted, true)
        logsClose.gravity = Gravity.CENTER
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
        logList.transcriptMode = ListView.TRANSCRIPT_MODE_ALWAYS_SCROLL
        logList.isNestedScrollingEnabled = false
        p2.addView(logList, lp(MATCH, 0, 1f))
        logsOverlay = p2

        // pager: subscription pages only
        val pager = ViewPager2(this)
        pager.offscreenPageLimit = 1   // one neighbour alive: smooth swipe without keeping every page bound
        pager.overScrollMode = View.OVER_SCROLL_NEVER
        (pager.getChildAt(0) as? RecyclerView)?.let { it.itemAnimator = null; it.overScrollMode = View.OVER_SCROLL_NEVER }
        pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = pageGroups.size
            override fun getItemViewType(position: Int) = position
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val v = pageViews[pageGroups.getOrNull(viewType)?.id]?.root ?: View(this@MainActivity)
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

        // bottom bar: Home | Logs | [big raised Connect] | Speedtest | Settings.
        // ReX brand-colour rounded bar (purple always; only the round button turns
        // green when connected, amber with a spinning ring while connecting; the
        // screenshot's white was just that app's light mode), line icons + labels, centre
        // 3D round button sticking up above the bar with speed + Usage under it.
        val barWrap = FrameLayout(this)
        barWrap.clipChildren = false; barWrap.clipToPadding = false
        pill = LinearLayout(this)
        pill.orientation = LinearLayout.HORIZONTAL
        pill.gravity = Gravity.CENTER_VERTICAL
        pillColor = C.accent
        pill.background = glass(pillColor, dp(36).toFloat(), 0x40FFFFFF, 1)
        pill.elevation = dp(16).toFloat()
        pill.setPadding(dp(8), dp(8), dp(8), dp(8))
        fun segment(icon: String, text: String, desc: String): LinearLayout {
            val seg = LinearLayout(this)
            seg.orientation = LinearLayout.VERTICAL
            seg.gravity = Gravity.CENTER
            seg.contentDescription = desc
            seg.background = press(0x00000000, dp(24).toFloat())
            seg.setPadding(dp(2), dp(6), dp(2), dp(6))
            val ic = Ico(this, icon); ic.color = 0xB3FFFFFF.toInt()
            seg.addView(ic, lp(dp(30), dp(30)))
            seg.addView(label(text, 11.5f, 0xB3FFFFFF.toInt(), true).also { it.gravity = Gravity.CENTER })
            return seg
        }
        val home = segment("home", "Home", "Home, back to Default")
        home.setOnClickListener { homeTap() }
        homeSeg = home
        pill.addView(home, lp(0, WRAP, 1f))
        val logs = segment("logs", "Logs", "Logs")
        logs.setOnClickListener { showLogs(!logsVisible) }
        logsSeg = logs
        pill.addView(logs, lp(0, WRAP, 1f))
        pill.addView(View(this), lp(0, WRAP, 1.35f))   // centre space for the raised button
        val speedSegV = segment("gauge", "Speedtest", "Speed test")
        speedSegV.setOnClickListener { speedTest() }
        speedSeg = speedSegV
        pill.addView(speedSegV, lp(0, WRAP, 1f))
        val settingsSegV = segment("gear", "Settings", "Settings")
        settingsSegV.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        settingsSeg = settingsSegV
        pill.addView(settingsSegV, lp(0, WRAP, 1f))
        barWrap.addView(pill, FrameLayout.LayoutParams(MATCH, dp(78), Gravity.BOTTOM))
        // centre column: raised 3D round button, then status / live speed / Usage under it
        val center = LinearLayout(this)
        center.orientation = LinearLayout.VERTICAL
        center.gravity = Gravity.CENTER_HORIZONTAL
        center.clipChildren = false; center.clipToPadding = false
        fab = LinearLayout(this)
        fab.orientation = LinearLayout.VERTICAL
        fab.gravity = Gravity.CENTER
        fab.contentDescription = "Connect"
        fab.background = fab3d(C.deep)
        fab.elevation = dp(12).toFloat()
        fabIcon = Ico(this, "plane"); fabIcon.color = C.onAccent
        fab.addView(fabIcon, lp(dp(30), dp(30)))
        fabSpin = label("◌", 26f, C.onAccent, true)
        fabSpin.gravity = Gravity.CENTER
        fabSpin.visibility = View.GONE
        fab.addView(fabSpin, lp(dp(30), dp(30)))
        fabLabel = label("START", 11f, C.onAccent, true)
        fabLabel.gravity = Gravity.CENTER
        fabLabel.letterSpacing = 0.12f
        fab.addView(fabLabel)
        val fabWrap = FrameLayout(this)
        fabWrap.clipChildren = false; fabWrap.clipToPadding = false
        fabRing = SpinRingView(this)
        fabRing.visibility = View.GONE
        fabWrap.addView(fabRing, FrameLayout.LayoutParams(dp(88), dp(88), Gravity.CENTER))
        fabWrap.addView(fab, FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER))
        center.addView(fabWrap, lp(dp(88), dp(88)))
        status = label("Not connected", 11.5f, C.onAccent, true)
        status.gravity = Gravity.CENTER
        status.maxLines = 1; status.ellipsize = TextUtils.TruncateAt.END
        center.addView(status, lp(MATCH, WRAP).also { it.topMargin = dp(3) })
        pillSpeed = label("Tap to connect", 10.5f, 0xE6FFFFFF.toInt(), true)
        pillSpeed.gravity = Gravity.CENTER
        pillSpeed.maxLines = 1; pillSpeed.ellipsize = TextUtils.TruncateAt.END
        center.addView(pillSpeed, lp(MATCH, WRAP))
        pillUsage = label("", 9.5f, 0xCCFFFFFF.toInt())
        pillUsage.gravity = Gravity.CENTER
        pillUsage.maxLines = 1; pillUsage.ellipsize = TextUtils.TruncateAt.END
        center.addView(pillUsage, lp(MATCH, WRAP))
        // only the round button itself is tappable, so Logs/Speedtest beside it never get blocked
        fab.setOnClickListener { toggle() }
        fab.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    fab.animate().scaleX(0.92f).scaleY(0.92f).translationY(dp(2).toFloat()).setDuration(90).start()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    fab.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(180)
                        .setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
            }
            false
        }
        barWrap.addView(center, FrameLayout.LayoutParams(dp(176), WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        root.addView(barWrap, lp(MATCH, dp(138)).also { it.setMargins(dp(12), dp(2), dp(12), dp(12)) })
        drawSegments()
        barWrap.enterAnim()

        // 🎮 Game mode stays floating above the bar's right end (speed test is in the bar now)
        val gm = label("🎮", 19f, C.text, true)
        gm.gravity = Gravity.CENTER
        gm.elevation = dp(8).toFloat()
        gm.contentDescription = "Game mode"
        gm.setOnClickListener { gameTap() }
        gm.setOnLongClickListener { gameInfo(); true }
        gameBtn = gm
        frame.addView(gm, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.END).also { it.setMargins(0, 0, dp(24), dp(162)) })
        drawGame()
        frameRef = frame
        // overlay pages stop above the bottom bar so Home always stays visible/tappable
        logsOverlay?.let { frame.addView(it, FrameLayout.LayoutParams(MATCH, MATCH).also { p -> p.bottomMargin = dp(152) }) }

        drawerView = buildDrawer(frame)
        frame.safeArea()
        setContentView(frame)
        Core.live = Store.flag(this, "live", false)
        drawLive()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
        if (savedInstanceState == null) handleIntent(intent)   // a recreate must not re-ask/re-import the launch link
    }

    private var pager: ViewPager2? = null
    private var gameBtn: TextView? = null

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
        AlertDialog.Builder(this).setTitle("🎮 Game mode").setMessage(
            "Low ping first, for PUBG, Free Fire, COD…\n\n• Mux off (game packets never wait behind downloads)\n• Fragment off\n• UDP never blocked\n• Smaller packets (MTU 1400)\n• Live ping on the main screen\n\nBest: WireGuard, Hysteria2, UDP Custom. Good: VLESS, VMess, Trojan, Shadowsocks. SSH over DNS can not carry games.\n\nTurning it off brings back your own settings.")
            .setPositiveButton("OK", null).show()
    }

    private fun drawGame() {
        val b = gameBtn ?: return
        val on = Core.game(this)
        b.background = fabBg(if (on) C.amber else C.card, if (on) C.amber else C.line)
        b.alpha = if (on) 1f else 0.9f
    }
    private var liveBtn: TextView? = null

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
        b.setTextColor(if (Core.live) C.onAccent else C.amber)
        b.background = box(if (Core.live) C.amber else (C.amber and 0x00FFFFFF) or 0x22000000, dp(18).toFloat())
    }
    private var drawerView: FrameLayout? = null
    private val errs = HashMap<String, String>()
    private val geoCodes = HashMap<String, String?>()   // host -> country code (null = asked, unknown)
    private val geoBusy = HashSet<String>()             // hosts with a lookup already running

    private fun ico(kind: String, go: () -> Unit): View {
        val v = Ico(this, kind)
        v.background = press(0x00000000, dp(20).toFloat())
        v.setOnClickListener { go() }
        v.layoutParams = lp(dp(44), dp(44))
        return v
    }

    /** A menu row: line icon + text (used by the ⋮ menu and the side menu). */
    private fun menuRow(kind: String, t: String, sub: String = "", tint: Int = C.accent, go: () -> Unit): View {
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPadding(dp(14), dp(10), dp(18), dp(10))
        r.background = press(0x00000000, dp(10).toFloat())
        val ib = FrameLayout(this)
        ib.background = box((tint and 0x00FFFFFF) or 0x22000000, dp(10).toFloat())
        val ic = Ico(this, kind); ic.color = tint
        ib.addView(ic, FrameLayout.LayoutParams(dp(34), dp(34)))
        r.addView(ib, lp(dp(34), dp(34)))
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(14), 0, 0, 0)
        c.addView(label(t, 15f, C.text))
        if (sub.isNotEmpty()) c.addView(label(sub, 11f, C.muted))
        r.addView(c, lp(0, WRAP, 1f))
        r.setOnClickListener { go() }
        return r
    }

    /** ⋮ menu (top right): rounded card with icons. */
    private fun moreMenu(anchor: View) {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = glass(C.card, dp(18).toFloat(), C.line, 1)
        col.elevation = dp(12).toFloat()
        col.setPadding(dp(6), dp(6), dp(6), dp(6))
        val pw = android.widget.PopupWindow(col, dp(250), WRAP, true)
        fun add(k: String, t: String, tint: Int = C.accent, go: () -> Unit) = col.addView(menuRow(k, t, "", tint) { pw.dismiss(); go() }, lp(MATCH, WRAP))
        val g = Store.groups(this).firstOrNull { it.id == Store.tab && it.id != "default" }
        add("bolt", "Ping all", C.green) { pingAll() }
        add("sort", "Sort by ping") { sortByPing() }
        if (g != null) add("refresh", "Update subscription") { update(g) }
        add("link", "Add subscription") { addSub() }
        add("log", "Import from file") { openFile.launch(arrayOf("*/*")) }
        add("share", "Export this tab to file") {
            val lines = list.filter { it.node?.locked != true && !Lock.isLockedLink(it.link) }.mapNotNull { it.node?.toLink() ?: it.link }   // locked configs are never exported (by node or by raw link)
            if (lines.isEmpty()) toast("Nothing to export here") else saveText(Store.groups(this).firstOrNull { it.id == Store.tab }?.name ?: "configs", lines.joinToString("\n"))
        }
        add("trash", "Delete configs that failed", C.red) { deleteFailed() }
        pw.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        pw.elevation = dp(12).toFloat()
        pw.animationStyle = android.R.style.Animation_Dialog
        pw.showAsDropDown(anchor, -dp(206), -dp(4))
    }

    private fun sortByPing() {
        val all = Store.profiles(this)
        val mine = all.filter { it.group == Store.tab }.sortedBy { if (it.ping > 0) it.ping else Int.MAX_VALUE }
        Store.saveProfiles(this, all.filter { it.group != Store.tab } + mine)
        reload()
    }

    private fun deleteFailed() {
        val bad = list.filter { it.ping == 0 || errs.containsKey(it.id) }
        if (bad.isEmpty()) { toast("Run Ping all first"); return }
        AlertDialog.Builder(this).setMessage("Delete " + bad.size + " config(s) that failed the ping test?").setPositiveButton("Delete") { _, _ ->
            val ids = bad.map { it.id }.toSet()
            Store.saveProfiles(this, Store.profiles(this).filter { it.id !in ids }); reload()
        }.setNegativeButton("Cancel", null).show()
    }

    /** Side menu from the left: header card (status + selected config), then rows with icons. */
    private var drawerHead: LinearLayout? = null
    private fun buildDrawer(frame: FrameLayout): FrameLayout {
        val over = FrameLayout(this)
        over.setBackgroundColor(0x99000000.toInt())
        over.visibility = View.GONE
        over.setOnClickListener { drawer(false) }
        val panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        val pbg = android.graphics.drawable.GradientDrawable().also { it.colors = intArrayOf(C.card, C.bg); val r = dp(22).toFloat(); it.cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f) }
        panel.background = pbg
        panel.isClickable = true
        panel.elevation = dp(16).toFloat()
        panel.setPadding(dp(12), dp(34), dp(12), dp(16))
        val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }

        // header
        val head = LinearLayout(this)
        head.orientation = LinearLayout.VERTICAL
        head.background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(C.deep, C.accent)).also { it.cornerRadius = dp(18).toFloat() }
        head.setPadding(dp(16), dp(16), dp(16), dp(16))
        val hr = LinearLayout(this)
        hr.gravity = Gravity.CENTER_VERTICAL
        val logo = ImageView(this)
        logo.setImageResource(R.drawable.logo)   // rounded-square vector; no extra chip/padding (that made square corners stick out)
        logo.scaleType = ImageView.ScaleType.FIT_CENTER
        logo.contentDescription = "ReX VPN"
        hr.addView(logo, lp(dp(46), dp(46)))
        val tc = LinearLayout(this)
        tc.orientation = LinearLayout.VERTICAL
        tc.setPadding(dp(12), 0, 0, 0)
        tc.addView(label("ReX VPN", 19f, C.onAccent, true))
        tc.addView(label("v$v", 12f, 0xCCFFFFFF.toInt()))
        hr.addView(tc, lp(0, WRAP, 1f))
        head.addView(hr)
        val st = LinearLayout(this)
        st.orientation = LinearLayout.VERTICAL
        st.background = box(0x26FFFFFF, dp(12).toFloat())
        st.setPadding(dp(12), dp(9), dp(12), dp(9))
        head.addView(st, lp(MATCH, WRAP).also { it.topMargin = dp(14) })
        drawerHead = st
        panel.addView(head, lp(MATCH, WRAP))

        val items = LinearLayout(this)
        items.orientation = LinearLayout.VERTICAL
        items.setPadding(0, dp(10), 0, 0)
        fun item(k: String, t: String, sub: String = "", tint: Int = C.accent, go: () -> Unit) = items.addView(menuRow(k, t, sub, tint) { drawer(false); go() }, lp(MATCH, WRAP))
        fun sec(t: String) = items.addView(label(t.uppercase(), 11f, C.muted, true).also { it.setPadding(dp(16), dp(12), 0, dp(4)); it.letterSpacing = 0.08f })
        sec("Configs")
        item("plus", "Add config") { addMenu() }
        item("link", "Add subscription") { addSub() }
        item("bolt", "Ping all", "Real delay through each config", C.green) { pingAll() }
        sec("Tools")
        item("globe", "IP + DNS leak test", "Public IP, country, ISP and DNS check") { myIp() }
        item("gauge", "Speed test", "Ping, jitter, download and upload", C.green) { speedTest() }
        item("tile", "Add quick toggle", "Connect from the quick panel") { QuickTile.askAdd(this) { toast(it) } }
        item("log", "Logs") { showLogs(true) }
        item("id", "My device ID", "For configs locked to this phone") { showDeviceId() }
        sec("App")
        item(if (C.light) "moon" else "sun", if (C.light) "Dark theme" else "Light theme") { Store.setFlag(this, "light", !C.light); recreate() }
        item("globe", "Rules", "Block ads / torrent, sites direct or through the VPN") { startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", "rules")) }
        item("gear", "Settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        item("info", "About") {
            AlertDialog.Builder(this).setTitle("ReX VPN $v")
                .setMessage("A simple VPN client for your own servers (ReXUI and any V2Ray panel).\nOpen source: github.com/chaliraza777/ReXVPN")
                .setPositiveButton("OK", null).show()
        }
        val sv = android.widget.ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(items)
        panel.addView(sv, lp(MATCH, 0, 1f))
        panel.addView(label("For your own servers only", 11f, C.muted).also { it.gravity = Gravity.CENTER; it.setPadding(0, dp(8), 0, 0) }, lp(MATCH, WRAP))
        over.addView(panel, FrameLayout.LayoutParams(dp(300), MATCH, Gravity.START))
        frame.addView(over, FrameLayout.LayoutParams(MATCH, MATCH))
        return over
    }

    private fun drawHead() {
        val st = drawerHead ?: return
        st.removeAllViews()
        val n = selectedProfile?.node
        val (t, col) = when (Core.state) { Core.ON -> "● Connected" to 0xFF7CF5BE.toInt(); Core.CONNECTING -> "● Connecting…" to 0xFFFFD98A.toInt(); Core.BLOCKED -> "🛡 Blocked · kill switch" to 0xFFF0B44C.toInt(); else -> "○ Not connected" to C.onAccent }
        st.addView(label(t, 13f, col, true))
        st.addView(label(n?.name?.ifEmpty { "No name" } ?: "No config selected", 13f, C.onAccent).also { it.maxLines = 1; it.ellipsize = TextUtils.TruncateAt.END })
        if (n != null) st.addView(label(n.label + (if (Core.state == Core.ON) "  ·  " + Store.size(Core.sessRx + Core.sessTx) else ""), 11f, 0xCCFFFFFF.toInt()))
    }

    private fun drawer(open: Boolean) {
        val o = drawerView ?: return
        val panel = o.getChildAt(0)
        if (open) {
            drawHead()
            o.visibility = View.VISIBLE
            panel.translationX = -dp(300).toFloat()
            panel.animate().translationX(0f).setDuration(180).start()
            o.alpha = 0f; o.animate().alpha(1f).setDuration(180).start()
        } else {
            panel.animate().translationX(-dp(300).toFloat()).setDuration(160).start()
            o.animate().alpha(0f).setDuration(160).withEndAction { o.visibility = View.GONE }.start()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawerView?.visibility == View.VISIBLE) { drawer(false); return }
        if (speedVisible) { closeSpeed(); return }
        if (logsVisible) { showLogs(false); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }
    private val onCore: () -> Unit = {
        drawState()
        // Coalesce log redraws: only while logs are on screen, at most every ~200 ms.
        // Hidden logs cost nothing; the snapshot refreshes when the overlay opens.
        if (logsVisible) {
            val now = System.currentTimeMillis()
            if (now - lastLogNotify >= 200) { lastLogNotify = now; logAd.refresh() }
            else if (!logPending) { logPending = true; ui.postDelayed(logFlush, 200 - (now - lastLogNotify)) }
        }
    }

    override fun onResume() { super.onResume(); Core.listen(onCore); reload(); drawState(); ui.post(tick); drawGame(); autoUsage() }

    /** Data used / limit / days left from the panel, refreshed quietly (configs are not touched). */
    private fun autoUsage() {
        val now = System.currentTimeMillis()
        val due = Store.groups(this).filter { it.id != "default" && it.url.isNotEmpty() && now - (Store.str(this, "usage_at_" + it.id, "0").toLongOrNull() ?: 0) > 30 * 60_000L }
        if (due.isEmpty()) return
        due.forEach { Store.setStr(this, "usage_at_" + it.id, now.toString()) }
        pool.execute {
            for (g in due) {   // one at a time: Core.subInfo holds the last answer
                val info = try { synchronized(Core) { Core.fetchSub(g.url, g.pin); Core.subInfo } }
                    catch (e: Core.CertConfirm) { runOnUiThread { if (!isFinishing) toast("Panel certificate changed for " + g.name + " — refresh the subscription to confirm it") }; null }
                    catch (e: Throwable) { null } ?: continue
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    val gs = Store.groups(this); gs.firstOrNull { it.id == g.id }?.let { x -> x.up = info[0]; x.down = info[1]; x.total = info[2]; x.expire = info[3] }
                    Store.saveGroups(this, gs)
                    drawSubCard(gs.firstOrNull { it.id == g.id })
                }
            }
        }
    }
    override fun onPause() { super.onPause(); Core.unlisten(onCore); ui.removeCallbacks(tick); ui.removeCallbacks(logFlush); logPending = false }
    override fun onDestroy() {
        // app cleared/closed while disconnected: logs go with it (never while connected)
        if (isFinishing && Core.shouldClearLogsOnTaskRemoved(Core.state)) Core.clearLogs()
        super.onDestroy(); pool.shutdownNow()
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
            CONNECT, TOGGLE, PING -> {
                val act = i.action
                val run = {
                    when (act) {
                        CONNECT -> if (Core.state == Core.OFF) toggle()
                        TOGGLE -> toggle()
                        else -> ui.postDelayed({ pingAll() }, 300)
                    }
                }
                if (i.getStringExtra("rx_token") == Store.internalToken(this)) run()
                else AlertDialog.Builder(this).setTitle("ReX VPN")
                    .setMessage(if (act == PING) "Ping all configs?" else if (Core.state == Core.OFF) "Connect the VPN?" else "Disconnect the VPN?")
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
        AlertDialog.Builder(this).setTitle("Add " + nodes.size + " config(s)?")
            .setMessage(what + "\n\nOnly add configs from a server you own or trust: your traffic will go through it.")
            .setPositiveButton("Add") { _, _ -> importText(s) }.setNegativeButton("Cancel", null).show()
    }

    /** Read at most [max] bytes (a huge shared file must not OOM the app). */
    private fun readCapped(i: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536)
        while (out.size() < max) { val k = i.read(buf, 0, minOf(buf.size, max - out.size())); if (k < 0) break; out.write(buf, 0, k) }
        return out.toByteArray()
    }

    private fun confirmFile(u: android.net.Uri) {
        val t = try { contentResolver.openInputStream(u)?.use { String(readCapped(it, 2_000_000), Charsets.UTF_8) } } catch (e: Exception) { null }
        if (t.isNullOrBlank()) { toast("Could not read the file"); return }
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
            v.background = box(C.accent, dp(3).toFloat())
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
            val grp = Store.groups(this).firstOrNull { it.id == g.id && it.id != "default" }
            if (grp != null) update(grp) else { pingAll(); swipe.isRefreshing = false }
        }
        frame.addView(swipe, FrameLayout.LayoutParams(MATCH, MATCH))
        frame.addView(empty, FrameLayout.LayoutParams(MATCH, WRAP))
        col.addView(frame, lp(MATCH, 0, 1f))
        return Page(g.id, col, ad, empty, swipe, card)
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
        if (speedVisible) closeSpeed()
        if (logsVisible) showLogs(false)
        selectTab("default", true)
        drawSegments()
    }

    /** Logs overlay page in/out (slide + fade); capsule stays visible below it. */
    private fun showLogs(show: Boolean) {
        val o = logsOverlay ?: return
        if (show && speedVisible) closeSpeed()
        if (show) {
            logsVisible = true
            logAd.refresh()   // one snapshot on open; live updates are coalesced in onCore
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

    /** Bottom-bar items: clean line icons, active one in accent, rest muted. */
    private fun drawSegments() {
        fun style(seg: LinearLayout?, active: Boolean) {
            seg ?: return
            val col = if (active) C.onAccent else 0xB3FFFFFF.toInt()
            (seg.getChildAt(0) as? Ico)?.color = col
            (seg.getChildAt(1) as? TextView)?.setTextColor(col)
            seg.background = press(if (active) 0x33FFFFFF else 0x00000000, dp(24).toFloat())
        }
        style(homeSeg, !logsVisible && !speedVisible)
        style(logsSeg, logsVisible)
        style(speedSeg, speedVisible)
        style(settingsSeg, false)
    }

    /** Restyle cached tab chips for the current selection (no rebuild, no reload). */
    private fun restyleTabs() {
        for ((id, chip) in tabChips) {
            val on = id == Store.tab
            chip.setTextColor(if (on) C.onAccent else C.text)
            chip.typeface = if (on) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            chip.background = press(if (on) C.accent else C.card, dp(16).toFloat(), if (on) C.accent else C.line, 1)
        }
        // keep the selected chip on screen when swiping pages
        val chip = tabChips[Store.tab] ?: return
        val hs = tabsScroll ?: return
        hs.post {
            if (chip.left < hs.scrollX || chip.right > hs.scrollX + hs.width)
                hs.smoothScrollTo((chip.left - dp(12)).coerceAtLeast(0), 0)
        }
    }

    private fun reload() {
        refreshSelected()
        lastListState = ""   // selection may have been renamed/edited elsewhere: let drawState redraw once
        val groups = Store.groups(this)
        if (groups.none { it.id == Store.tab }) Store.tab = "default"
        Store.setStr(this, "tab", Store.tab)
        // Rebuild pager pages only when the group set changes (add/delete subscription),
        // never on ordinary reloads — rebuilding mid-swipe was the old splash.
        if (groups.map { it.id } != pageGroups.map { it.id }) {
            pageGroups = groups
            pageViews.clear()
            for (g in groups) pageViews[g.id] = buildPage(g)
            pager?.adapter?.notifyDataSetChanged()
            // dots: one per subscription page, fixed size, scaled not resized
            dotsRow.removeAllViews()
            val ds = ArrayList<View>()
            for (i in groups.indices) {
                val d = View(this)
                d.background = box(C.accent, dp(3).toFloat())
                dotsRow.addView(d, lp(dp(6), dp(6)).also { if (i < groups.size - 1) it.marginEnd = dp(14) })
                ds.add(d)
            }
            dots = ds
            val at = groups.indexOfFirst { it.id == Store.tab }.coerceAtLeast(0)
            pager?.setCurrentItem(at, false)
            drawDots(at)
        } else {
            pageGroups = groups   // fresh usage figures, same pages
        }
        // Tab chips: rebuild only when the group set/names change; selection just restyles.
        val chipKey = groups.joinToString("|") { it.id + ":" + it.name }
        if (chipKey != tabChipKey) {
            tabChipKey = chipKey
            tabs.removeAllViews(); tabChips.clear()
            val add = label("＋", 18f, C.onAccent, true)
            add.gravity = Gravity.CENTER
            add.background = press(C.accent, dp(12).toFloat())
            add.setOnClickListener { addSub() }
            tabs.addView(add, lp(dp(36), dp(36)).also { it.marginEnd = dp(8) })
            for (g in groups) {
                val c = chip(g.name, g.id == Store.tab)
                c.setOnClickListener { selectTab(g.id, true) }
                c.setOnLongClickListener { groupMenu(g); true }
                tabChips[g.id] = c
                tabs.addView(c, lp(WRAP, WRAP).also { it.marginEnd = dp(6) })
            }
        }
        restyleTabs()
        val all = Store.profiles(this)   // decrypted once here; rows/cards use the caches below
        groupLists.clear(); groupUsed.clear()
        for (g in groups) {
            val mine = all.filter { it.group == g.id }
            groupLists[g.id] = mine
            groupUsed[g.id] = mine.sumOf { it.used }
        }
        list = groupLists[Store.tab] ?: listOf()
        for (g in groups) {
            drawSubCard(g)
            val page = pageViews[g.id] ?: continue
            val mine = groupLists[g.id] ?: listOf()
            page.empty.text = if (mine.isEmpty()) (if (g.id == "default") "No configs yet.\n\nCopy a link (vless, vmess, trojan, ss, hysteria2, wireguard, rexssh, UDP Custom) or a WireGuard file and tap 📋,\nscan a QR (▦), or add a subscription with ＋." else "This subscription is empty. Long press its tab to update it.") else ""
            page.empty.visibility = if (mine.isEmpty()) View.VISIBLE else View.GONE
        }
        notifyLists()
    }

    /** A round gradient background for the connect button, with a soft ring. background for the connect button, with a soft ring. */
    private fun fabBg(a: Int, b: Int): android.graphics.drawable.GradientDrawable {
        val g = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(a, b))
        g.shape = android.graphics.drawable.GradientDrawable.OVAL
        g.setStroke(dp(3), 0x33FFFFFF)
        return g
    }

    /** 3D connect button: dark base edge (bottom), glossy gradient body, top highlight. */
    private fun fab3d(base: Int): android.graphics.drawable.LayerDrawable {
        fun shade(c: Int, f: Float): Int {
            fun ch(v: Int) = (v * f).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (ch((c shr 16) and 0xFF) shl 16) or (ch((c shr 8) and 0xFF) shl 8) or ch(c and 0xFF)
        }
        fun oval(colors: IntArray, stroke: Int = 0): android.graphics.drawable.GradientDrawable {
            val g = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, colors)
            g.shape = android.graphics.drawable.GradientDrawable.OVAL
            if (stroke != 0) g.setStroke(dp(1), stroke)
            return g
        }
        val edge = oval(intArrayOf(shade(base, 0.55f), shade(base, 0.4f)))
        val body = oval(intArrayOf(shade(base, 1.25f), base, shade(base, 0.78f)), 0x66FFFFFF)
        val shine = oval(intArrayOf(0x8CFFFFFF.toInt(), 0x00FFFFFF))
        val layers = android.graphics.drawable.LayerDrawable(arrayOf(edge, body, shine))
        layers.setLayerInset(0, 0, dp(4), 0, 0)                    // dark rim peeking out at the bottom
        layers.setLayerInset(1, 0, 0, 0, dp(4))
        layers.setLayerInset(2, dp(9), dp(5), dp(9), dp(30))       // glossy highlight cap
        return layers
    }

    private fun drawState(force: Boolean = false) {
        // Runs on every core/log event: bail out cheaply when nothing visible changed
        // (no Store.selected decrypt, no row rebuild, no spinner restart per log line).
        val listKey = Core.state.toString() + "|" + (selectedId ?: "")
        if (!force && listKey == lastListState) return
        lastListState = listKey
        notifyLists()
        // bar keeps brand purple in every state; only the round button changes colour
        if (::pill.isInitialized && pillColor != C.accent) {
            pill.morphBg(pillColor, C.accent, dp(36).toFloat()); pillColor = C.accent
        }
        fabRing.mode = when (Core.state) { Core.CONNECTING -> 1; Core.ON -> 2; else -> 0 }
        fabSpin.animate().cancel(); fabSpin.rotation = 0f
        fab.animate().cancel(); fab.scaleX = 1f; fab.scaleY = 1f; fab.translationY = 0f
        fab.background = fab3d(when (Core.state) {
            Core.ON -> 0xFF16A34A.toInt(); Core.CONNECTING -> 0xFFF59E0B.toInt()
            Core.BLOCKED -> 0xFFDC2626.toInt(); else -> C.deep
        })
        val connecting = Core.state == Core.CONNECTING
        fabIcon.visibility = if (connecting) View.GONE else View.VISIBLE
        fabSpin.visibility = if (connecting) View.VISIBLE else View.GONE
        when (Core.state) {
            Core.OFF -> {
                fabLabel.text = "START"; fab.contentDescription = "Connect"
                val n = selectedProfile?.node
                status.text = "Not connected"
                pillSpeed.text = "Tap to connect"
                pillUsage.text = n?.name?.takeIf { it.isNotEmpty() } ?: (n?.label ?: "")
            }
            Core.CONNECTING -> {
                fabLabel.text = "STOP"; fab.contentDescription = "Connecting, tap to stop"
                fabSpin.animate().rotationBy(3600f).setDuration(9000)
                    .setInterpolator(android.view.animation.LinearInterpolator())
                    .withEndAction { if (Core.state == Core.CONNECTING) drawState(true) }.start()
                status.text = "Connecting…"
                pillSpeed.text = Core.name
                pillUsage.text = ""
            }
            Core.BLOCKED -> {
                fabLabel.text = "STOP"; fab.contentDescription = "Disconnect and restore internet"
                status.text = "🛡 Blocked · kill switch"
                pillSpeed.text = "Internet blocked — no leak"
                pillUsage.text = "Tap STOP to disconnect"
            }
            else -> { fabLabel.text = "STOP"; fab.contentDescription = "Disconnect" }
        }
        if (drawerView?.visibility == View.VISIBLE) drawHead()
        drawLive()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (Core.state == Core.ON) {
                val s = (System.currentTimeMillis() - Core.since) / 1000
                val pg = if (Core.live || Core.game(this@MainActivity)) "   · " + (if (Core.livePing > 0) "${Core.livePing} ms" else "ping…") else ""
                status.text = "● Connected · " + fmtElapsed(s) + pg
                pillSpeed.text = speedLine(Core.rxSpeed, Core.txSpeed)
                pillUsage.text = usageLine(Core.sessRx, Core.sessTx)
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

    private fun go() { TunService.start(this) }   // stay on the main page; logs via the capsule Logs segment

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

    private fun importText(t: String) {
        val s = t.trim()
        if ((s.startsWith("http://") && Node.parse(s) == null) || s.startsWith("https://")) { addSub(s); return }
        val nodes = Node.parseMany(s)
        if (nodes.isEmpty()) { toast("No config found (vless, vmess, trojan, ss, hysteria2, wireguard, .ovpn)"); return }
        val g = "default"
        Store.add(this, g, nodes)
        Store.tab = g
        Core.log("Imported " + nodes.size + " config(s)")
        toast("Added " + nodes.size)
        reload()
        if (nodes.size == 1 && nodes[0].type == "ovpn") { Store.profiles(this).lastOrNull()?.let { Store.select(this, it.id) }; refreshSelected(); toast("OpenVPN config added: tap ▶ to connect"); notifyLists() }
        else if (nodes.size == 1 && nodes[0].locked) lockInfo(nodes[0])
        else if (nodes.size == 1) Store.profiles(this).lastOrNull()?.let { startActivity(Intent(this, EditActivity::class.java).putExtra("id", it.id)) }
    }

    private fun scanQr() {
        scan.launch(ScanOptions().setPrompt("Scan a config or subscription QR").setBeepEnabled(false).setOrientationLocked(true).setCaptureActivity(Scan::class.java))
    }

    private fun addMenu() {
        sheet("Add config", listOf(
            Item("link", "Add subscription") { addSub() },
            Item("paste", "Import from clipboard") { importClipboard() },
            Item("qr", "Scan QR code") { scanQr() },
            Item("log", "Import from file") { openFile.launch(arrayOf("*/*")) },
            Item("edit", "Add manual config", C.accent) { manual("vless") },
        ))
    }

    private fun manual(type: String) { startActivity(Intent(this, EditActivity::class.java).putExtra("type", type).putExtra("group", "default")) }

    private fun addSub(url0: String = "") {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        val nm = input("Name (for example Greencloud)")
        val url = input("Subscription link (https://…/sub/…)", url0, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        box.addView(nm)
        box.addView(url, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
        AlertDialog.Builder(this).setTitle("Add subscription").setView(box)
            .setPositiveButton("Add") { _, _ ->
                val u = url.text.toString().trim()
                if (!u.startsWith("https://")) { toast("The link must start with https://"); return@setPositiveButton }
                val g = Group(UUID.randomUUID().toString(), nm.text.toString().trim().ifEmpty { try { java.net.URL(u).host.substringBefore('.') } catch (e: Exception) { "Sub" } }, u)
                val gs = Store.groups(this); gs.add(g); Store.saveGroups(this, gs)
                Store.tab = g.id
                reload()
                update(g)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun update(g: Group) {
        Core.log("Updating " + g.name + "…")
        toast("Updating " + g.name + "…")
        pool.execute {
            var info: LongArray? = null
            var certPin: String? = null
            val r = try { synchronized(Core) { Core.fetchSub(g.url, g.pin).also { info = Core.subInfo } } }
                catch (e: Core.CertConfirm) { certPin = e.pin; null to "certificate" }
                catch (e: Throwable) { null to (e.message ?: "error") }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                pageViews.values.forEach { it.swipe.isRefreshing = false }
                if (certPin != null) {
                    val fp = certPin!!
                    AlertDialog.Builder(this).setTitle("Trust this panel certificate?")
                        .setMessage(g.name + " uses a self-signed certificate.\n\nSHA-256 fingerprint:\n" + fp.chunked(8).joinToString(" ") +
                            "\n\nOnly trust it if this is your own panel and the fingerprint matches the one on your server. " +
                            "If you trust it, it is pinned: a different certificate later will be refused.")
                        .setPositiveButton("Trust and update") { _, _ ->
                            val gs = Store.groups(this); gs.firstOrNull { it.id == g.id }?.pin = fp; Store.saveGroups(this, gs)
                            g.pin = fp
                            Core.log("Pinned the panel certificate of " + g.name + " (confirmed by you)")
                            update(g)
                        }.setNegativeButton("Cancel", null).show()
                    return@runOnUiThread
                }
                val nodes = r.first
                if (nodes == null) { Core.log("Update failed: " + r.second); toast("Update failed: " + r.second); return@runOnUiThread }
                if (g.pin.isEmpty() && r.second.isNotEmpty()) {
                    val gs = Store.groups(this); gs.firstOrNull { it.id == g.id }?.pin = r.second; Store.saveGroups(this, gs)
                    Core.log("Saved the panel certificate of " + g.name)
                }
                info?.let { u ->
                    val gs = Store.groups(this); gs.firstOrNull { it.id == g.id }?.let { x -> x.up = u[0]; x.down = u[1]; x.total = u[2]; x.expire = u[3] }; Store.saveGroups(this, gs)
                }
                val l = Store.profiles(this).filter { it.group != g.id }.toMutableList()
                Store.saveProfiles(this, l)
                Store.add(this, g.id, nodes)
                Core.log(g.name + ": " + nodes.size + " config(s)")
                toast(g.name + ": " + nodes.size + " config(s)")
                reload()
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
        val dlg = AlertDialog.Builder(this).setTitle("Edit subscription").setView(box)
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val u = url.text.toString().trim()
                if (!Store.validSubUrl(u)) { toast("Write a valid subscription link (https://…)"); return@setOnClickListener }
                val linkChanged = u != g0.url
                val gs = Store.groups(this)
                val g = Store.editGroup(gs, g0.id, nm.text.toString(), u)
                if (g == null) { toast("Could not save: subscription not found"); dlg.dismiss(); return@setOnClickListener }
                Store.saveGroups(this, gs)
                if (linkChanged) Store.setStr(this, "usage_at_" + g.id, "0")   // usage figures belong to the old link; refresh them
                dlg.dismiss()
                reload()
                if (linkChanged) AlertDialog.Builder(this).setTitle("Link changed")
                    .setMessage("Update " + g.name + " from the new link now? Its configs stay until the update succeeds.")
                    .setPositiveButton("Update now") { _, _ -> update(g) }
                    .setNegativeButton("Later", null).show()
                else toast("Saved")
            }
        }
        dlg.show()
    }

    private fun groupMenu(g: Group) {
        if (g.id == "default") return
        sheet(g.name, listOf(
            Item("refresh", "Update") { update(g) },
            Item("edit", "Edit") { editSub(g) },
            Item("copy", "Copy link") { copyText(g.url) },
            Item("trash", "Delete", C.red) {
                AlertDialog.Builder(this).setMessage("Delete " + g.name + " and its configs?").setPositiveButton("Delete") { _, _ ->
                    Store.saveGroups(this, Store.groups(this).filter { it.id != g.id })
                    Store.saveProfiles(this, Store.profiles(this).filter { it.group != g.id })
                    Store.tab = "default"; reload()
                }.setNegativeButton("Cancel", null).show()
            },
        ))
    }

    private fun pingAll() {
        val l = list
        if (l.isEmpty()) return
        Core.log("Ping test: " + l.size + " config(s)")
        for (p in l) {
            p.ping = -2
            errs.remove(p.id)
            pool.execute {
                // Pinging connects to the server, so a locked config's rules gate it exactly like connecting.
                val lk = p.node
                val lockedWhy = when {
                    Lock.isLockedLink(p.link) && lk?.lock == null -> "locked: " + (lk?.lockWhy?.ifEmpty { Lock.ORIGINAL_WHY } ?: Lock.ORIGINAL_WHY)
                    lk?.lock != null -> Lock.check(this, lk.lock!!)?.let { "locked: $it" }
                    else -> null
                }
                if (lockedWhy != null) {
                    runOnUiThread { errs[p.id] = lockedWhy; p.ping = 0; notifyLists() }
                    return@execute
                }
                val n = Core.pinned(this, p)
                val busy = Core.state == Core.ON && selectedId == p.id && n != null && Helper.needs(n)
                val (ms, why) = if (n == null) -1 to "bad link" else if (busy) Core.tunnelPing(this).let { it to (if (it > 0) "" else "timeout") } else Core.pingWhy(this, n)
                runOnUiThread {
                    if (ms <= 0) errs[p.id] = why.ifEmpty { "timeout" } else errs.remove(p.id)
                    val v = if (ms > 0) ms else 0   // 0 = failed (kept), -1 = not tested
                    synchronized(Store) { val all = Store.profiles(this); all.firstOrNull { it.id == p.id }?.ping = v; Store.saveProfiles(this, all) }
                    p.ping = v; notifyLists()
                }
            }
        }
        notifyLists()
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
            sheet(n.name, listOf(
                Item("log", "Save as .ovpn file") { pendingSave = n.extra; saveFile.launch(n.name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "config" } + ".ovpn") },
                Item("share", "Share link") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), null)) },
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

    private fun lockInfo(n: Node) {
        val o = n.lock ?: run {
            AlertDialog.Builder(this).setTitle("🔒 " + n.name.ifEmpty { "Locked config" })
                .setMessage(n.lockWhy.ifEmpty { Lock.ORIGINAL_WHY } + ". Its server details stay sealed in this build.")
                .setPositiveButton("OK", null).show(); return
        }
        val t = Lock.rules(o).joinToString("\n") { "• $it" } + (if (o.optString("note").isNotEmpty()) "\n\nNote: " + o.optString("note") else "")
        AlertDialog.Builder(this).setTitle("🔒 " + n.name.ifEmpty { "Locked config" }).setMessage(t).setPositiveButton("OK", null).show()
    }

    private fun showDeviceId() {
        val id = Lock.deviceId(this)
        AlertDialog.Builder(this).setTitle("My device ID").setMessage(id + "\n\nSend this to the config owner if your config must be locked to this phone.")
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
            val b = android.widget.CheckBox(this); b.text = t; b.isChecked = on; b.setTextColor(C.text); b.textSize = 15f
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
        AlertDialog.Builder(this).setTitle("Export locked config").setView(sv)
            .setPositiveButton("Create") { _, _ ->
                if (hwB.isChecked && hw.text.isBlank()) { toast("Write the device ID, or untick Lock to device ID"); return@setPositiveButton }
                if (exB.isChecked && (days.text.toString().toIntOrNull() ?: 0) <= 0) { toast("Write the expiry in days (1 or more), or untick Set expiry"); return@setPositiveButton }
                val n = Node.parse(n0.toLink()) ?: return@setPositiveButton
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
            }.setNegativeButton("Cancel", null).show()
    }

    private fun showQr(t: String) {
        val bm = try { com.journeyapps.barcodescanner.BarcodeEncoder().encodeBitmap(t, com.google.zxing.BarcodeFormat.QR_CODE, 700, 700) } catch (e: Exception) { null }
            ?: run { toast("This config is too long for a QR code; copy or save it instead"); return }
        val iv = ImageView(this)
        iv.setImageBitmap(bm)
        iv.setBackgroundColor(-0x1)
        iv.setPadding(dp(12), dp(12), dp(12), dp(12))
        AlertDialog.Builder(this).setView(iv).setPositiveButton("OK", null).show()
    }

    /** IP + DNS leak test: public IP/country/ISP and the DNS actually used, with a verdict.
     *  Connected, the checks run through the tunnel (authenticated loopback SOCKS inbound)
     *  because this app itself is excluded from its own TUN; disconnected they show the
     *  real IP/DNS so the difference is visible. */
    private fun myIp() {
        val connected = Core.state == Core.ON
        val blocked = Core.state == Core.BLOCKED
        val viaTunnel = connected && Core.testProxyPort > 0 // OpenVPN has no test inbound; app traffic bypasses its own TUN
        toast("Checking IP + DNS…")
        pool.execute {
            val r = ToolsNet.leak(viaTunnel, Core.testProxyPort, Core.testProxyUser, Core.testProxyPass)
            // DNS servers on the active (VPN or underlying) network, as Android reports them
            val dnsServers = try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                val net = if (connected) cm.allNetworks.firstOrNull {
                    cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
                } ?: cm.activeNetwork else cm.activeNetwork
                cm.getLinkProperties(net)?.dnsServers?.mapNotNull { it.hostAddress } ?: listOf()
            } catch (e: Exception) { listOf<String>() }
            val sel = selectedProfile ?: Store.selected(this)
            val serverCode = sel?.let { flagCode(it, it.node) }
            val (vOk, vDetail) = ToolsNet.verdict(viaTunnel, r.countryCode, serverCode, dnsServers, Core.dns(this))
            val ok = vOk
            val detail = if (connected && !viaTunnel)
                "OpenVPN is connected, but this check could not run through the tunnel (the app bypasses its own VPN), so the IP above is the direct connection — not a leak verdict."
                else vDetail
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
                append(if (viaTunnel) "\n(Checked through the VPN tunnel.)" else if (connected) "" else "\n(VPN is off — this is your real connection.)")
            }
            runOnUiThread {
                if (!isFinishing) AlertDialog.Builder(this)
                    .setTitle(if (connected && !viaTunnel) "IP + DNS check" else if (ok) "✅ No leak detected" else "❌ Leak test")
                    .setMessage(msg).setPositiveButton("OK", null)
                    .setNeutralButton("Copy") { _, _ -> copyText(msg) }.show()
            }
        }
    }

    // ---- speed test page (internal full page over the content, capsule stays visible) ----
    private var speedOverlay: View? = null
    private var speedGauge: GaugeView? = null
    private var speedSub: TextView? = null
    private var speedChip: TextView? = null
    private var speedGoBox: LinearLayout? = null
    private var speedGaugeBox: LinearLayout? = null
    private var speedInfoV: TextView? = null
    private var speedServerV: TextView? = null
    private var speedHasResult = false
    private var speedPingV: TextView? = null
    private var speedJitterV: TextView? = null
    private var speedDownV: TextView? = null
    private var speedUpV: TextView? = null
    private var speedStartB: TextView? = null
    private var speedHistBox: LinearLayout? = null
    private var speedShareRow: LinearLayout? = null
    private var speedRunning = false
    @Volatile private var speedCancel = false
    private var speedGen = 0
    private var lastSpeedText = ""

    private fun speedTest() {
        if (logsVisible) showLogs(false)
        if (speedOverlay == null) {
            val page = buildSpeedPage()
            speedOverlay = page
            // stops above the bottom bar: Home there closes this page and returns to Default
            frameRef?.addView(page, FrameLayout.LayoutParams(MATCH, MATCH).also { it.bottomMargin = dp(152) })
            drawerView?.bringToFront()
        }
        val connected = Core.state == Core.ON
        val viaTunnel = connected && Core.testProxyPort > 0
        // connected-config chip on top (flag + name), like the reference design
        val code = selectedProfile?.let { flagCode(it, it.node) }
        speedChip?.text = if (connected) "🛡 " + Geo.flag(code) + "  " + Core.name
            else "VPN off — direct connection"
        speedSub?.text = if (viaTunnel) "Through the VPN tunnel"
            else if (connected) "OpenVPN: direct (app bypasses its own tunnel)" else "Direct connection"
        if (!speedRunning && !speedHasResult) showGoState()
        renderSpeedHistory()
        speedVisible = true
        val o = speedOverlay!!
        o.visibility = View.VISIBLE
        o.alpha = 0f; o.translationY = dp(32).toFloat()
        o.animate().alpha(1f).translationY(0f).setDuration(240)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        drawSegments()
        // exit identity through the same route the test uses: proves VPN egress on the page
        pool.execute {
            val ex = ToolsNet.exitInfo(viaTunnel, Core.testProxyPort, Core.testProxyUser, Core.testProxyPass)
            runOnUiThread {
                if (isFinishing || speedRunning) return@runOnUiThread
                if (ex.ip.isNotEmpty()) {
                    speedInfoV?.text = exitLine(ex.isp, ex.city, ex.country, ex.ip)
                    if (!speedHasResult) speedServerV?.text =
                        listOf(ex.isp, listOf(ex.city, ex.country).filter { it.isNotEmpty() }.joinToString(", "))
                            .filter { it.isNotEmpty() }.joinToString("\n")
                }
            }
        }
    }

    private fun exitLine(provider: String, city: String, country: String, ip: String): String {
        val where = listOf(city, country).filter { it.isNotEmpty() }.joinToString(", ")
        val lines = mutableListOf<String>()
        if (provider.isNotEmpty() || where.isNotEmpty())
            lines += "🌐 " + listOf(provider, where).filter { it.isNotEmpty() }.joinToString(" · ")
        if (ip.isNotEmpty()) lines += "Exit IP  " + ip
        return lines.joinToString("\n")
    }

    /** Start state: big GO circle, server/provider under it. */
    private fun showGoState() {
        speedGoBox?.visibility = View.VISIBLE
        speedGaugeBox?.visibility = View.GONE
        speedStartB?.visibility = View.GONE
    }

    /** Running/result state: gauge + PING/JITTER/DOWNLOAD/UPLOAD cards. */
    private fun showGaugeState() {
        speedGoBox?.visibility = View.GONE
        speedGaugeBox?.visibility = View.VISIBLE
        speedStartB?.visibility = View.VISIBLE
    }

    private fun closeSpeed() {
        if (speedRunning) {   // leaving the page cancels the test
            speedCancel = true
            speedStartB?.text = "Cancelling…"; speedStartB?.alpha = 0.6f
        }
        speedVisible = false
        speedOverlay?.let { o ->
            o.animate().alpha(0f).translationY(dp(32).toFloat()).setDuration(180)
                .withEndAction { if (!speedVisible) o.visibility = View.GONE }.start()
        }
        drawSegments()
    }

    private fun buildSpeedPage(): View {
        val page = LinearLayout(this)
        page.orientation = LinearLayout.VERTICAL
        page.background = pageBg()
        page.isClickable = true
        page.elevation = dp(10).toFloat()
        page.visibility = View.GONE
        val sv = android.widget.ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(20), dp(14), dp(20), dp(24))
        // header: back + gauge icon + title
        val head = LinearLayout(this)
        head.gravity = Gravity.CENTER_VERTICAL
        val back = label("←", 22f, C.text, true)
        back.gravity = Gravity.CENTER
        back.contentDescription = "Back"
        back.background = press(C.card, dp(20).toFloat(), C.line, 1)
        back.setOnClickListener { closeSpeed() }
        head.addView(back, lp(dp(42), dp(42)))
        val headIco = Ico(this, "gauge"); headIco.color = C.accent
        head.addView(headIco, lp(dp(34), dp(34)).also { it.marginStart = dp(10) })
        head.addView(label("Speed test", 20f, C.text, true).also { it.setPadding(dp(6), 0, 0, 0) }, lp(0, WRAP, 1f))
        col.addView(head)
        // connected config chip, centred
        val chipRow = LinearLayout(this); chipRow.gravity = Gravity.CENTER
        speedChip = label("", 12.5f, C.green, true)
        speedChip!!.background = box((C.green and 0x00FFFFFF) or 0x22000000, dp(16).toFloat())
        speedChip!!.setPadding(dp(14), dp(6), dp(14), dp(6))
        chipRow.addView(speedChip)
        col.addView(chipRow, lp(MATCH, WRAP).also { it.topMargin = dp(14) })
        speedSub = label("", 12f, C.muted).also { it.gravity = Gravity.CENTER }
        col.addView(speedSub, lp(MATCH, WRAP).also { it.topMargin = dp(6) })

        // ---- GO start state: big circle, provider/server under it ----
        val goBox = LinearLayout(this)
        goBox.orientation = LinearLayout.VERTICAL
        goBox.gravity = Gravity.CENTER_HORIZONTAL
        speedGoBox = goBox
        val go = label("GO", 46f, C.text, true)
        go.gravity = Gravity.CENTER
        go.contentDescription = "Start speed test"
        go.background = press(C.card, dp(120).toFloat(), C.line, dp(2))
        go.elevation = dp(6).toFloat()
        go.setOnClickListener {
            go.animate().scaleX(0.94f).scaleY(0.94f).setDuration(110)
                .withEndAction { go.animate().scaleX(1f).scaleY(1f).setDuration(200)
                    .setInterpolator(android.view.animation.OvershootInterpolator(2f)).start() }.start()
            speedStartTap()
        }
        goBox.addView(go, lp(dp(238), dp(238)).also { it.topMargin = dp(34) })
        speedServerV = label("Server chosen automatically", 14f, C.text, true)
        speedServerV!!.gravity = Gravity.CENTER
        goBox.addView(speedServerV, lp(MATCH, WRAP).also { it.topMargin = dp(26) })
        col.addView(goBox)

        // ---- gauge + cards state ----
        val gaugeBox = LinearLayout(this)
        gaugeBox.orientation = LinearLayout.VERTICAL
        gaugeBox.visibility = View.GONE
        speedGaugeBox = gaugeBox
        val gauge = GaugeView(this)
        speedGauge = gauge
        gaugeBox.addView(gauge, lp(MATCH, dp(250)).also { it.topMargin = dp(6) })
        fun card(parent: LinearLayout, title: String, unit: String): TextView {
            val c = LinearLayout(this)
            c.orientation = LinearLayout.VERTICAL
            c.background = glass(C.card, dp(18).toFloat(), C.line, 1)
            c.elevation = dp(3).toFloat()
            c.setPadding(dp(16), dp(12), dp(16), dp(12))
            c.addView(label(title, 11f, C.muted, true))
            val v = label("—", 26f, C.text, true)
            c.addView(v)
            c.addView(label(unit, 11f, C.muted))
            parent.addView(c, lp(0, WRAP, 1f).also { it.marginEnd = dp(10) })
            return v
        }
        val row1 = LinearLayout(this); row1.orientation = LinearLayout.HORIZONTAL
        speedPingV = card(row1, "PING", "ms")
        speedDownV = card(row1, "↓ DOWNLOAD", "Mbps")
        (row1.getChildAt(1).layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        gaugeBox.addView(row1, lp(MATCH, WRAP).also { it.topMargin = dp(8) })
        val row2 = LinearLayout(this); row2.orientation = LinearLayout.HORIZONTAL
        speedJitterV = card(row2, "JITTER", "ms")
        speedUpV = card(row2, "↑ UPLOAD", "Mbps")
        (row2.getChildAt(1).layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        gaugeBox.addView(row2, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
        // provider / exit IP / server info under the cards (real, through the tunnel)
        speedInfoV = label("", 13f, C.text)
        speedInfoV!!.setLineSpacing(0f, 1.35f)
        gaugeBox.addView(speedInfoV, lp(MATCH, WRAP).also { it.topMargin = dp(16); it.marginStart = dp(4) })
        col.addView(gaugeBox)

        val start = button("Cancel", true)
        speedStartB = start
        start.visibility = View.GONE
        start.setOnClickListener { speedStartTap() }
        col.addView(start, lp(MATCH, WRAP).also { it.topMargin = dp(18) })
        // copy / share the last result
        val shareRow = LinearLayout(this)
        shareRow.orientation = LinearLayout.HORIZONTAL
        val copyB = button("Copy result", false)
        copyB.setOnClickListener { if (lastSpeedText.isNotEmpty()) { copyText(lastSpeedText); toast("Copied") } }
        shareRow.addView(copyB, lp(0, WRAP, 1f).also { it.marginEnd = dp(8) })
        val shareB = button("Share", false)
        shareB.setOnClickListener {
            if (lastSpeedText.isNotEmpty())
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, lastSpeedText), null))
        }
        shareRow.addView(shareB, lp(0, WRAP, 1f))
        shareRow.visibility = View.GONE
        speedShareRow = shareRow
        col.addView(shareRow, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
        col.addView(label("History", 15f, C.text, true).also { it.setPadding(dp(2), dp(22), 0, dp(8)) })
        val hist = LinearLayout(this)
        hist.orientation = LinearLayout.VERTICAL
        speedHistBox = hist
        col.addView(hist)
        sv.addView(col)
        page.addView(sv, lp(MATCH, 0, 1f))
        return page
    }

    private fun renderSpeedHistory() {
        val box = speedHistBox ?: return
        box.removeAllViews()
        val lines = Store.str(this, "speed_hist", "").split("\n").filter { it.isNotBlank() }
        if (lines.isEmpty()) {
            box.addView(label("No tests yet — tap GO.", 13f, C.muted).also { it.setPadding(dp(2), 0, 0, 0) })
        } else {
            if (lastSpeedText.isEmpty()) lastSpeedText = "ReX VPN speed test: " + lines[0].substringAfter("· ").trim()
            for (line in lines) {
                val row = label(line, 12.5f, C.text)
                row.background = glass(C.card, dp(14).toFloat(), C.line, 1)
                row.setPadding(dp(14), dp(10), dp(14), dp(10))
                box.addView(row, lp(MATCH, WRAP).also { it.bottomMargin = dp(8) })
            }
        }
        speedShareRow?.visibility = if (lastSpeedText.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun speedStartTap() {
        if (speedRunning) {
            if (!speedCancel) {   // Cancel button
                speedCancel = true
                speedStartB?.text = "Cancelling…"; speedStartB?.alpha = 0.6f
            }
            return
        }
        val connected = Core.state == Core.ON
        val viaTunnel = connected && Core.testProxyPort > 0
        speedRunning = true; speedCancel = false
        val gen = ++speedGen
        showGaugeState()
        speedStartB?.text = "Cancel"; speedStartB?.alpha = 1f
        speedPingV?.text = "—"; speedJitterV?.text = "—"; speedDownV?.text = "—"; speedUpV?.text = "—"
        speedGauge?.reset(); speedGauge?.phase = "Ping"
        pool.execute {
            val r = ToolsNet.speed(viaTunnel, Core.testProxyPort, Core.testProxyUser, Core.testProxyPass,
                cancelled = { speedCancel },
                onProgress = { phase, mbps ->
                    runOnUiThread {
                        if (isFinishing || gen != speedGen) return@runOnUiThread
                        speedGauge?.phase = phase.replaceFirstChar { it.uppercase() }
                        speedGauge?.setTarget(mbps)   // needle glides to each sample, never jumps
                        if (phase == "download") speedDownV?.text = "%.1f".format(mbps)
                        else if (phase == "upload") speedUpV?.text = "%.1f".format(mbps)
                    }
                })
            runOnUiThread {
                speedRunning = false
                if (isFinishing) return@runOnUiThread
                speedStartB?.text = "Test again"; speedStartB?.alpha = 1f
                if (gen != speedGen) return@runOnUiThread
                if (speedCancel) {
                    speedGauge?.phase = ""; speedGauge?.setTarget(0.0)
                    speedSub?.text = "Cancelled"
                    if (!speedHasResult) showGoState()
                    return@runOnUiThread
                }
                speedHasResult = true
                speedGauge?.phase = ""; speedGauge?.setTarget(r.downMbps)
                speedPingV?.text = if (r.pingMs >= 0) r.pingMs.toString() else "—"
                speedJitterV?.text = if (r.jitterMs >= 0) r.jitterMs.toString() else "—"
                val info = exitLine(r.provider, r.city, Geo.countryName(r.countryCode), r.exitIp)
                speedInfoV?.text = info + (if (r.server.isNotEmpty()) (if (info.isNotEmpty()) "\n" else "") + "⚡ Test server · Cloudflare " + r.server else "")
                speedDownV?.text = "%.1f".format(r.downMbps)
                speedUpV?.text = "%.1f".format(r.upMbps)
                if (r.error.isNotEmpty() && r.downMbps <= 0) {
                    speedSub?.text = "Failed: " + r.error
                    return@runOnUiThread
                }
                speedSub?.text = (if (viaTunnel) "Through the VPN · " + Core.name else if (connected) "Direct (OpenVPN)" else "Direct connection") +
                    (if (r.server.isNotEmpty()) " · " + r.server else "")
                lastSpeedText = "ReX VPN speed test: ping " + r.pingMs + " ms, jitter " + r.jitterMs + " ms, ↓ " + "%.1f".format(r.downMbps) +
                    " Mbps, ↑ " + "%.1f".format(r.upMbps) + " Mbps" + if (r.city.isNotEmpty()) " (" + r.city + ")" else ""
                val stamp = java.text.SimpleDateFormat("dd MMM HH:mm", java.util.Locale.US).format(java.util.Date())
                val entry = stamp + " · Ping " + r.pingMs + " ms · Jitter " + r.jitterMs + " ms · ↓ " + "%.1f".format(r.downMbps) +
                    " · ↑ " + "%.1f".format(r.upMbps) + " Mbps" + (if (viaTunnel) " · VPN" else " · direct")
                val old = Store.str(this, "speed_hist", "").split("\n").filter { it.isNotBlank() }
                Store.setStr(this, "speed_hist", (listOf(entry) + old).take(8).joinToString("\n"))
                renderSpeedHistory()
            }
        }
    }

    /**
     * Country code for a config row's flag: from its name first; otherwise a cached
     * host lookup (kicked off async here, the row redraws when it lands). Locked
     * configs only ever get the name-based flag — their server is never looked up.
     */
    private fun flagCode(p: Profile, n: Node?): String? {
        Geo.codeFromName(n?.name)?.let { return it }
        if (n == null || n.locked || Lock.isLockedLink(p.link)) return null
        val host = n.addr.trim()
        if (host.isEmpty()) return null
        synchronized(geoCodes) { if (geoCodes.containsKey(host)) return geoCodes[host] }
        val cached = Store.geoCache(this, host)
        if (cached != null && cached.fresh) {
            synchronized(geoCodes) { geoCodes[host] = cached.code }
            return cached.code
        }
        if (cached != null) synchronized(geoCodes) { geoCodes[host] = cached.code }   // stale beats a prefs read per row bind; lookup overwrites
        val start = synchronized(geoCodes) { geoBusy.add(host) }
        if (start) try { pool.execute {
            val code = Geo.lookupCode(host)
            Store.putGeoCache(this, host, code)
            synchronized(geoCodes) { geoCodes[host] = code; geoBusy.remove(host) }
            runOnUiThread { if (!isFinishing) notifyLists() }
        } } catch (e: Exception) { synchronized(geoCodes) { geoBusy.remove(host) } }
        return cached?.code   // stale answer beats the globe while the refresh runs
    }

    /** The flag (or 🌐 while unknown) shown next to the share button; tap says the country. */
    private fun flagView(code: String?): View {
        val v = label(Geo.flag(code), 19f, C.text)
        v.gravity = Gravity.CENTER
        v.contentDescription = Geo.countryName(code).ifEmpty { "Server country unknown" }
        v.setOnClickListener { toast(Geo.countryName(code).ifEmpty { "Server country unknown" }) }
        v.layoutParams = lp(dp(34), dp(40))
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
        if (g == null || g.id == "default") { subCard.visibility = View.GONE; return }
        val panelUsed = g.up + g.down
        if (panelUsed == 0L && g.total == 0L && g.expire == 0L && cfgUsed == 0L) { subCard.visibility = View.GONE; return }
        subCard.visibility = View.VISIBLE
        subCard.background = glass(C.card, dp(18).toFloat(), C.line, 1); subCard.elevation = dp(3).toFloat()
        subCard.setPadding(dp(14), dp(10), dp(14), dp(10))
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
            fill.background = box(if (f > 0.9) C.red else if (f > 0.7) C.amber else C.accent, dp(3).toFloat())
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
        val wrap: FrameLayout, val card: LinearLayout, val bar: View,
        val name: TextView, val host: TextView, val proto: TextView,
        val pingPill: TextView, val usedPill: TextView, val flag: TextView,
        val shareB: View, val editB: View, val lockB: View, val trashB: View
    ) {
        var profile: Profile? = null
        var node: Node? = null
        var nodeKey = ""
        var flagCode: String? = null
        var lastSel: Boolean? = null
        var lastPingText: String? = null
    }

    inner class CfgAd(private val gid: String) : BaseAdapter() {
        private val items get() = groupLists[gid] ?: listOf()
        override fun getCount() = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int) = position.toLong()

        private fun buildRow(): RowHolder {
            val c = this@MainActivity
            val card = LinearLayout(c)
            card.gravity = Gravity.CENTER_VERTICAL
            card.elevation = dp(2).toFloat()
            val bar = View(c)
            card.addView(bar, lp(dp(4), dp(52)))
            val col = LinearLayout(c)
            col.orientation = LinearLayout.VERTICAL
            col.setPadding(dp(12), dp(10), dp(6), dp(10))
            val nm = label("", 15f, C.gold)
            nm.maxLines = 1; nm.ellipsize = TextUtils.TruncateAt.END
            col.addView(nm)
            val h = label("", 14f, C.text)
            h.maxLines = 1; h.ellipsize = TextUtils.TruncateAt.END
            col.addView(h)
            val r3 = LinearLayout(c)
            r3.gravity = Gravity.CENTER_VERTICAL
            val proto = label("", 11f, C.gold)
            r3.addView(proto)
            val pingPill = pill("", C.muted)
            r3.addView(pingPill, lp(WRAP, WRAP).also { it.marginStart = dp(8) })
            val usedPill = pill("", C.muted)
            r3.addView(usedPill, lp(WRAP, WRAP).also { it.marginStart = dp(6) })
            col.addView(r3)
            card.addView(col, lp(0, WRAP, 1f))
            val flag = label("🌐", 19f, C.text)
            flag.gravity = Gravity.CENTER
            card.addView(flag, lp(dp(34), dp(40)))
            val shareB = rowIco("share", C.accent) {}
            val editB = rowIco("edit", C.accent) {}
            val lockB = rowIco("lock", C.amber) {}
            val trashB = rowIco("trash", C.red) {}
            card.addView(shareB); card.addView(editB); card.addView(lockB); card.addView(trashB)
            val wrap = FrameLayout(c)
            wrap.setPadding(0, dp(5), 0, dp(5))
            wrap.addView(card)
            val holder = RowHolder(wrap, card, bar, nm, h, proto, pingPill, usedPill, flag, shareB, editB, lockB, trashB)
            wrap.tag = holder
            flag.setOnClickListener { toast(Geo.countryName(holder.flagCode).ifEmpty { "Server country unknown" }) }
            shareB.setOnClickListener { holder.profile?.let { share(it) } }
            editB.setOnClickListener { holder.profile?.let { startActivity(Intent(c, EditActivity::class.java).putExtra("id", it.id)) } }
            lockB.setOnClickListener {
                val p = holder.profile; val n = holder.node
                if (n?.locked == true) lockInfo(n)
                else if (p != null) toast("Locked config: " + (n?.lockWhy?.ifEmpty { Lock.ORIGINAL_WHY } ?: Lock.ORIGINAL_WHY))
            }
            trashB.setOnClickListener {
                val p = holder.profile ?: return@setOnClickListener
                AlertDialog.Builder(c).setMessage("Delete " + (holder.node?.name ?: "this config") + "?").setPositiveButton("Delete") { _, _ ->
                    Store.saveProfiles(c, Store.profiles(c).filter { it.id != p.id }); reload()
                }.setNegativeButton("Cancel", null).show()
            }
            card.setOnClickListener {
                val p = holder.profile ?: return@setOnClickListener
                Store.select(c, p.id)
                selectedId = p.id; selectedProfile = p   // cache, no decrypt on redraw
                if (Core.state != Core.OFF) { toast("Switching to " + (holder.node?.name ?: "")); TunService.stop(c); ui.postDelayed({ TunService.start(c) }, 700) }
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
            holder.bar.background = box(if (sel) C.green else C.deep, dp(2).toFloat())
            holder.name.text = n?.name?.ifEmpty { "No name" } ?: "Unknown link"
            holder.host.text = if (n?.locked == true || Lock.isLockedLink(p.link)) "🔒 Locked config" else if (n == null) "" else n.addr + ":" + n.port
            holder.proto.text = n?.label ?: ""
            val why = errs[p.id]
            val (pingText, pingColor) = when {
                p.ping == -2 -> "…" to C.muted
                p.ping > 0 -> "${p.ping} ms" to C.green
                why != null -> why to C.red
                p.ping == 0 -> "timeout" to C.amber
                else -> null to C.muted
            }
            if (pingText == null) holder.pingPill.visibility = View.GONE
            else {
                holder.pingPill.visibility = View.VISIBLE
                if (holder.lastPingText != pingText + pingColor) {
                    holder.lastPingText = pingText + pingColor
                    holder.pingPill.text = pingText
                    holder.pingPill.setTextColor(pingColor)
                    holder.pingPill.background = box((pingColor and 0x00FFFFFF) or 0x2A000000, dp(8).toFloat())
                }
            }
            val used = p.used + (if (sel && Core.state == Core.ON) Core.sessRx + Core.sessTx else 0)
            if (used > 0) { holder.usedPill.visibility = View.VISIBLE; holder.usedPill.text = "⇅ " + Store.size(used) }
            else holder.usedPill.visibility = View.GONE
            // flag next to the share button; tap says the country
            val code = flagCode(p, n)
            holder.flagCode = code
            holder.flag.text = Geo.flag(code)
            holder.flag.contentDescription = Geo.countryName(code).ifEmpty { "Server country unknown" }
            // locked configs can't be shared/edited, only viewed and deleted
            val locked = n?.locked == true || Lock.isLockedLink(p.link)
            holder.lockB.visibility = if (locked) View.VISIBLE else View.GONE
            holder.shareB.visibility = if (locked) View.GONE else View.VISIBLE
            holder.editB.visibility = if (!locked && n?.type != "ovpn") View.VISIBLE else View.GONE
            if (holder.lastSel != sel) {   // ripple/glass background only when selection flips
                holder.lastSel = sel
                holder.card.background = press(if (sel) C.sel else C.card, dp(18).toFloat(), if (sel) C.green else C.line, if (sel) dp(2) else 1)
            }
            holder.card.isSelected = sel
            return holder.wrap
        }
    }

    inner class LogAd : BaseAdapter() {
        /** Cached snapshot, refreshed once per (coalesced) notify: getCount/getItem/getView are O(1). */
        private var snap: List<String> = listOf()
        fun refresh() {
            snap = synchronized(Core.logs) { Core.logs.toList() }
            notifyDataSetChanged()
        }
        override fun getCount() = snap.size
        override fun getItem(position: Int): Any = snap[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val s = snap.getOrNull(position) ?: ""
            val col = when { s.contains("Error") || s.contains("failed") -> C.red; s.contains("Connected") -> C.green; s.contains("Disconnected") -> C.coral; else -> C.logc }
            val t = (convertView as? TextView) ?: label(s, 12f, col).also {
                it.typeface = android.graphics.Typeface.MONOSPACE
                it.setPadding(0, dp(5), 0, dp(5))
                it.setTextIsSelectable(false)   // selectable text ate horizontal swipes; copy button copies all
            }
            t.text = s; t.setTextColor(col); t.setOnClickListener(null)
            // Server banner HTML (panels send coloured markup) renders in colour, NetMod-style.
            val marker = "Server message: "
            val at = s.indexOf(marker)
            if (at >= 0) {
                val parsed = BannerHtml.parse(s.substring(at + marker.length))
                val prefix = s.substring(0, at + marker.length)
                val sp = android.text.SpannableString(prefix + parsed.text)
                for (st in parsed.spans) {
                    val a = prefix.length + st.start
                    val b = prefix.length + st.end
                    st.color?.let { sp.setSpan(android.text.style.ForegroundColorSpan(it), a, b, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                    if (st.bold || st.italic) sp.setSpan(
                        android.text.style.StyleSpan(
                            (if (st.bold) android.graphics.Typeface.BOLD else 0) or
                            (if (st.italic) android.graphics.Typeface.ITALIC else 0)),
                        a, b, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (st.underline) sp.setSpan(android.text.style.UnderlineSpan(), a, b, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (st.scale != 1f) sp.setSpan(android.text.style.RelativeSizeSpan(st.scale), a, b, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                t.text = sp
            }
            if (s.contains("Proxy tethering ·")) {
                t.setTextColor(C.accent)
                t.setOnClickListener { copyText(s.substringAfter("Proxy tethering · ").replace(" · ", "\n")); toast("Proxy copied") }
            }
            return t
        }
    }
}
