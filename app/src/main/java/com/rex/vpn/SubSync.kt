package com.rex.vpn

import android.content.Context

/**
 * Downloading a subscription and saving its configs: used by the update buttons, the
 * Subscriptions screen and the automatic update (Settings > General). One download per
 * subscription at a time.
 */
object SubSync {
    private val updating = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Last automatic try per subscription (memory only): a failing one is not retried every minute. */
    private val lastTry = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val autoRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var lastAutoCheck = 0L

    const val DEFAULT_EVERY_MIN = 1440
    val EVERY_RANGE = 15..43200   // 15 minutes to 30 days

    class Result(val nodes: List<Node>?, val error: String?, val certPin: String?, val message: String?)

    fun busy(id: String) = id in updating

    fun autoOn(c: Context) = Store.flag(c, "sub_auto", true)
    fun everyMin(c: Context): Int = (Store.str(c, "sub_every", DEFAULT_EVERY_MIN.toString()).toIntOrNull() ?: DEFAULT_EVERY_MIN)
        .coerceIn(EVERY_RANGE.first, EVERY_RANGE.last)

    /** Is this subscription due for an automatic update? Pure, unit-tested. */
    internal fun due(now: Long, updated: Long, everyMin: Int, globalOn: Boolean, groupOn: Boolean, lastTry: Long): Boolean {
        if (!globalOn || !groupOn) return false
        val every = everyMin.toLong() * 60_000L
        if (now - updated < every && updated <= now) return false   // a time in the future (clock moved back) counts as due
        return now - lastTry >= minOf(every, 30 * 60_000L)          // a failed try waits a while before the next one
    }

    /**
     * Download and save one subscription (on a background thread). null = it is already
     * updating. A connected config that came from it and changed is reconnected at once.
     */
    fun run(c0: Context, g0: Group, auto: Boolean = false): Result? {
        val c = c0.applicationContext
        if (!updating.add(g0.id)) return null
        try {
            // the subscription as it is saved NOW: the caller's copy can be from before an edit
            val g = Store.groups(c).firstOrNull { it.id == g0.id } ?: g0
            Core.log((if (auto) "Auto update: " else "Updating ") + g.name + "…")
            val selBefore = Store.selected(c)
            var info: LongArray? = null
            var certPin: String? = null
            val r = try { Core.fetchSub(g.url, g.pin).also { info = Core.subInfo } }
                catch (e: Core.CertConfirm) { certPin = e.pin; null to "certificate" }
                catch (e: Throwable) { null to (e.message ?: "error") }
            val saved: String? = r.first?.let { nodes -> save(c, g, nodes, r.second, info, auto) }
            val selAfter = Store.selected(c)
            val sb = selBefore
            if (saved != null && Core.state != Core.OFF && sb != null && sb.group == g.id &&
                (selAfter == null || selAfter.id != sb.id || selAfter.link != sb.link)) {
                Core.log("Subscription changed the connected config: reconnecting with the new one")
                TunService.switchTo(c)
            }
            if (saved != null) { Core.log(saved); Core.subsVersion++; Core.changed() }
            else if (r.first == null && certPin == null) Core.log((if (auto) "Auto update failed: " else "Update failed: ") + g.name + ": " + r.second)
            else if (certPin != null && auto) Core.log("Auto update: " + g.name + " needs its panel certificate confirmed (tap Update once)")
            return Result(r.first, if (r.first == null) r.second else null, certPin, saved)
        } finally { updating.remove(g0.id) }
    }

    /**
     * Store a fresh subscription download. Configs keep their id (so the chosen config, its
     * usage and ping survive, see Store.replaceGroup); an empty download keeps the old configs;
     * a subscription deleted meanwhile is not brought back. Returns the line for log/toast.
     */
    private fun save(c: Context, g: Group, nodes: List<Node>, pin: String, info: LongArray?, auto: Boolean): String {
        val short = nodes.isNotEmpty() && tooShort(c, g, nodes, auto)
        val problem = Store.editGroups(c) { gs ->
            val x = gs.firstOrNull { it.id == g.id }
            val why = saveProblem(g.url, x?.url)
            if (x != null && why == null) {
                if (g.pin.isEmpty() && pin.isNotEmpty() && x.pin.isEmpty()) { x.pin = pin; Core.log("Saved the panel certificate of " + g.name) }
                info?.let { u -> x.up = u[0]; x.down = u[1]; x.total = u[2]; x.expire = u[3] }
                // an empty answer is not an update: the date stays, so the next automatic try comes soon
                if (nodes.isNotEmpty() && !short) x.updated = System.currentTimeMillis()
            }
            why
        }
        if (problem != null) return g.name + ": " + problem
        if (nodes.isEmpty()) return g.name + ": the panel sent no configs, kept the old ones"
        if (short) return g.name + ": the panel sent only " + nodes.size + " config(s), kept the old ones. Tap Update to take the new list now"
        val changed = Store.replaceGroup(c, g.id, nodes)
        return g.name + ": " + nodes.size + " config(s)" + if (changed) " · your chosen config is no longer in it, picked the first one" else ""
    }

