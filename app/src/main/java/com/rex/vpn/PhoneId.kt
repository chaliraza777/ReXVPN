package com.rex.vpn

import android.content.Context

/**
 * So that a server which counts devices sees one phone, also with several parallel tunnels or a ping beside them: two random numbers.
 * They say nothing about the phone or its user, and go only into DNS tunnels. The one for SSH is saved (it travels inside the encryption),
 * the one for V2Ray + DNS can be read in the DNS queries, so it is a new one for every connection, see [Base].
 */
object PhoneId {
    private val HEX = Regex("[0-9a-f]{6}")
    private const val STEP = 3810L * 65536

    /** What SSH inside a DNS tunnel names itself. It is part of the key exchange: set it before the connection, never change it after. */
    @Synchronized fun ssh(c: Context): String =
        "SSH-2.0-Go rx=" + (Store.str(c, "rxid", "").takeIf { HEX.matches(it) } ?: "%06x".format(java.util.Locale.US, rnd.nextInt(1 shl 24)).also { Store.setStr(c, "rxid", it) })

    /**
     * The base number of the connection that runs: the same one for all its tunnels, their restarts and the pings beside it. When nothing has
     * used it for [REST], the next connection gets a new one, so nobody on the way can tell the phone again from one day to the next. Not at
     * once: the server still knows the old tunnels for a while, and a quick reconnect with another number would be a second phone for it.
     * [load] and [save] keep it for an app that the phone ends in the middle of a connection ("1" at the end = it was in use; good for a [DAY]).
     */
    internal class Base(private val load: () -> String, private val save: (String) -> Unit, private val now: () -> Long, private val new: () -> Long) {
        private var base = 0L; private var at = 0L; private var open = false; private var running = 0
        @Synchronized fun take(): Long {
            if (base == 0L) load().split(':').mapNotNull { it.toLongOrNull() }.let { if (it.size == 3 && it[0] in 1 until STEP) { base = it[0]; at = it[1]; open = it[2] == 1L } }
            if (base == 0L || running == 0 && now() - at !in 0 until (if (open) DAY else REST)) base = new()
            running++; keep(true); return base
        }
        @Synchronized fun done() { if (running > 0 && --running == 0) keep(false) }
        private fun keep(o: Boolean) { at = now(); open = o; save("$base:$at:" + if (o) 1 else 0) }
    }
    internal const val REST = 10 * 60_000L
    internal const val DAY = 24 * 3600_000L
    @Volatile private var held: Base? = null
    @Synchronized private fun base(c: Context): Base = held ?: c.applicationContext.let { a ->
        Base({ Store.str(a, "rxconv", "") }, { Store.setStr(a, "rxconv", it) }, { System.currentTimeMillis() }, { rnd.nextInt(3810) * 65536L + 1 + rnd.nextInt(65535) }).also { held = it } }
    private val rnd = java.security.SecureRandom()

    /** KCP conversation number [i] (0..16) of this phone: all of them are the same phone for the server, and yet different. */
    internal fun conv(base: Long, i: Int) = base + i * STEP

    /**
     * The numbers for one tunnel, taken in turn by its engine (a server mixes up two sessions with the same one): 0 to 9 for the tunnels
     * [tunnel] 0..4, two each, and 10 to 16 for pings ([tunnel] -1). [start] counts the starts, so that the next one begins with the other.
     */
    internal fun turns(tunnel: Int, start: Int): List<Int> =
        if (tunnel < 0) (start and 0xffff).let { listOf(10 + it % 7, 10 + (it + 3) % 7) } else (start and 1).let { listOf(tunnel + 5 * it, tunnel + 5 * (1 - it)) }
    private val starts = java.util.concurrent.atomic.AtomicIntegerArray(Node.MOST_PAR + 1)
    /** For one engine that starts now; call [done] when it has ended. */
    fun convs(c: Context, tunnel: Int): String { val b = base(c).take(); return turns(tunnel, starts.getAndIncrement(tunnel + 1)).joinToString(",") { conv(b, it).toString() } }
    fun done(c: Context) = base(c).done()
}
