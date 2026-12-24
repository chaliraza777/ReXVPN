package com.rex.vpn

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2

/** Tallest the Switch sheet may grow: ~80% of the screen, however many configs there are. */
internal fun switchSheetMaxHeight(screenHeightPx: Int): Int = (screenHeightPx * 0.80).toInt().coerceAtLeast(0)

/** Room left for the scrolling list once the sheet chrome (handle, title, chips, divider, padding) is counted. */
internal fun switchListMaxHeight(screenHeightPx: Int, chromePx: Int, minPx: Int): Int =
    maxOf(minPx, switchSheetMaxHeight(screenHeightPx) - chromePx)

/** Sheet width: full width on a phone, capped (and centred) on a tablet / in landscape. */
internal fun switchSheetMaxWidth(screenWidthPx: Int, capPx: Int): Int =
    minOf(screenWidthPx, capPx).coerceAtLeast(0)

/**
 * Scroll offset that brings the selected card fully into view on open: 0 when it is already
 * fully visible, otherwise its top (less the gap above it), never a partial card at the edge.
 */
internal fun switchScrollTarget(cardTopPx: Int, cardBottomPx: Int, viewportHeightPx: Int, topGapPx: Int): Int =
    if (viewportHeightPx <= 0 || cardBottomPx <= viewportHeightPx) 0
    else (cardTopPx - topGapPx).coerceAtLeast(0)

/** Sheet panel: wraps its content, but never wider than [switchSheetMaxWidth]. */
private class SheetLayout(context: Context) : LinearLayout(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val cap = switchSheetMaxWidth(resources.displayMetrics.widthPixels, context.dp(560))
        val mode = MeasureSpec.getMode(widthSpec)
        val capped = if (mode == MeasureSpec.UNSPECIFIED) MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST)
            else MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(widthSpec), cap), mode)
        super.onMeasure(capped, heightSpec)
    }
}

/** Height of one group's page: its rows (or the "no configs" line), never more than [maxPx]. */
internal fun switchPageHeight(rows: Int, rowPx: Int, emptyPx: Int, padPx: Int, maxPx: Int): Int =
    minOf(maxPx.toLong(), if (rows == 0) emptyPx.toLong() else rows.toLong() * rowPx + padPx).toInt()

/** Between two pages the height moves with the finger. */
internal fun switchBetween(a: Int, b: Int, part: Float): Int = (a + (b - a) * part.coerceIn(0f, 1f)).toInt()

/**
 * Holds the pages. A few configs give a short sheet, many give the ~80% sheet and scroll inside; sliding to a
 * longer group makes it grow with the finger.
 */
private class PagesBox(context: Context, private val heightPx: () -> Int) : FrameLayout(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        var h = heightPx()
        if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) h = minOf(h, MeasureSpec.getSize(heightSpec))
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }
}

/**
 * "Switch" from the notification (or the quick tile long press): a sheet over whatever is on screen with the
 * configs of each group; slide left or right for the next group, like on the main screen. Tap one: it is
 * selected and connected (a running VPN moves to it in a second).
 */
class SwitchActivity : Base() {
    private lateinit var pager: ViewPager2
    private lateinit var sheetPages: PagesBox
    private lateinit var tabs: LinearLayout
    private lateinit var tabsRow: HorizontalScrollView
    private lateinit var dots: LinearLayout
    private lateinit var hint: View
    private var tab = ""
    /** One page per group that has configs. */
    private var shown: List<Group> = listOf()
    private var pages: List<List<Profile>> = listOf()
    private var names: Map<String, String> = mapOf()
    private var selId: String? = null
    private var allIn = false
    private var none = false              // no configs at all
    private var tall = 0; private var most = 0
    private var at = 0; private var part = 0f   // where the finger is, between page [at] and the next
    private var entering = true           // the first cards come in one after another, only once
    /** Cards that left the screen are used again, by every page: hundreds of configs need only a few cards. */
    private val pool = RecyclerView.RecycledViewPool().also { it.setMaxRecycledViews(0, 24) }
    private val nodes = HashMap<String, Node?>()
    private val geoCodes = HashMap<String, String?>()
    private val geoBusy = HashSet<String>()