    /** A panel with a problem can send 1 config of 50: the others would be gone for good. The list that was not taken (its number, when) is remembered. By itself such a
     *  list is taken only when it comes again after 6 hours. The update button always takes what the panel has now. */
    private fun tooShort(c: Context, g: Group, nodes: List<Node>, auto: Boolean): Boolean {
        val had = Store.profiles(c).count { it.group == g.id }; val got = Store.wanted(c, g.id, nodes)   // without the ones the user deleted
        val now = System.currentTimeMillis()
        val list = nodes.map { it.name + "|" + it.addr + ":" + it.port }.sorted().hashCode()
        val key = "short_" + g.id; val was = Store.str(c, key, "").split('@')
        val before = was.getOrNull(1)?.toLongOrNull()?.takeIf { was[0] == "$list" }
        if (g.updated == 0L || !looksCut(had, got) || !auto || (before != null && now - before > 6 * 3600_000L)) { if (was.size == 2) Store.setStr(c, key, ""); return false }
        if (before == null) Store.setStr(c, key, "$list@$now")
        return true
    }
    /** Pure, unit-tested. */
    internal fun looksCut(had: Int, got: Int) = had >= 4 && got * 3 <= had * 2

    /** Why a finished download must not be saved, or null. [nowUrl] = the subscription's link now
     *  (null = deleted meanwhile). Pure, unit-tested. */
    internal fun saveProblem(downloadedUrl: String, nowUrl: String?): String? = when {
        nowUrl == null -> "subscription was removed, update ignored"
        nowUrl != downloadedUrl -> "its link was changed during the download, old download ignored"
        else -> null
    }

    /** "Update all": three subscriptions at a time, so one slow panel does not hold up the others.
     *  [step] after each one. Returns (updated, names that failed). Runs on the caller's background thread. */
    fun updateAll(c: Context, step: () -> Unit): Pair<Int, List<String>> {
        val all = Store.groups(c).filter { it.id != "default" && it.url.isNotEmpty() }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
        try {
            val jobs = all.map { g -> g to pool.submit<Boolean> {
                try {
                    // already updating by itself (automatic update): wait for that one, then look at its date
                    val was = g.updated
                    val r = run(c, g)
                    if (r != null) !r.nodes.isNullOrEmpty()
                    else {
                        val t0 = System.currentTimeMillis()
                        while (busy(g.id) && System.currentTimeMillis() - t0 < 120_000L) Thread.sleep(300)
                        (Store.groups(c).firstOrNull { it.id == g.id }?.updated ?: 0L) > was
                    }
                } finally { step() }
            } }
            val done = jobs.map { (g, j) -> g.name to (try { j.get() } catch (e: Exception) { false }) }
            return done.count { it.second } to done.filter { !it.second }.map { it.first }
        } finally { pool.shutdown() }
    }

    /** Update every subscription that is due, one after another, in the background.
     *  Cheap to call often: it looks at most every 10 minutes ([now] = the app was opened: look now). */
    fun autoAll(c0: Context, now0: Boolean = false) {
        val c = c0.applicationContext
        val now = System.currentTimeMillis()
        if (!now0 && now - lastAutoCheck < 10 * 60_000L && now >= lastAutoCheck) return
        lastAutoCheck = now
        if (!autoOn(c)) return
        if (!autoRunning.compareAndSet(false, true)) return
        Thread {
            try {
                val every = everyMin(c)
                for (g in Store.groups(c)) {
                    if (g.id == "default" || g.url.isEmpty()) continue
                    val t = System.currentTimeMillis()
                    if (!due(t, g.updated, every, autoOn(c), g.auto, lastTry[g.id] ?: 0L)) continue
                    lastTry[g.id] = t
                    run(c, g, auto = true)
                }
            } catch (e: Throwable) { } finally { autoRunning.set(false) }
        }.start()
    }
}
