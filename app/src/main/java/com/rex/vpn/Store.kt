package com.rex.vpn

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class Profile(val id: String, var group: String, var link: String, var ping: Int = -1, var used: Long = 0,
              var usedUp: Long = 0, var usedDown: Long = 0) {   // used = lifetime total; up/down split (older saves have total only)
    val node: Node? get() = Node.parse(link)
}

class Group(val id: String, var name: String, var url: String, var pin: String = "", var up: Long = 0, var down: Long = 0, var total: Long = 0, var expire: Long = 0,
            /** Configs the user deleted from this subscription (by link and by key): a refresh never brings them back. */
            val hidden: MutableSet<String> = mutableSetOf()) {
    /** When this subscription was last downloaded (epoch ms, 0 = never). */
    var updated = 0L
    /** Auto update this subscription (the switch on the Subscriptions screen). */
    var auto = true
    /** A tab the user made himself: no link behind it. */
    val own get() = id != "default" && url.isEmpty()
}

/**
 * Configs, subscription groups and settings, kept in app-private storage.
 * Profiles and groups (server credentials, subscription URLs) are encrypted at rest with an
 * Android Keystore AES-GCM key; older plaintext values are read once and rewritten encrypted.
 * If the Keystore does not work, nothing is ever written as plain text (see [saveLocked]).
 */
object Store {
    private fun p(c: Context) = c.getSharedPreferences("rv", Context.MODE_PRIVATE)
    /** The data counters have a small file of their own: they are written all the time, and Android writes a whole
     *  file each time. In the file above that was every config again, megabytes with a big list. */
    private fun q(c: Context) = c.getSharedPreferences("rv_use", Context.MODE_PRIVATE)
    private fun file(c: Context, k: String) = if (k == "usage_hist") q(c) else p(c)

    /** Goes up when the saved configs or subscriptions change: whoever keeps a copy looks here, not in the storage. */
    val rev: Int get() = revs.get()
    private val revs = java.util.concurrent.atomic.AtomicInteger()