    /** Same flag rules as the main list: name first, cached lookup next, locked = name only. */
    private fun flagCode(p: Profile, n: Node?): String? {
        Geo.codeFromName(n?.name)?.let { return it }
        if (n == null || n.locked || Lock.isLockedLink(p.link)) return null
        val host = n.addr.trim(); if (host.isEmpty()) return null
        synchronized(geoCodes) { if (geoCodes.containsKey(host)) return geoCodes[host] }
        // Cache only: opening the sheet never contacts a server (lookups happen on ping).
        val cached = Store.geoCache(this, host)
        synchronized(geoCodes) { geoCodes[host] = cached?.code }
        return cached?.code
    }
    override val sheet = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sel = Store.selected(this)
        tab = sel?.group ?: Store.tab.takeIf { it != MainActivity.ALL } ?: "default"
        val dim = FrameLayout(this)
        dim.setBackgroundColor(0x99000000.toInt())
        dim.setOnClickListener { finish() }
        // Edge-to-edge (Android 15+): keep the sheet clear of the status/navigation bars.
        // Without this the sheet's bottom (and the last config) sits under the nav bar.
        dim.safeArea()
        val panel = SheetLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.background = glass(C.sheet, dp(26).toFloat(), C.line, 1)
        panel.elevation = dp(18).toFloat()
        panel.isClickable = true   // taps on the sheet itself don't fall through to the dim/dismiss
        panel.setPadding(0, dp(6), 0, dp(4))
        val handle = View(this)
        handle.background = box(C.line, dp(3).toFloat())
        panel.addView(handle, lp(dp(40), dp(5)).also { it.gravity = Gravity.CENTER_HORIZONTAL; it.topMargin = dp(2); it.bottomMargin = dp(4) })
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(8), 0, dp(18), 0)
        val x = Ico(this, "close"); x.color = C.muted
        x.setOnClickListener { finish() }
        bar.addView(x, lp(dp(42), dp(42)))
        bar.addView(label("Switch", 18f, C.text, true), lp(0, WRAP, 1f))
        hint = label("Slide left or right", 11f, C.muted)
        bar.addView(hint, lp(WRAP, WRAP))
        panel.addView(bar, lp(MATCH, WRAP))
        // Group chips: their own row, measured and laid out above the list (never over it).
        tabs = LinearLayout(this)
        tabs.orientation = LinearLayout.HORIZONTAL
        tabs.gravity = Gravity.CENTER_VERTICAL
        tabs.setPadding(dp(14), dp(2), dp(14), dp(6))
        tabsRow = HorizontalScrollView(this)
        tabsRow.isHorizontalScrollBarEnabled = false
        tabsRow.addView(tabs, FrameLayout.LayoutParams(WRAP, WRAP))
        panel.addView(tabsRow, lp(MATCH, WRAP))
        dots = LinearLayout(this)
        dots.gravity = Gravity.CENTER
        panel.addView(dots, lp(MATCH, dp(10)))
        sheetPages = PagesBox(this) {
            val chrome = panel.paddingTop + panel.paddingBottom +
                handle.measuredHeight + dp(6) + bar.measuredHeight +
                (if (tabsRow.visibility == View.VISIBLE) tabsRow.measuredHeight else 0) +
<<<<<<< HEAD
                (if (divider.visibility == View.VISIBLE) divider.measuredHeight else 0) + dp(8)
=======
                (if (dots.visibility == View.VISIBLE) dots.measuredHeight else 0) + dp(8)
>>>>>>> feat/new-look
            most = switchListMaxHeight(resources.displayMetrics.heightPixels, chrome, dp(140))
            // It grows for a longer list, but never shrinks while open: the finger would suddenly be outside it.
            tall = maxOf(tall, wanted())
            minOf(tall, most)
        }
        pager = ViewPager2(this)
        pager.offscreenPageLimit = 1
        pager.overScrollMode = View.OVER_SCROLL_NEVER
        (pager.getChildAt(0) as? RecyclerView)?.let { it.itemAnimator = null; it.overScrollMode = View.OVER_SCROLL_NEVER }
        pager.adapter = Pages()
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) { shown.getOrNull(position)?.let { if (it.id != tab) { tab = it.id; restyleTabs() } } }
            override fun onPageScrolled(position: Int, offset: Float, px: Int) {
                // the dots move with the finger
                for (i in 0 until dots.childCount) { val d = (1f - kotlin.math.abs(position + offset - i)).coerceIn(0f, 1f)
                    dots.getChildAt(i).let { it.scaleX = 1f + 2f * d; it.alpha = 0.4f + 0.6f * d } }
                if (position == at && offset == part) return
                at = position; part = offset
                if (wanted() <= tall) return   // nothing to grow: no new layout for every step of the finger
                if (sheetPages.isInLayout) sheetPages.post { sheetPages.requestLayout() } else sheetPages.requestLayout()
            }
        })
        sheetPages.addView(pager, FrameLayout.LayoutParams(MATCH, MATCH))
        panel.addView(sheetPages, lp(MATCH, WRAP))
        // Height wraps the content (few configs = short sheet); the capped list keeps the
        // whole sheet within ~80% of the screen when there are many.
        dim.addView(panel, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .also { it.setMargins(dp(8), dp(8), dp(8), dp(8)) })
        setContentView(dim)
        draw()
    }

    /** Re-entered from the notification/tile/widget while already open (singleTask): show fresh state. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        tab = Store.selected(this)?.group ?: Store.tab.takeIf { it != MainActivity.ALL } ?: "default"
        if (::pager.isInitialized) draw()
    }

    /** Height for the page(s) in view now. */
    private fun wanted(): Int {
        fun h(i: Int) = switchPageHeight(pages.getOrNull(i)?.size ?: 0, rowPx, dp(110), dp(24), most)
        return if (part > 0f && at + 1 < pages.size) switchBetween(h(at), h(at + 1), part) else h(at)
    }

    /** The height of one card with its gap, measured once with the phone's own font size. */
    private val rowPx: Int by lazy {
        val h = Card()
        h.fill("Name", "🇩🇪", "", "server:443", "SSH", 100, C.green, false, null, 0)
        h.root.measure(View.MeasureSpec.makeMeasureSpec(minOf(resources.displayMetrics.widthPixels, dp(560)) - dp(40), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        h.root.measuredHeight + dp(7)
    }

    private fun draw() {
        val groups = Store.groups(this)
        val all = Store.profiles(this)
        // Settings → "All configs in Default": the Default chip lists every config, like the main screen.
        allIn = Store.flag(this, "all_tab", false)
        names = groups.associate { it.id to it.name }
        shown = groups.filter { g -> if (g.id == "default" && allIn) all.isNotEmpty() else all.any { it.group == g.id } }
        if (shown.none { it.id == tab }) tab = shown.firstOrNull()?.id ?: ""
        selId = Store.selected(this)?.id
        none = all.isEmpty()
        nodes.clear()
        pages = if (shown.isEmpty()) listOf(listOf()) else shown.map { g -> if (g.id == "default" && allIn) all else all.filter { it.group == g.id } }
        tabs.removeAllViews()
        shown.forEachIndexed { i, g ->
            val t = chip(g.name, g.id == tab)
            t.setOnClickListener { pager.setCurrentItem(i, true) }
            tabs.addView(t, lp(WRAP, WRAP).also { it.marginEnd = dp(8) })
        }
        val chipsVisible = if (shown.isEmpty()) View.GONE else View.VISIBLE
        tabsRow.visibility = chipsVisible
        val several = if (shown.size > 1) View.VISIBLE else View.GONE
        hint.visibility = several; dots.visibility = several
        dots.removeAllViews()
        for (i in shown.indices) dots.addView(View(this).also { it.background = box(C.fill, dp(3).toFloat())
            it.scaleX = if (shown[i].id == tab) 3f else 1f; it.alpha = if (shown[i].id == tab) 1f else 0.4f }, lp(dp(6), dp(6)).also { if (i < shown.size - 1) it.marginEnd = dp(14) })
        at = shown.indexOfFirst { it.id == tab }.coerceAtLeast(0); part = 0f; tall = 0
        pager.adapter?.notifyDataSetChanged()
        pager.setCurrentItem(at, false)
        sheetPages.requestLayout()
        restyleTabs()
        pager.postDelayed({ entering = false }, 600)
    }

    /** The chosen chip, and it stays in view while the pages slide. */
    private fun restyleTabs() {
        for (i in 0 until tabs.childCount) {
            val on = shown.getOrNull(i)?.id == tab
            val t = tabs.getChildAt(i) as? android.widget.TextView ?: continue
            chipLook(t, on)
            if (on) tabsRow.post {
                if (t.left < tabsRow.scrollX || t.right > tabsRow.scrollX + tabsRow.width)
                    tabsRow.smoothScrollTo((t.left - dp(14)).coerceAtLeast(0), 0)
            }
        }
    }

    private inner class Pages : RecyclerView.Adapter<PageHolder>() {
        override fun getItemCount() = pages.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val rv = RecyclerView(this@SwitchActivity)
            rv.layoutParams = RecyclerView.LayoutParams(MATCH, MATCH)
            val lm = LinearLayoutManager(this@SwitchActivity)
            lm.recycleChildrenOnDetach = true
            rv.layoutManager = lm
            rv.setRecycledViewPool(pool)
            rv.itemAnimator = null
            // Top gap so the first card clears the chips/divider; bottom padding so the last card can be
            // scrolled fully clear of the sheet's rounded bottom edge.
            rv.setPadding(dp(12), dp(8), dp(12), dp(16))
            rv.clipToPadding = false
            rv.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            return PageHolder(rv)
        }
        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            holder.rows.gid = shown.getOrNull(position)?.id ?: ""
            holder.rows.items = pages.getOrNull(position) ?: listOf()
            @Suppress("NotifyDataSetChanged") holder.rows.notifyDataSetChanged()
            // On open: the selected/connected card is fully in view (its top under the chips), not below the fold.
            val i = holder.rows.items.indexOfFirst { it.id == selId }
            val top = dp(8) + i * rowPx
            holder.rv.doOnLaid { h ->
                if (i > 0 && switchScrollTarget(top, top + rowPx - dp(7), h, dp(8)) > 0)
                    (holder.rv.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(i, 0)
            }
            (holder.rv.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(0, 0)
        }
    }

    private inner class PageHolder(val rv: RecyclerView) : RecyclerView.ViewHolder(rv) {
        val rows = Rows()
        init { rv.adapter = rows }
    }

    /** Run [f] with the height once the view is laid out. */
    private fun View.doOnLaid(f: (Int) -> Unit) {
        addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (b - t <= 0) return
                removeOnLayoutChangeListener(this)
                post { f(height) }
            }
        })
        requestLayout()
    }

    private inner class Rows : RecyclerView.Adapter<Card>() {
        var gid = ""
        var items: List<Profile> = listOf()
        override fun getItemCount() = maxOf(1, items.size)   // one line of text when there is nothing
        override fun getItemViewType(position: Int) = if (items.isEmpty()) 1 else 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Card(viewType == 1)
        override fun onBindViewHolder(holder: Card, position: Int) {
            if (items.isEmpty()) {
                holder.empty?.text = if (none) "No configs yet\nAdd one in ReX VPN, then tap Switch again." else "No configs here"
                return
            }
            val p = items[position]
            val n = nodes.getOrPut(p.id) { p.node }   // reading a link takes time: once per config
            val cur = p.id == selId
            val on = Core.state != Core.OFF
            val name = n?.name ?: "Config"
            val code = flagCode(p, n)
            val addr = (if (n == null) "" else if (n.locked) "locked config" else n.addr + ":" + n.port) +
                (if (gid == "default" && p.group != "default") "  ·  📂 " + (names[p.group] ?: "Subscription") else "")
            holder.profile = p
            holder.setProtoColor(RowStyle.protoColor(n))
            holder.fill(name, Geo.flag(code), Geo.countryName(code).ifEmpty { "Server country unknown" }, addr,
                n?.label?.trim('(', ')') ?: "", p.ping, if (p.ping < 300) C.green else if (p.ping < 800) C.amber else C.red, cur,
                if (!cur) null else when { Core.state == Core.ON -> "Connected"; Core.state == Core.BLOCKED -> "🛡 Blocked"; on -> "Connecting…"; else -> "Selected" },
                when { Core.state == Core.ON -> C.green; on -> C.amber; else -> C.accent })
            holder.root.contentDescription = when {
                cur && Core.state == Core.ON -> "$name, connected"
                cur && on -> "$name, connecting"
                cur -> "$name, selected"
                else -> name
            }
            holder.root.animate().cancel()
            if (entering && position < 12) holder.root.enterAnim(position) else { holder.root.alpha = 1f; holder.root.translationY = 0f }
        }
    }

    /** One config card (or the "no configs" line), used again for other configs while scrolling. */
    private inner class Card(isEmpty: Boolean = false, val root: LinearLayout = LinearLayout(this@SwitchActivity)) : RecyclerView.ViewHolder(root) {
        var profile: Profile? = null
        val empty: android.widget.TextView? = if (isEmpty) label("", 14f, C.muted) else null
        private val flag = label("", 22f, C.text)
        private val name = label("", 14.5f, C.text, true).also { it.maxLines = 1; it.ellipsize = android.text.TextUtils.TruncateAt.END }
        private val state = label("", 11f, C.green, true)
        private val addr = label("", 11.5f, C.muted).also { it.maxLines = 1; it.ellipsize = android.text.TextUtils.TruncateAt.END }
        private val proto = label("", 11f, C.accent).also { it.maxLines = 1; it.ellipsize = android.text.TextUtils.TruncateAt.END }
        private val ping = label("", 12.5f, C.green, true)
        private var wasCur: Boolean? = null

        init {
            root.orientation = LinearLayout.VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).also { it.bottomMargin = if (isEmpty) 0 else dp(7) }
            if (empty != null) {
                empty.gravity = Gravity.CENTER
                empty.setPadding(dp(16), dp(28), dp(16), dp(28))
                root.addView(empty, lp(MATCH, WRAP))
            } else {
                // flag | name, address, protocol | ping and state
                root.orientation = LinearLayout.HORIZONTAL
                root.gravity = Gravity.CENTER_VERTICAL
                root.setPadding(dp(13), dp(8), dp(14), dp(8))
                root.addView(flag, lp(WRAP, WRAP).also { it.marginEnd = dp(11) })
                val c1 = LinearLayout(this@SwitchActivity)
                c1.orientation = LinearLayout.VERTICAL
                c1.addView(name, lp(MATCH, WRAP)); c1.addView(addr, lp(MATCH, WRAP).also { it.topMargin = dp(1) }); c1.addView(proto, lp(MATCH, WRAP).also { it.topMargin = dp(1) })
                root.addView(c1, lp(0, WRAP, 1f))
                val c2 = LinearLayout(this@SwitchActivity)
                c2.orientation = LinearLayout.VERTICAL
                c2.gravity = Gravity.END
                c2.addView(ping); c2.addView(state, lp(WRAP, WRAP).also { it.topMargin = dp(2) })
                root.addView(c2, lp(WRAP, WRAP).also { it.marginStart = dp(8) })
                root.setOnClickListener { profile?.let { pick(it) } }
            }
        }

        fun setProtoColor(c: Int) = proto.setTextColor(c)

        fun fill(nm: String, fl: String, country: String, ad: String, pr: String, ms: Int, msColor: Int, cur: Boolean, st: String?, stColor: Int) {
            if (wasCur != cur) {
                wasCur = cur
                root.background = press(if (cur) C.sel else C.card, dp(16).toFloat(), if (cur) C.live else C.line, if (cur) dp(3) / 2 else 1)
            }
            root.isSelected = cur
            flag.text = fl; flag.contentDescription = country
            name.text = nm
            state.visibility = if (st == null) View.GONE else View.VISIBLE
            if (st != null) { state.text = st; state.setTextColor(stColor) }
            addr.text = ad; addr.visibility = if (ad.isEmpty()) View.GONE else View.VISIBLE
            proto.text = pr; proto.visibility = if (pr.isEmpty()) View.GONE else View.VISIBLE
            ping.visibility = if (ms > 0) View.VISIBLE else View.GONE
            if (ms > 0) { ping.text = "$ms ms"; ping.setTextColor(msColor) }
        }
    }

    private fun pick(p: Profile) {
        if (Core.alreadyRunning(Core.state, Core.runningId, Core.runningLink, Store.selected(this)?.id, p.id, p.link)) {
            toast(if (Core.state == Core.ON) "Already connected" else "Already connecting"); finish(); return
        }
        Store.select(this, p.id)
        Store.tab = p.group; Store.setStr(this, "tab", p.group)
        val name = p.node?.name ?: ""
        if (Core.state != Core.OFF) { toast("Switching to $name"); TunService.switchTo(this) }
        else if (android.net.VpnService.prepare(this) != null) {
            // No VPN permission yet (sheet outlived the connection): starting the service here
            // would fail to get a TUN and retry forever. Open the app, which asks properly.
            startActivity(android.content.Intent(this, MainActivity::class.java).setAction(MainActivity.CONNECT)
                .putExtra("rx_token", Store.internalToken(this)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        else { toast("Connecting $name"); TunService.start(this) }
        RexWidget.refresh(this)
        finish()
    }
}
