package com.rex.vpn

import android.content.Context

/**
 * So that a server which counts devices sees one phone, also with several parallel tunnels or a ping beside them: two random numbers,
 * made once and saved. They say nothing about the phone or its user, and go only into DNS tunnels.
 */
object PhoneId {
    private val HEX = Regex("[0-9a-f]{6}")
    private const val STEP = 3810L * 65536

    /** What SSH inside a DNS tunnel names itself. It is part of the key exchange: set it before the connection, never change it after. */
    @Synchronized fun ssh(c: Context): String =
        "SSH-2.0-Go rx=" + (Store.str(c, "rxid", "").takeIf { HEX.matches(it) } ?: "%06x".format(java.util.Locale.US, rnd.nextInt(1 shl 24)).also { Store.setStr(c, "rxid", it) })

    @Synchronized private fun base(c: Context): Long = Store.str(c, "rxconv", "").toLongOrNull()?.takeIf { it in 1 until STEP }
        ?: (rnd.nextInt(3810) * 65536L + 1 + rnd.nextInt(65535)).also { Store.setStr(c, "rxconv", it.toString()) }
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
    fun convs(c: Context, tunnel: Int): String { val b = base(c); return turns(tunnel, starts.getAndIncrement(tunnel + 1)).joinToString(",") { conv(b, it).toString() } }
}