    private fun key(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry("rex_vpn_store", null) as? java.security.KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(android.security.keystore.KeyGenParameterSpec.Builder("rex_vpn_store",
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }

    @Volatile private var encWarned = false

    /** Encrypt with the Keystore key: a few tries (the Keystore can be briefly busy, e.g. right
     *  after boot). null = it could not be encrypted: the caller must NOT write it as plain text. */
    private fun encText(t: String): String? {
        // Just failed: do not stall every read and save with new tries; look again after 20 s.
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastEncFail > 0 && now - lastEncFail < 20_000L) return null
        for (i in 1..3) {
            try {
                val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
                val out = "enc1:" + android.util.Base64.encodeToString(cipher.iv + cipher.doFinal(t.toByteArray(Charsets.UTF_8)), android.util.Base64.NO_WRAP)
                lastEncFail = 0L
                return out
            } catch (e: Exception) { if (i < 3) try { Thread.sleep(60L * i) } catch (x: InterruptedException) { } }
        }
        lastEncFail = android.os.SystemClock.elapsedRealtime()
        return null
    }
    @Volatile private var lastEncFail = 0L

    /** What came out of a locked value: the text, "the Keystore can not do it now", or "never again". */
    private class Dec(val text: String?, val lost: Boolean)

    /** Open a locked value: a few tries, as the Keystore can be briefly busy (e.g. right after a
     *  phone start). Never makes a new key: that would destroy the only key the old values have. */
    private fun decText(t: String): Dec {
        val raw = try { android.util.Base64.decode(t.substring(5), android.util.Base64.NO_WRAP) } catch (e: Exception) { return Dec(null, true) }
        if (raw.size < 28) return Dec(null, true)
        var lost = false
        for (i in 1..3) {
            try {
                val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                val k = (ks.getEntry("rex_vpn_store", null) as? java.security.KeyStore.SecretKeyEntry)?.secretKey
                if (k == null) lost = true
                else {
                    val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(javax.crypto.Cipher.DECRYPT_MODE, k, javax.crypto.spec.GCMParameterSpec(128, raw.copyOfRange(0, 12)))
                    return Dec(String(cipher.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8), false)
                }
            } catch (e: Exception) { lost = e is javax.crypto.BadPaddingException }   // wrong key or damaged data
            if (i < 3) try { Thread.sleep(60L * i) } catch (x: InterruptedException) { }
        }
        return Dec(null, lost)
    }

    /** Saved values the Keystore can not open right now (since when). They stay untouched on disk: what
     *  is saved meanwhile waits in [unsaved] and is joined to them when the Keystore works again. */
    private val waiting = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val opener = java.util.concurrent.atomic.AtomicBoolean(false)

    /** true = saved configs exist but can not be opened at this moment. */
    val unreadable get() = waiting.isNotEmpty()
    /** The same, and it already takes so long that the user should be told. */
    val unreadableLong get() = waiting.values.any { android.os.SystemClock.elapsedRealtime() - it > 8000 }

    /** Two saved lists as one: everything in [old], then what [now] has that [old] has not (by id).
     *  Anything that is not a list: [old] stays. Pure, tested. */
    internal fun joinSaved(old: String, now: String?): String {
        val a = try { JSONArray(old) } catch (e: Exception) { return old }
        val b = try { JSONArray(now ?: return old) } catch (e: Exception) { return old }
        val ids = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id") }.toHashSet()
        for (i in 0 until b.length()) b.optJSONObject(i)?.let { if (ids.add(it.optString("id"))) a.put(it) }
        return a.toString()
    }

    /** Keep a value that can never be opened again aside, and free its place. */
    private fun setAside(c: Context, k: String, raw: String) {
        try {
            val e = file(c, k).edit()
            if (file(c, k).getString(k + "_corrupt", null) == null) e.putString(k + "_corrupt", raw)
            if (k == "profiles" || k == "groups") e.putBoolean("lost_note", true)
            e.remove(k).commit()
            opened.remove(k); revs.incrementAndGet()
        } catch (e: Exception) { }
        Core.log("Note: stored " + k + " could not be decrypted and was kept aside")
    }

    /** The user must be told once that saved configs were lost. */
    fun lostNote(c: Context): Boolean = p(c).getBoolean("lost_note", false).also { if (it) p(c).edit().remove("lost_note").apply() }

    @Synchronized private fun openAgain(c: Context, k: String) {
        val raw = file(c, k).getString(k, null)
        val r = if (raw == null) Dec(null, false) else decText(raw)
        if (raw != null && r.text == null && !r.lost) return   // still not working
        val mine = unsaved.remove(k)
        waiting.remove(k)
        if (r.lost && raw != null) setAside(c, k, raw)
        if (mine != null) putSecret(c, k, if (r.text != null) joinSaved(r.text, mine) else mine)
        revs.incrementAndGet()
        if (r.text != null) Core.log("Secure storage works again: saved " + k + " opened")
    }

    /** Try the waiting values again in the background until they open; the screen then reloads. */
    private fun openLater(c0: Context) {
        if (!opener.compareAndSet(false, true)) return
        val c = c0.applicationContext
        Thread {
            try {
                var n = 0
                while (waiting.isNotEmpty()) {
                    Thread.sleep(1000L * (++n).coerceAtMost(15))
                    val before = waiting.size
                    waiting.keys.toList().forEach { openAgain(c, it) }
                    if (waiting.size != before) Core.subsVersion++
                    Core.changed()
                }
            } catch (e: Throwable) { } finally { opener.set(false) }
            if (waiting.isNotEmpty()) openLater(c)
        }.apply { isDaemon = true }.start()
    }

    /** Give the Keystore a moment (background threads only). false = the configs still can not be opened. */
    fun waitReadable(c: Context, maxMs: Long, go: () -> Boolean): Boolean {
        profiles(c); groups(c)
        val t0 = android.os.SystemClock.elapsedRealtime()
        while (unreadable && go() && android.os.SystemClock.elapsedRealtime() - t0 < maxMs) Thread.sleep(200)
        return !unreadable
    }

    /** The user gave up on configs that do not open: start with an empty list and a new key. */
    @Synchronized fun startFresh(c: Context) {
        val ks = waiting.keys.toList()
        if (ks.isEmpty()) return
        for (k in ks) { file(c, k).getString(k, null)?.let { setAside(c, k, it) }; waiting.remove(k) }
        p(c).edit().remove("lost_note").apply()   // the user knows
        val others = opened.filterKeys { it !in ks }   // open in memory, but locked with the key that goes now
        opened.clear()
        try { java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("rex_vpn_store") } catch (e: Exception) { }
        lastEncFail = 0L
        for ((k, v) in others) putSecret(c, k, v.second)
        for (k in ks) unsaved[k]?.let { putSecret(c, k, it) }
        Core.subsVersion++; Core.changed()
    }

    /** Values that could not be saved locked (Keystore not working): kept in memory only, never
     *  written as plain text, and saved locked at the next chance (next save or read). */
    private val unsaved = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** The save rule (pure, unit-tested): write the locked value, or keep it in [pending] and write
     *  nothing. true = written to disk. */
    internal fun saveLocked(k: String, v: String, enc: (String) -> String?, write: (String) -> Unit,
                            pending: MutableMap<String, String>): Boolean {
        val e = enc(v)
        if (e == null || !e.startsWith("enc1:")) { pending[k] = v; return false }
        write(e)
        pending.remove(k)
        return true
    }

    /** The last opened text of each locked value, with the locked text it came from. Every look at the configs
     *  opened the whole list with the phone's secure chip again: slow and hot with hundreds of configs. */
    private val opened = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()

    private fun secret(c: Context, k: String, d: String): String {
        if (waiting.containsKey(k)) return unsaved[k] ?: d
        if (unsaved.containsKey(k)) synchronized(this) {
            // Keystore was down at the last save: try to save it locked now.
            unsaved[k]?.let { v -> putSecret(c, k, v); return v }
        }
        val raw = try { file(c, k).getString(k, null) } catch (e: Exception) { null } ?: return d
        if (raw.startsWith("enc1:")) {
            opened[k]?.let { (locked, text) -> if (locked == raw) return text }
            decText(raw).let { r -> r.text?.let { opened[k] = raw to it; return it }
                synchronized(this) {
                    if (file(c, k).getString(k, null) != raw) return secret(c, k, d)   // saved anew meanwhile
                    if (r.lost) { setAside(c, k, raw); return d }
                    if (waiting.putIfAbsent(k, android.os.SystemClock.elapsedRealtime()) == null)
                        Core.log("Note: the phone's secure storage does not open the saved " + k + " right now. They are safe; trying again…")
                }
                openLater(c)
                return unsaved[k] ?: d
            }
        }
        // Plain text from an older version: rewrite it locked now. If the Keystore does not work,
        // it stays as it was (never a new plain copy) until a locked save works.
        putSecret(c, k, raw)
        return raw
    }

    private fun putSecret(c: Context, k: String, v: String) {
        try { put(c, k, v) } finally { if (k != "usage_hist") revs.incrementAndGet() }   // after the write: a reader never keeps old data as new
    }

    private fun put(c: Context, k: String, v: String) {
        if (waiting.containsKey(k)) { unsaved[k] = v; return }   // never write over saved data that just can not be opened now
        // nothing changed since the last save: no new locking, no new write
        opened[k]?.let { (locked, text) -> if (text == v && !unsaved.containsKey(k) && file(c, k).getString(k, null) == locked) return }
        val ok = saveLocked(k, v, ::encText, { e -> file(c, k).edit().putString(k, e).apply(); opened[k] = e to v }, unsaved)
        if (!ok && !encWarned) {
            encWarned = true
            Core.log("Note: the phone's secure storage is not working right now: changes are kept until the app closes and saved locked as soon as it works (never as plain text)")
        }
        if (ok && encWarned && unsaved.isEmpty()) { encWarned = false; Core.log("Note: secure storage works again: all changes are saved locked") }
    }

    /** Random token only this app knows: internal CONNECT/TOGGLE intents carry it, other apps cannot forge it. */
    fun internalToken(c: Context): String {
        var t = secret(c, "itoken", "")
        if (t.isEmpty()) {
            t = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
            putSecret(c, "itoken", t)
        }
        return t
    }


    /** Pure JSON round-trip (unit-tested). Corrupt / half-written entries are dropped, not shown as empty configs. */
    internal fun encodeProfiles(l: List<Profile>): String {
        val a = JSONArray()
        for (x in l) a.put(JSONObject().put("id", x.id).put("g", x.group).put("link", x.link).put("ping", x.ping).put("used", x.used).put("up", x.usedUp).put("down", x.usedDown))
        return a.toString()
    }

    internal fun decodeProfiles(json: String): MutableList<Profile> {
        val a = try { JSONArray(json) } catch (e: Exception) { return mutableListOf() }
        val seen = HashSet<String>()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Profile(it.optString("id"), it.optString("g", "default").ifEmpty { "default" }, it.optString("link"), it.optInt("ping", -1), it.optLong("used", 0).coerceAtLeast(0),
                it.optLong("up", 0).coerceAtLeast(0), it.optLong("down", 0).coerceAtLeast(0)) }
            .filter { it.id.isNotEmpty() && it.link.isNotEmpty() && seen.add(it.id) }
            .toMutableList()
    }

    fun profiles(c: Context): MutableList<Profile> = withAdded(decodeProfiles(secret(c, "profiles", "[]")), added(c))

    /** Always called with a list from [profiles]: its counters already hold what [addUsed] noted. */
    @Synchronized fun saveProfiles(c: Context, l: List<Profile>) {
        val a = added(c)
        if (a.isNotEmpty()) {
            if (unreadable) l.forEach { a.remove(it.id) } else a.clear()   // configs that can not be read now: theirs stay
            q(c).edit().putString("add", encodeAdded(a)).apply()
        }
        putSecret(c, "profiles", encodeProfiles(l))
    }

    /** Data used since the configs were last saved: config id to (down, up). */
    private fun added(c: Context): MutableMap<String, Pair<Long, Long>> = decodeAdded(try { q(c).getString("add", "") ?: "" } catch (e: Exception) { "" })
    internal fun encodeAdded(m: Map<String, Pair<Long, Long>>): String =
        JSONObject().also { o -> m.forEach { (k, v) -> o.put(k, JSONArray().put(v.first).put(v.second)) } }.toString()
    internal fun decodeAdded(s: String): MutableMap<String, Pair<Long, Long>> {
        val o = try { JSONObject(s) } catch (e: Exception) { return HashMap() }
        val m = HashMap<String, Pair<Long, Long>>()
        for (k in o.keys()) o.optJSONArray(k)?.let { m[k] = it.optLong(0).coerceAtLeast(0) to it.optLong(1).coerceAtLeast(0) }
        return m
    }
    internal fun withAdded(l: MutableList<Profile>, a: Map<String, Pair<Long, Long>>): MutableList<Profile> {
        if (a.isNotEmpty()) for (x in l) a[x.id]?.let { (down, up) -> x.used += down + up; x.usedDown += down; x.usedUp += up }
        return l
    }

    /** Read, change and save the configs as ONE step. Two saves at the same moment (a subscription
     *  download, a ping, an edit) used to write over each other, and a delete or edit was lost. */
    @Synchronized fun <T> editProfiles(c: Context, change: (MutableList<Profile>) -> T): T {
        val l = profiles(c)
        val r = change(l)
        saveProfiles(c, l)
        return r
    }

    /** The same for the subscriptions. */
    @Synchronized fun <T> editGroups(c: Context, change: (MutableList<Group>) -> T): T {
        val l = groups(c)
        val r = change(l)
        saveGroups(c, l)
        return r
    }

    /** The tabs in the order [ids] (Default always stays first). Pure, unit-tested. */
    internal fun ordered(gs: List<Group>, ids: List<String>): List<Group> { val at = ids.withIndex().associate { it.value to it.index }; return gs.sortedBy { if (it.id == "default") -1 else at[it.id] ?: Int.MAX_VALUE } }

    /** Move the configs of a tab to Default and remove the tab. */
    @Synchronized fun dissolve(c: Context, id: String) {
        if (id == "default") return
        saveProfiles(c, profiles(c).map { p -> if (p.group != id) p else Profile(p.id, "default", p.link, p.ping, p.used).also { it.usedDown = p.usedDown; it.usedUp = p.usedUp } })
        saveGroups(c, groups(c).filter { it.id != id })
    }

    /** Delete a subscription with its configs. If the chosen config was one of them, the first
     *  config left becomes the chosen one. */
    @Synchronized fun deleteGroup(c: Context, id: String) {
        if (id == "default") return
        saveGroups(c, groups(c).filter { it.id != id })
        val left = profiles(c).filter { it.group != id }
        saveProfiles(c, left)
        reselect(c, left)
    }

    private fun reselect(c: Context, l: List<Profile>) {
        val sel = p(c).getString("sel", "") ?: ""
        if (l.none { it.id == sel }) select(c, l.firstOrNull()?.id ?: "")
    }

    /** true = the phone's secure storage does not work right now: changes are only in memory. */
    val storageBroken get() = encWarned

    @Synchronized fun add(c: Context, group: String, nodes: List<Node>): Int {
        val l = profiles(c)
        for (n in nodes) l.add(Profile(UUID.randomUUID().toString(), group, n.toLink()))
        saveProfiles(c, l)
        if (selected(c) == null && l.isNotEmpty()) select(c, l.first().id)
        return nodes.size
    }

    /**
     * Subscription refresh: the group's configs become [nodes], but a config that is still
     * there keeps its id (matched by exact link, then by type + name + server), so the chosen
     * config, its usage and the user's order of other groups stay. Ping is kept only for an
     * unchanged link. Returns true when the chosen config was in this group and is gone
     * (then the group's first config is chosen).
     */
    @Synchronized fun replaceGroup(c: Context, group: String, nodes: List<Node>): Boolean {
        val all = profiles(c)
        val sel = p(c).getString("sel", "") ?: ""
        val selWasHere = all.any { it.id == sel && it.group == group }
        val hid = groups(c).firstOrNull { it.id == group }?.hidden ?: emptySet<String>()
        val links = keepPins(all.filter { it.group == group }.map { it.link },
            nodes.map { it.toLink() }.filter { l -> l !in hid && subKey(l) !in hid })
        val l = mergeGroup(all, group, links, { subKey(it) }, { UUID.randomUUID().toString() }, LOOSE)
        saveProfiles(c, l)
        if (l.none { it.id == sel }) {
            (l.firstOrNull { it.group == group } ?: l.firstOrNull())?.let { select(c, it.id) }
            return selWasHere
        }
        return false
    }

    /**
     * The panel's link of a self-signed server ("insecure") has no certificate pin; the app read it and
     * saved it in the config. Such a link is still the same config: keep the saved one. Without this
     * every refresh looked like a change and reconnected the VPN. Pure, tested.
     */
    internal fun keepPins(old: List<String>, links: List<String>): List<String> {
        val bare = HashMap<String, String>()
        for (l in old) {
            val n = Node.parse(l) ?: continue
            if (n.locked || !n.insecure || n.pcs.isEmpty()) continue
            n.pcs = ""
            bare[n.toLink()] = l
        }
        return links.map { bare[it] ?: it }
    }

    /**
     * Move config [id] by [by] places among the configs of its own group (Int.MIN_VALUE = to the
     * top of its group). Null when it can't move. Pure, unit-tested.
     */
    internal fun moveInGroup(all: List<Profile>, id: String, by: Int, whole: Boolean = false): MutableList<Profile>? {
        val p = all.firstOrNull { it.id == id } ?: return null
        if (whole) {   // Default showing every config: move in the full list
            val l = all.toMutableList(); val i = l.indexOfFirst { it.id == id }
            val j = if (by == Int.MIN_VALUE) 0 else (i + by).coerceIn(0, l.size - 1)
            if (j == i) return null
            l.removeAt(i); l.add(j, p); return l
        }
        val mine = all.filter { it.group == p.group }.toMutableList()
        val i = mine.indexOfFirst { it.id == id }
        val j = if (by == Int.MIN_VALUE) 0 else (i + by).coerceIn(0, mine.size - 1)
        if (j == i) return null
        mine.removeAt(i); mine.add(j, p)
        var k = 0
        return all.map { if (it.group == p.group) mine[k++] else it }.toMutableList()
    }

    /** Same config across refreshes even if one field changed: protocol + name + server. */
    /** How many of [nodes] would come into the list: the ones the user deleted stay away. */
    fun wanted(c: Context, group: String, nodes: List<Node>): Int { val hid = groups(c).firstOrNull { it.id == group }?.hidden ?: return nodes.size; return nodes.count { val l = it.toLink(); l !in hid && subKey(l) !in hid } }
    internal fun subKey(link: String): String =
        try { Node.parse(link)?.let { n -> n.type + "|" + n.name + "|" + n.addr + ":" + n.port } } catch (e: Exception) { null } ?: link

    /** The server moved (same name) or was renamed (same address). Used only when exactly one old and one new config fit. */
    private val LOOSE: List<(String) -> String?> = listOf(
        { l -> Node.parse(l)?.let { n -> if (n.name.isEmpty()) null else n.type + "|" + n.name } },
        { l -> Node.parse(l)?.let { n -> n.type + "|" + n.addr + ":" + n.port + "|" + n.id } })

    /** "Parallel tunnels" is the user's own choice: a link of the panel that says nothing about it keeps what was chosen. */
    internal fun keepPar(was: String, now: String): String {
        if (was == now || "par=" !in was || "par=" in now) return now
        val a = Node.parse(was) ?: return now; val b = Node.parse(now) ?: return now
        if (a.par < 2 || a.type != b.type || b.locked) return now
        b.par = a.par; return b.toLink()
    }

    /**
     * Pure merge behind [replaceGroup] (unit-tested). Two passes: every unchanged link keeps its
     * own config first, only then do changed links find theirs by key — so configs of the same
     * server can never swap ids (and with it the selection, usage and ping). Kept configs stay
     * in the user's own order (moved / sorted by hand); new ones come after them.
     */
    internal fun mergeGroup(all: List<Profile>, group: String, links: List<String>,
                            key: (String) -> String, newId: () -> String, loose: List<(String) -> String?> = emptyList()): MutableList<Profile> {
        val old = all.filter { it.group == group }
        val byLink = HashMap<String, ArrayDeque<Profile>>()
        val byKey = HashMap<String, ArrayDeque<Profile>>()
        for (p in old) { byLink.getOrPut(p.link) { ArrayDeque() }.add(p); byKey.getOrPut(key(p.link)) { ArrayDeque() }.add(p) }
        val taken = HashSet<String>()
        fun take(m: Map<String, ArrayDeque<Profile>>, k: String): Profile? {
            val q = m[k] ?: return null
            while (q.isNotEmpty()) { val p = q.removeFirst(); if (taken.add(p.id)) return p }
            return null
        }
        val match = arrayOfNulls<Profile>(links.size)
        for ((i, link) in links.withIndex()) match[i] = take(byLink, link)
        // Changed links: several configs can share one key (same name and server). Each takes the
        // old config whose link is most alike, so usage and selection stay with the right one.
        fun alike(a: String, b: String): Int {
            var p = 0; while (p < a.length && p < b.length && a[p] == b[p]) p++
            var q = 0; while (q < a.length - p && q < b.length - p && a[a.length - 1 - q] == b[b.length - 1 - q]) q++
            return p + q
        }
        for ((i, link) in links.withIndex()) if (match[i] == null) {
            val q = byKey[key(link)] ?: continue
            val best = q.filter { it.id !in taken }.maxByOrNull { alike(it.link, link) } ?: continue
            taken.add(best.id); q.remove(best); match[i] = best
        }
        for (k in loose) {
            val was = old.filter { it.id !in taken }.groupBy { k(it.link) }
            val now = links.indices.filter { match[it] == null }.groupBy { k(links[it]) }
            for ((x, l) in now) { val o = was[x]; if (x != null && l.size == 1 && o?.size == 1) { match[l[0]] = o[0]; taken.add(o[0].id) } }
        }
        val made = links.mapIndexed { i, new ->
            val p = match[i]; val link = if (p == null) new else keepPar(p.link, new)
            if (p == null) Profile(newId(), group, link)
            else Profile(p.id, group, link, if (p.link == link) p.ping else -1, p.used, p.usedUp, p.usedDown)
        }
        val oldOrder = old.withIndex().associate { it.value.id to it.index }
        val fresh = made.filter { it.id in oldOrder }.sortedBy { oldOrder[it.id] } + made.filter { it.id !in oldOrder }
        val out = mutableListOf<Profile>()
        var placed = false
        for (p in all) {
            if (p.group != group) out.add(p)
            else if (!placed) { out.addAll(fresh); placed = true }
        }
        if (!placed) out.addAll(fresh)
        return out
    }

    internal fun encodeGroups(l: List<Group>): String {
        val a = JSONArray()
        for (g in l) if (g.id != "default" && g.id.isNotEmpty()) a.put(JSONObject().put("id", g.id).put("name", g.name).put("url", g.url).put("pin", g.pin).put("up", g.up).put("down", g.down).put("total", g.total).put("expire", g.expire)
            .put("hid", JSONArray(g.hidden.toList())).put("upd", g.updated).put("auto", g.auto))
        return a.toString()
    }

    internal fun decodeGroups(json: String): MutableList<Group> {
        val a = try { JSONArray(json) } catch (e: Exception) { JSONArray() }
        val l = mutableListOf(Group("default", "Default", ""))
        val seen = hashSetOf("default")
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { o -> Group(o.optString("id"), o.optString("name"), o.optString("url"), o.optString("pin"), o.optLong("up").coerceAtLeast(0), o.optLong("down").coerceAtLeast(0), o.optLong("total").coerceAtLeast(0), o.optLong("expire").coerceAtLeast(0),
                o.optJSONArray("hid")?.let { h -> (0 until h.length()).map { h.optString(it) }.filter { it.isNotEmpty() }.toMutableSet() } ?: mutableSetOf())
                .also { g -> g.updated = o.optLong("upd").coerceAtLeast(0); g.auto = o.optBoolean("auto", true) } }
            .filter { it.id.isNotEmpty() && seen.add(it.id) }
            .forEach { l.add(it) }
        return l
    }

    fun groups(c: Context): MutableList<Group> = decodeGroups(secret(c, "groups", "[]"))

    @Synchronized fun saveGroups(c: Context, l: List<Group>) = putSecret(c, "groups", encodeGroups(l))

    /** A subscription link we accept: http(s) with a real host, no spaces. */
    internal fun validSubUrl(u: String): Boolean {
        val s = u.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return false
        val uri = try { java.net.URI(s) } catch (e: Exception) { return false }
        if (!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) return false
        if (uri.host.isNullOrEmpty()) return false
        return uri.port == -1 || uri.port in 1..65535
    }

    /**
     * Edit a subscription's name and/or link in place. The group's identity (id, so its
     * configs and tab stay attached) and its usage figures are preserved; a blank name
     * keeps the old one. The pinned panel certificate is kept only while the link still
     * points at the same host — a new host must confirm its own certificate on update.
     * Returns the edited group, or null (nothing changed) for an unknown id / bad link.
     */
    internal fun editGroup(groups: MutableList<Group>, id: String, name: String, url: String): Group? {
        val g = groups.firstOrNull { it.id == id && it.id != "default" } ?: return null
        val u = url.trim()
        if (!validSubUrl(u)) return null
        val host = { s: String -> try { java.net.URI(s).host?.lowercase() } catch (e: Exception) { null } }
        if (host(u) != host(g.url)) g.pin = ""
        if (u != g.url) { g.hidden.clear(); g.updated = 0 }   // a new link is a new list: deleted configs may come back from it
        g.name = name.trim().ifEmpty { g.name }
        g.url = u
        return g
    }

    /**
     * Cached server-country lookup for the row flag. The preference key is a hash of the
     * host, so no server hostname is stored in plaintext; the value is just code + time.
     */
    fun geoCache(c: Context, host: String): Geo.Cached? =
        Geo.parseCache(str(c, "geo_" + Geo.cacheKey(host), ""), System.currentTimeMillis())

    /** The country seen at the other end of this config, for a config behind a CDN ("" = not seen yet). */
    fun exitCode(c: Context, id: String): String = str(c, "exit_" + Geo.cacheKey(id).take(24), "")
    fun putExitCode(c: Context, id: String, code: String) = setStr(c, "exit_" + Geo.cacheKey(id).take(24), code)

    fun putGeoCache(c: Context, host: String, code: String?) =
        setStr(c, "geo_" + Geo.cacheKey(host), Geo.encodeCache(code, System.currentTimeMillis()))

    /** Delete configs; ones from a subscription are remembered so its refresh does not bring them back. */
    @Synchronized fun deleteProfiles(c: Context, ids: Set<String>) {
        val all = profiles(c)
        val gone = all.filter { it.id in ids }
        val gs = groups(c)
        var changed = false
        for (p in gone) gs.firstOrNull { it.id == p.group && it.id != "default" && !it.own }?.let { g ->
            g.hidden.add(p.link)
            // by key too (survives a changed setting), but only when no other config of this
            // subscription shares that key, so deleting one never hides its neighbours
            val k = subKey(p.link)
            if (all.none { it.id != p.id && it.group == p.group && subKey(it.link) == k }) g.hidden.add(k)
            changed = true
        }
        if (changed) saveGroups(c, gs)
        val left = all.filter { it.id !in ids }
        saveProfiles(c, left)
        reselect(c, left)
    }

    fun selected(c: Context): Profile? { val id = p(c).getString("sel", "") ?: ""; return profiles(c).firstOrNull { it.id == id } }
    fun select(c: Context, id: String) = p(c).edit().putString("sel", id).apply()
    var tab: String = "default"

    /** Add bytes used through a config (kept per config, shown ↑/↓ on its row). */
    @Synchronized fun addUsed(c: Context, id: String, down: Long, up: Long) {
        if (id.isEmpty() || down <= 0 && up <= 0) return
        val a = added(c); val was = a[id] ?: (0L to 0L)
        a[id] = was.first + down.coerceAtLeast(0) to was.second + up.coerceAtLeast(0)
        q(c).edit().putString("add", encodeAdded(a)).apply()
    }

    /** Daily usage history for the Usage card. Encrypted like profiles:
     *  it contains config display names. Starts empty in v1.0.14 — older
     *  usage is never back-filled into days that were not measured. */
    fun usageHist(c: Context): MutableMap<String, UsageHist.Day> {
        p(c).getString("usage_hist", null)?.let { old ->   // from the versions that kept it with the configs
            if (q(c).getString("usage_hist", null) != null || q(c).edit().putString("usage_hist", old).commit()) p(c).edit().remove("usage_hist").apply()
        }
        return UsageHist.decode(secret(c, "usage_hist", "{}"))
    }

    @Synchronized fun recordUsage(
        c: Context, down: Long, up: Long, sessSec: Long,
        longestSec: Long, peakBps: Long, server: String, proto: String
    ) {
        val hist = usageHist(c)
        UsageHist.record(hist, java.time.LocalDate.now(), down, up, sessSec, longestSec, peakBps, server, proto)
        putSecret(c, "usage_hist", UsageHist.encode(hist))
    }

    @Synchronized fun clearUsageHist(c: Context) { p(c).edit().remove("usage_hist").apply(); putSecret(c, "usage_hist", "{}") }

    fun size(b0: Long): String {
        val b = b0.coerceAtLeast(0)
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB"); var v = b / 1024.0; var i = 0
        while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
        return (if (v >= 100) "%.0f" else if (v >= 10) "%.1f" else "%.2f").format(java.util.Locale.US, v) + " " + u[i]
    }

    /** Per-app choice as stored: package names, this app never among them. */
    internal fun selectedApps(csv: String, pkg: String): List<String> =
        csv.split(",").map { it.trim() }.filter { it.isNotEmpty() && it != pkg }.distinct()

    /** "Only selected apps" with none selected must refuse, not tunnel everything (or this app itself). */
    internal fun onlyModeEmpty(mode: String, csv: String, pkg: String) =
        mode == "only" && selectedApps(csv, pkg).isEmpty()

    fun str(c: Context, k: String, d: String) = try { p(c).getString(k, d) ?: d } catch (e: Exception) { d }
    fun setStr(c: Context, k: String, v: String) = p(c).edit().putString(k, v).apply()
    fun flag(c: Context, k: String, d: Boolean) = try { p(c).getBoolean(k, d) } catch (e: Exception) { d }
    /** Written to the phone before this returns (STOP: the app may be killed right after). */
    fun setFlagNow(c: Context, k: String, v: Boolean) { try { p(c).edit().putBoolean(k, v).commit() } catch (e: Exception) { setFlag(c, k, v) } }
    fun setFlag(c: Context, k: String, v: Boolean) = p(c).edit().putBoolean(k, v).apply()
}
