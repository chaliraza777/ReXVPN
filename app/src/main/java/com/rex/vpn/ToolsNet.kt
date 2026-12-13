package com.rex.vpn

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Network engine behind the Tools leak test and speed test.
 *
 * The app process is excluded from its own TUN, so a plain socket from here would
 * always show the real (un-tunnelled) egress. When the VPN is connected the caller
 * therefore passes the port/credentials of the authenticated loopback SOCKS5 inbound
 * that Xray exposes for exactly this purpose, and every probe below is tunnelled
 * through it — the answers then describe what the outside world sees for tunnelled
 * traffic. When disconnected the probes go direct, showing the real IP/DNS.
 *
 * Pure JVM on purpose (no Android classes, no external libraries): the SOCKS5
 * handshake, the DNS-over-TCP query and the HTTP/1.1 exchanges are implemented by
 * hand so this file stays unit-testable on the JVM. All entry points block, so call
 * them off the UI thread; none of them throws — failures land in the result's
 * `error` field (empty on success).
 */
object ToolsNet {

    // ------------------------------------------------------------------ leak test

    data class LeakResult(
        val ip: String,
        val country: String,
        val countryCode: String,
        val isp: String,
        val dnsEgressIp: String,
        val dnsEgressCountryCode: String,
        val error: String,
        val city: String = ""
    )

    /** Exit identity through the same route as the tests (SOCKS tunnel inbound when
     *  connected): public IP, city, country, provider. Proves which egress a speed
     *  test will measure. Never throws; failures land in [LeakResult.error]. */
    fun exitInfo(connected: Boolean, proxyPort: Int, proxyUser: String, proxyPass: String): LeakResult {
        val route = Route(connected, proxyPort, proxyUser, proxyPass)
        return try {
            val body = httpsGet(route, "ipwho.is", "/", LEAK_TIMEOUT_MS)
            val ip = jsonString(body, "ip")
            LeakResult(ip, jsonString(body, "country"), jsonString(body, "country_code"),
                jsonString(body, "isp"), "", "",
                if (ip.isEmpty()) "IP lookup returned no address" else "",
                jsonString(body, "city"))
        } catch (e: Exception) {
            LeakResult("", "", "", "", "", "", "IP lookup failed: ${msg(e)}")
        }
    }

    /**
     * Public IP / country / ISP (ipwho.is) plus the egress IP of the DNS resolver
     * that answers for us (Cloudflare's `whoami.cloudflare` TXT over DNS-over-TCP
     * to 1.1.1.1:53) and that resolver's country. Both probes use the SOCKS5 proxy
     * when [connected] and [proxyPort] is valid, otherwise they go direct.
     * ~8s timeouts per probe. A failed DNS probe only leaves its fields empty;
     * [LeakResult.error] is set when the main IP lookup fails.
     */
    fun leak(connected: Boolean, proxyPort: Int, proxyUser: String, proxyPass: String): LeakResult {
        val route = Route(connected, proxyPort, proxyUser, proxyPass)
        var ip = ""; var country = ""; var code = ""; var isp = ""; var error = ""; var city = ""
        try {
            val body = httpsGet(route, "ipwho.is", "/", LEAK_TIMEOUT_MS)
            ip = jsonString(body, "ip")
            country = jsonString(body, "country")
            code = jsonString(body, "country_code")
            isp = jsonString(body, "isp")          // nested under "connection", unique key
            city = jsonString(body, "city")
            if (ip.isEmpty()) error = "IP lookup returned no address"
        } catch (e: Exception) {
            error = "IP lookup failed: ${msg(e)}"
        }
        var dnsIp = ""; var dnsCode = ""
        try {
            dnsIp = dnsEgress(route)
            if (dnsIp.isNotEmpty()) {
                try {
                    dnsCode = jsonString(httpsGet(route, "ipwho.is", "/$dnsIp", LEAK_TIMEOUT_MS), "country_code")
                } catch (e: Exception) { /* resolver country is a bonus, not fatal */ }
            }
        } catch (e: Exception) { /* empty dns fields signal the failure */ }
        return LeakResult(ip, country, code, isp, dnsIp, dnsCode, error, city)
    }

    /**
     * Pure verdict over a [leak] result. Returns (protected, human detail).
     * [serverCountryCode] is the country the selected server is supposed to be in
     * (null/blank = unknown, then only the DNS check decides and the detail says
     * so). [dnsServers] are the resolver IPs observed/configured for the tunnel,
     * [expectedDns] the ones the tunnel is configured to use; a DNS leak is
     * flagged when resolvers were observed, an expectation exists, and none match.
     */
    fun verdict(
        connected: Boolean,
        ipCountryCode: String,
        serverCountryCode: String?,
        dnsServers: List<String>,
        expectedDns: List<String>
    ): Pair<Boolean, String> {
        if (!connected) return false to "❌ Not protected — VPN is off, this is your real IP/DNS"
        val ipCode = ipCountryCode.trim().uppercase()
        val serverCode = serverCountryCode?.trim()?.uppercase().orEmpty()
            .takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } } ?: ""
        val dns = dnsServers.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        val expected = expectedDns.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()

        val problems = mutableListOf<String>()
        if (serverCode.isNotEmpty() && ipCode.isNotEmpty() && ipCode != serverCode)
            problems += "IP country $ipCode ≠ server country $serverCode"
        if (dns.isNotEmpty() && expected.isNotEmpty() && dns.none { it in expected })
            problems += "DNS resolver ${dns.joinToString(", ")} is not the tunnel DNS (${expected.joinToString(", ")})"

        val notes = mutableListOf<String>()
        if (serverCode.isEmpty()) notes += "server country unknown — country check skipped"
        if (ipCode.isEmpty()) notes += "IP country unknown"
        if (dns.isEmpty()) notes += "no DNS resolver reported"
        else if (expected.isEmpty()) notes += "no expected DNS to compare against"

        return if (problems.isEmpty()) {
            true to "✅ No leak detected" +
                if (notes.isEmpty()) "" else " (${notes.joinToString("; ")})"
        } else {
            false to "❌ Leak detected — " + (problems + notes).joinToString("; ")
        }
    }

    // ----------------------------------------------------------------- speed test

    data class SpeedResult(
        val pingMs: Int,          // median round-trip, -1 when no sample succeeded
        val downMbps: Double,
        val upMbps: Double,
        val server: String,       // Cloudflare colo (cf-meta-colo) or "Cloudflare"
        val error: String,
        val jitterMs: Int = -1,   // mean |Δ| between consecutive ping samples
        val exitIp: String = "",  // egress seen through the same route (VPN exit when connected)
        val provider: String = "",
        val city: String = "",
        val countryCode: String = ""
    )

    /**
     * Full Cloudflare speed test: ping (median of several `__down?bytes=0`
     * round-trips on one warm connection), then download and upload, each over
     * [SPEED_STREAMS] parallel streams through the SOCKS5 proxy when [connected],
     * direct otherwise. Each transfer phase is duration-based — a
     * [SPEED_WARMUP_MS] ms warm-up (ramp-up, excluded from the result) followed by
     * a [SPEED_MEASURE_MS] ms measurement window — and per-request payload sizes
     * are repeated as often as needed, so there is no total data cap: a fast link
     * simply moves more data in the same time. [onProgress] is called from this
     * thread with ("ping"|"download"|"upload", current Mbps) about 10x/s during
     * the transfer phases (a rolling-window rate, so the needle moves smoothly),
     * plus once at the end of each phase; exceptions from it are ignored.
     * [cancelled] is polled throughout; when it turns true the transfers stop
     * promptly and the partial results are returned with error "cancelled".
     * Partial results are likewise kept when a later phase fails.
     */
    fun speed(
        connected: Boolean, proxyPort: Int, proxyUser: String, proxyPass: String,
        cancelled: () -> Boolean = { false },
        onProgress: (phase: String, mbps: Double) -> Unit
    ): SpeedResult {
        val route = Route(connected, proxyPort, proxyUser, proxyPass)
        val server = java.util.concurrent.atomic.AtomicReference("Cloudflare")
        var ping = -1; var jitter = -1; var down = 0.0; var up = 0.0
        val exit = exitInfo(connected, proxyPort, proxyUser, proxyPass)   // same SOCKS route: proves VPN egress
        val errors = mutableListOf<String>()
        fun progress(phase: String, mbps: Double) {
            try { onProgress(phase, mbps) } catch (e: Exception) { /* UI callback must not kill the test */ }
        }
        fun isCancelled(): Boolean =
            try { cancelled() } catch (e: Exception) { false }
        if (isCancelled()) return SpeedResult(-1, 0.0, 0.0, server.get(), "cancelled")

        // ---- ping: one warm-up request, then timed ones on the same connection,
        // so the number is a round-trip, not a TLS handshake.
        try {
            var conn = openTls(route, SPEED_HOST, SPEED_TIMEOUT_MS)
            try {
                val warm = exchange(conn, "GET", "/__down?bytes=0", keepAlive = true)
                colo(warm)?.let { server.set(it) }
                val samples = mutableListOf<Long>()
                var attempts = 0
                while (samples.size < 8 && attempts < 11 && !isCancelled()) {
                    attempts++
                    try {
                        val t0 = System.nanoTime()
                        val r = exchange(conn, "GET", "/__down?bytes=0", keepAlive = true)
                        samples += (System.nanoTime() - t0) / 1_000_000
                        colo(r)?.let { server.set(it) }
                    } catch (e: Exception) {
                        // Server closed the keep-alive connection: reopen (the
                        // handshake stays outside the timed section) and retry.
                        conn.close()
                        if (attempts < 11 && !isCancelled()) conn = openTls(route, SPEED_HOST, SPEED_TIMEOUT_MS)
                    }
                }
                ping = medianMs(samples)
                jitter = jitterMs(samples)
                if (ping < 0 && !isCancelled()) errors += "ping: no sample succeeded"
            } finally {
                conn.close()
            }
        } catch (e: Exception) {
            if (!isCancelled()) errors += "ping: ${msg(e)}"
        }
        progress("ping", 0.0)
        if (isCancelled()) return SpeedResult(ping, down, up, server.get(), "cancelled")

        // ---- download, then upload: parallel streams, duration-based.
        val downPhase = runSpeedPhase(route, "download", ::isCancelled, ::progress) { server.set(it) }
        down = downPhase.mbps
        if (downPhase.cancelled) return SpeedResult(ping, down, up, server.get(), "cancelled")
        downPhase.error?.let { errors += it }
        if (isCancelled()) return SpeedResult(ping, down, up, server.get(), "cancelled")

        val upPhase = runSpeedPhase(route, "upload", ::isCancelled, ::progress) { server.set(it) }
        up = upPhase.mbps
        if (upPhase.cancelled) return SpeedResult(ping, down, up, server.get(), "cancelled")
        upPhase.error?.let { errors += it }

        return SpeedResult(ping, down, up, server.get(), errors.joinToString("; "),
            jitter, exit.ip, exit.isp, exit.city, exit.countryCode)
    }

    /** Thrown inside a transfer loop to unwind a stream the moment we stop. */
    private class TransferStopped : Exception() {
        override fun fillInStackTrace(): Throwable = this
    }

    private class PhaseOutcome(val mbps: Double, val error: String?, val cancelled: Boolean)

    /**
     * One transfer phase ("download" or "upload"): [SPEED_STREAMS] worker threads
     * each keep a TLS connection busy — repeating `__down`/`__up` requests whenever
     * one finishes early — until the warm-up + measurement window elapses, while
     * this thread samples the aggregate byte counter ~10x/s for progress. The
     * result is the rate over the measurement window only (warm-up excluded by
     * interpolating the counter at the boundary); a phase cut short (cancel, or
     * every stream dying) reports the rate over whatever window it did run.
     * A stream that never moves a byte fails fast; one that drops mid-transfer
     * reconnects a few times before giving up, and the phase only reports an
     * error when nothing moved or it ended early. On cancel/time-up the live
     * sockets are closed so blocked reads/writes unwind promptly.
     */
    private fun runSpeedPhase(
        route: Route, phase: String,
        isCancelled: () -> Boolean,
        progress: (String, Double) -> Unit,
        onServer: (String) -> Unit
    ): PhaseOutcome {
        val totalMs = SPEED_WARMUP_MS + SPEED_MEASURE_MS
        val startNs = System.nanoTime()
        val phaseEndNs = startNs + totalMs * 1_000_000
        fun elapsedMs(): Long = (System.nanoTime() - startNs) / 1_000_000
        fun remainingMs(): Long = ((phaseEndNs - System.nanoTime()) / 1_000_000).coerceAtLeast(0)

        val bytes = AtomicLong(0)
        val stop = AtomicBoolean(false)
        val conns = Collections.synchronizedSet(mutableSetOf<Conn>())
        val workerErrors = Collections.synchronizedList(mutableListOf<String>())
        fun shouldStop(): Boolean = stop.get() || isCancelled()
        fun closeConns() {
            val copy = synchronized(conns) { conns.toList() }
            copy.forEach { it.close() }
        }

        val workers = (0 until SPEED_STREAMS).map { idx ->
            Thread {
                var myBytes = 0L
                var bytesAtLastFailure = 0L
                var failuresWithoutProgress = 0
                while (!shouldStop() && remainingMs() > 0) {
                    var conn: Conn? = null
                    try {
                        conn = openTls(route, SPEED_HOST, SPEED_TIMEOUT_MS)
                        conns += conn
                        if (shouldStop()) break
                        val rem = remainingMs()
                        if (rem <= 0) break
                        var prev = 0L
                        val onBytes: (Long) -> Unit = { n ->
                            val delta = n - prev
                            prev = n
                            if (delta > 0) { bytes.addAndGet(delta); myBytes += delta }
                            if (shouldStop()) throw TransferStopped()
                        }
                        val r = if (phase == "download")
                            exchange(conn, "GET", "/__down?bytes=$DOWN_REQUEST_BYTES",
                                keepAlive = false, deadlineMs = rem, onBytes = onBytes)
                        else
                            exchange(conn, "POST", "/__up",
                                keepAlive = false, uploadBytes = UP_REQUEST_BYTES,
                                deadlineMs = rem, onBytes = onBytes)
                        colo(r)?.let(onServer)
                        if (r.status != 0 && r.status != 200)
                            throw IOException("$SPEED_HOST answered HTTP ${r.status}")
                        if (myBytes > bytesAtLastFailure) {
                            bytesAtLastFailure = myBytes
                            failuresWithoutProgress = 0
                        }
                        // Request finished before the window did (fast link):
                        // loop around and start another — time, not size, ends us.
                    } catch (e: TransferStopped) {
                        break
                    } catch (e: Exception) {
                        if (shouldStop() || remainingMs() <= 0) break
                        if (myBytes == 0L) { workerErrors += msg(e); break }
                        if (myBytes > bytesAtLastFailure) {
                            bytesAtLastFailure = myBytes
                            failuresWithoutProgress = 0
                        }
                        if (++failuresWithoutProgress > 3) { workerErrors += msg(e); break }
                        var slept = 0L
                        while (slept < 250 && !shouldStop() && remainingMs() > 0) {
                            try { Thread.sleep(25) } catch (ie: InterruptedException) { break }
                            slept += 25
                        }
                    } finally {
                        conn?.let { conns.remove(it); it.close() }
                    }
                }
            }.apply { isDaemon = true; name = "rex-speed-$phase-$idx" }
        }
        workers.forEach { it.start() }

        // Coordinator: sample the aggregate counter and feed the gauge.
        val samples = mutableListOf(0L to 0L)
        progress(phase, 0.0)
        var cancelledPhase = false
        while (workers.any { it.isAlive }) {
            if (isCancelled()) { cancelledPhase = true; break }
            val rem = remainingMs()
            if (rem <= 0) break
            try {
                Thread.sleep(minOf(100L, rem))
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                cancelledPhase = true
                break
            }
            samples += elapsedMs() to bytes.get()
            progress(phase, rollingMbps(samples, SPEED_ROLLING_MS))
        }
        if (isCancelled()) cancelledPhase = true

        // Capture the final counter before tearing streams down, so teardown
        // time (no bytes moving) never dilutes the measured rate.
        val endMs = elapsedMs().coerceAtLeast(samples.last().first)
        val endBytes = bytes.get()
        if (samples.last().first < endMs) samples += endMs to endBytes
        else samples[samples.lastIndex] = endMs to endBytes

        if (workers.any { it.isAlive }) {
            stop.set(true)
            closeConns()
            val graceEndNs = System.nanoTime() + 2_000_000_000L
            while (workers.any { it.isAlive } && System.nanoTime() < graceEndNs) {
                closeConns()   // catch connections opened after the first sweep
                try { Thread.sleep(50) } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt(); break
                }
            }
            // Any straggler is a daemon stuck in a handshake; it sees shouldStop()
            // before moving bytes and its socket times out on its own.
        }

        val rate = when {
            endBytes <= 0 -> 0.0
            endMs > SPEED_WARMUP_MS -> windowMbps(samples, SPEED_WARMUP_MS, endMs)
            else -> windowMbps(samples, 0, endMs)
        }
        progress(phase, rate)

        val endedEarly = endMs < totalMs - 500
        val error = when {
            cancelledPhase -> null
            endBytes == 0L -> "$phase: " + (workerErrors.firstOrNull() ?: "no data transferred")
            endedEarly && workerErrors.isNotEmpty() -> "$phase: ${workerErrors.first()}"
            else -> null
        }
        return PhaseOutcome(rate, error, cancelledPhase)
    }

    // ------------------------------------------------------------- pure helpers

    /** Megabits per second for [bytes] moved in [ms] milliseconds; 0 for nonsense input. */
    fun mbps(bytes: Long, ms: Long): Double =
        if (bytes <= 0 || ms <= 0) 0.0 else bytes * 8.0 / (ms * 1000.0)

    /**
     * Current rate from cumulative counter [samples] of (elapsedMs, totalBytes):
     * bytes moved over roughly the last [windowMs] (the sample at or just before
     * the window start is the baseline, and the rate uses the actual span), so a
     * gauge fed ~10x/s moves smoothly instead of jumping with each burst or
     * freezing on a cumulative average. 0 when there is not enough to measure.
     */
    internal fun rollingMbps(samples: List<Pair<Long, Long>>, windowMs: Long): Double {
        if (windowMs <= 0 || samples.size < 2) return 0.0
        val s = samples.sortedBy { it.first }
        val last = s.last()
        val base = s.lastOrNull { it.first <= last.first - windowMs } ?: s.first()
        if (last.first <= base.first) return 0.0
        return mbps(last.second - base.second, last.first - base.first)
    }

    /**
     * Rate over the [fromMs]..[toMs] slice of cumulative counter [samples]
     * (elapsedMs, totalBytes), interpolating the counter at both boundaries —
     * this is how the warm-up is excluded from a phase result. 0 for an empty
     * or backwards window, or when nothing moved inside it.
     */
    internal fun windowMbps(samples: List<Pair<Long, Long>>, fromMs: Long, toMs: Long): Double {
        if (toMs <= fromMs || samples.isEmpty()) return 0.0
        val moved = bytesAtMs(samples, toMs) - bytesAtMs(samples, fromMs)
        return if (moved <= 0) 0.0 else moved * 8.0 / ((toMs - fromMs) * 1000.0)
    }

    /** Counter value at [atMs], linearly interpolated between [samples]; clamped at both ends. */
    internal fun bytesAtMs(samples: List<Pair<Long, Long>>, atMs: Long): Double {
        if (samples.isEmpty()) return 0.0
        val s = samples.sortedBy { it.first }
        if (atMs <= s.first().first) return s.first().second.toDouble()
        if (atMs >= s.last().first) return s.last().second.toDouble()
        for (i in 1 until s.size) {
            val (t1, b1) = s[i]
            if (atMs <= t1) {
                val (t0, b0) = s[i - 1]
                if (t1 <= t0) return b1.toDouble()
                return b0 + (b1 - b0).toDouble() * (atMs - t0).toDouble() / (t1 - t0).toDouble()
            }
        }
        return s.last().second.toDouble()
    }

    /** Median of ping [samples] in ms (mean of the two middles when even); -1 when none are usable. */
    fun medianMs(samples: List<Long>): Int {
        val s = samples.filter { it >= 0 }.sorted()
        if (s.isEmpty()) return -1
        val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid].toInt()
        else ((s[mid - 1] + s[mid]) / 2.0).let { kotlin.math.round(it).toInt() }
    }

    /** Jitter: mean absolute difference between consecutive ping samples; -1 when
     *  fewer than two usable samples. Order matters (it is a stability measure). */
    fun jitterMs(samples: List<Long>): Int {
        val s = samples.filter { it >= 0 }
        if (s.size < 2) return -1
        var sum = 0.0
        for (i in 1 until s.size) sum += kotlin.math.abs(s[i] - s[i - 1]).toDouble()
        return kotlin.math.round(sum / (s.size - 1)).toInt()
    }

    /** A DNS query packet (no TCP length prefix) asking for TXT records of [name]. */
    fun dnsTxtQuery(name: String, id: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write((v shr 8) and 0xFF); out.write(v and 0xFF) }
        u16(id and 0xFFFF)
        u16(0x0100)                 // RD set
        u16(1); u16(0); u16(0); u16(0)   // QDCOUNT=1, AN/NS/AR=0
        val labels = name.trim().trimEnd('.').split('.').filter { it.isNotEmpty() }
        for (label in labels) {
            val b = label.toByteArray(Charsets.UTF_8)
            require(b.size <= 63) { "DNS label too long: $label" }
            out.write(b.size); out.write(b)
        }
        out.write(0)                // root
        u16(16)                     // QTYPE=TXT
        u16(1)                      // QCLASS=IN
        return out.toByteArray()
    }

    /**
     * TXT answers from a DNS response packet, one string per TXT record (the
     * character-strings inside a record are joined, as DNS intends). Handles
     * compression pointers in question/answer names and skips non-TXT answers.
     * Malformed/truncated packets yield whatever was parsed before the damage —
     * never throws.
     */
    fun parseDnsTxt(resp: ByteArray): List<String> {
        val out = mutableListOf<String>()
        try {
            if (resp.size < 12) return out
            fun u16(off: Int) = ((resp[off].toInt() and 0xFF) shl 8) or (resp[off + 1].toInt() and 0xFF)
            val qd = u16(4); val an = u16(6)
            var pos = 12
            // Offset just past the name at [off]; a pointer consumes 2 bytes here
            // (its target is never followed, so pointer loops can't hang us).
            fun skipName(off: Int): Int {
                var p = off
                while (true) {
                    if (p >= resp.size) throw IOException("truncated name")
                    val len = resp[p].toInt() and 0xFF
                    when {
                        len == 0 -> return p + 1
                        len and 0xC0 == 0xC0 -> {
                            if (p + 1 >= resp.size) throw IOException("truncated pointer")
                            val target = ((len and 0x3F) shl 8) or (resp[p + 1].toInt() and 0xFF)
                            if (target >= resp.size) throw IOException("pointer out of range")
                            return p + 2
                        }
                        len and 0xC0 != 0 -> throw IOException("bad label type")
                        else -> p += 1 + len
                    }
                }
            }
            repeat(qd) { pos = skipName(pos) + 4 }              // name + QTYPE + QCLASS
            repeat(an) {
                pos = skipName(pos)
                if (pos + 10 > resp.size) return out
                val type = u16(pos)
                val rdlen = u16(pos + 8)
                val rdata = pos + 10
                if (rdata + rdlen > resp.size) return out
                if (type == 16) {                                // TXT
                    val sb = StringBuilder()
                    var p = rdata
                    val end = rdata + rdlen
                    while (p < end) {
                        val len = resp[p].toInt() and 0xFF
                        if (p + 1 + len > end) break
                        sb.append(String(resp, p + 1, len, Charsets.UTF_8))
                        p += 1 + len
                    }
                    if (sb.isNotEmpty()) out += sb.toString()
                }
                pos = rdata + rdlen
            }
        } catch (e: Exception) { /* return what we have */ }
        return out
    }

    // ------------------------------------------------------------------ routing

    private const val LEAK_TIMEOUT_MS = 8_000
    private const val SPEED_TIMEOUT_MS = 15_000
    private const val SPEED_HOST = "speed.cloudflare.com"
    private const val SPEED_STREAMS = 4          // parallel streams per transfer phase
    private const val SPEED_WARMUP_MS = 1_500L   // ramp-up, excluded from the result
    private const val SPEED_MEASURE_MS = 8_000L  // measurement window per phase
    private const val SPEED_ROLLING_MS = 1_500L  // progress gauge smoothing window
    // Per-request payload sizes only — requests repeat until the phase window
    // ends, so neither is a cap on how much data a phase moves. 100 MB is the
    // largest single __down Cloudflare serves; __up chunks stay smaller so a
    // finished chunk's response regularly confirms the server kept up.
    private const val DOWN_REQUEST_BYTES = 100_000_000L
    private const val UP_REQUEST_BYTES = 25_000_000L
    private const val MAX_COLLECT = 2_000_000L   // cap for bodies we keep (JSON)

    private class Route(val connected: Boolean, val port: Int, val user: String, val pass: String) {
        val useProxy get() = connected && port in 1..65535
    }

    private fun msg(e: Exception): String =
        (e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)

    /** Plain TCP connection to [host]:[port], via the SOCKS5 proxy when the route says so. */
    private fun openTcp(route: Route, host: String, port: Int, timeoutMs: Int): Socket {
        if (!route.useProxy) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(host, port), timeoutMs)
                s.soTimeout = timeoutMs
                return s
            } catch (e: Exception) { try { s.close() } catch (_: Exception) {}; throw e }
        }
        val s = Socket()
        try {
            s.connect(InetSocketAddress("127.0.0.1", route.port), timeoutMs)
            s.soTimeout = timeoutMs
            socks5Connect(s, route.user, route.pass, host, port)
            return s
        } catch (e: Exception) { try { s.close() } catch (_: Exception) {}; throw e }
    }

    /** SOCKS5 greeting + username/password auth (when credentials given) + CONNECT by domain name. */
    private fun socks5Connect(s: Socket, user: String, pass: String, host: String, port: Int) {
        val inp = s.getInputStream(); val out = s.getOutputStream()
        fun readFully(buf: ByteArray) {
            var n = 0
            while (n < buf.size) {
                val r = inp.read(buf, n, buf.size - n)
                if (r < 0) throw IOException("SOCKS5 proxy closed the connection")
                n += r
            }
        }
        val hasAuth = user.isNotEmpty() || pass.isNotEmpty()
        out.write(if (hasAuth) byteArrayOf(5, 2, 0, 2) else byteArrayOf(5, 1, 0))
        out.flush()
        val sel = ByteArray(2); readFully(sel)
        if (sel[0].toInt() != 5) throw IOException("SOCKS5 proxy spoke an unexpected protocol")
        when (sel[1].toInt() and 0xFF) {
            0 -> { /* no auth */ }
            2 -> {
                val u = user.toByteArray(Charsets.UTF_8); val p = pass.toByteArray(Charsets.UTF_8)
                if (u.size > 255 || p.size > 255) throw IOException("SOCKS5 credentials too long")
                out.write(1); out.write(u.size); out.write(u); out.write(p.size); out.write(p)
                out.flush()
                val auth = ByteArray(2); readFully(auth)
                if (auth[1].toInt() != 0) throw IOException("SOCKS5 authentication rejected")
            }
            else -> throw IOException("SOCKS5 proxy refused our auth methods")
        }
        val h = host.toByteArray(Charsets.UTF_8)
        if (h.size > 255) throw IOException("host name too long")
        out.write(byteArrayOf(5, 1, 0, 3, h.size.toByte())); out.write(h)
        out.write((port shr 8) and 0xFF); out.write(port and 0xFF)
        out.flush()
        val head = ByteArray(4); readFully(head)
        if (head[0].toInt() != 5) throw IOException("SOCKS5 proxy spoke an unexpected protocol")
        val rep = head[1].toInt() and 0xFF
        if (rep != 0) throw IOException("SOCKS5 CONNECT to $host:$port failed (reply $rep)")
        val addrLen = when (head[3].toInt() and 0xFF) {
            1 -> 4
            3 -> { val l = ByteArray(1); readFully(l); l[0].toInt() and 0xFF }
            4 -> 16
            else -> throw IOException("SOCKS5 reply had a bad address type")
        }
        readFully(ByteArray(addrLen + 2))    // bound address + port, unused
    }

    private class Conn(val socket: Socket, val inp: BufferedInputStream, val out: OutputStream) :
        java.io.Closeable {
        override fun close() { try { socket.close() } catch (_: Exception) {} }
    }

    /** TLS connection to [host]:443 (SNI + hostname verification) over the routed TCP connection. */
    private fun openTls(route: Route, host: String, timeoutMs: Int): Conn {
        val plain = openTcp(route, host, 443, timeoutMs)
        try {
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val tls = factory.createSocket(plain, host, 443, true) as SSLSocket
            tls.soTimeout = timeoutMs
            tls.sslParameters = tls.sslParameters.apply {
                serverNames = listOf(SNIHostName(host))
                endpointIdentificationAlgorithm = "HTTPS"
            }
            tls.startHandshake()
            return Conn(tls, BufferedInputStream(tls.inputStream, 64 * 1024), tls.outputStream)
        } catch (e: Exception) { try { plain.close() } catch (_: Exception) {}; throw e }
    }

    // --------------------------------------------------------------------- HTTP

    private class HttpResult(
        val status: Int,
        val headers: Map<String, String>,
        val body: ByteArray,
        val bodyBytes: Long,
        val sentBytes: Long
    )

    private fun colo(r: HttpResult): String? =
        r.headers["cf-meta-colo"]?.trim()?.takeIf { it.isNotEmpty() }

    /** One-shot HTTPS GET returning the body as text; throws on non-200. */
    private fun httpsGet(route: Route, host: String, path: String, timeoutMs: Int): String {
        openTls(route, host, timeoutMs).use { conn ->
            val r = exchange(conn, "GET", path, keepAlive = false, collect = true)
            if (r.status != 200) throw IOException("$host answered HTTP ${r.status}")
            return String(r.body, Charsets.UTF_8)
        }
    }

    /**
     * One HTTP/1.1 request/response on an open [conn]. The response body is counted
     * (and reported via [onBytes] as a running total), stored only when [collect].
     * [uploadBytes] > 0 streams that many bytes as the request body, reported via
     * [onBytes] too. [deadlineMs] caps the transfer phase: past it we stop and
     * report what moved, instead of hanging on a very slow link.
     */
    private fun exchange(
        conn: Conn, method: String, path: String, keepAlive: Boolean,
        collect: Boolean = false, uploadBytes: Long = 0, deadlineMs: Long = 0,
        onBytes: ((Long) -> Unit)? = null
    ): HttpResult {
        val host = (conn.socket as? SSLSocket)?.sslParameters?.serverNames
            ?.firstOrNull()?.let { (it as? SNIHostName)?.asciiName } ?: SPEED_HOST
        val head = StringBuilder()
            .append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
            .append("Host: ").append(host).append("\r\n")
            .append("User-Agent: ReXVPN-Tools\r\n")
            .append("Accept: */*\r\n")
        if (uploadBytes > 0) {
            head.append("Content-Type: application/octet-stream\r\n")
            head.append("Content-Length: ").append(uploadBytes).append("\r\n")
        }
        head.append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n\r\n")
        conn.out.write(head.toString().toByteArray(Charsets.US_ASCII))

        val deadline = if (deadlineMs > 0) System.nanoTime() + deadlineMs * 1_000_000 else 0L
        var sent = 0L
        if (uploadBytes > 0) {
            val chunk = ByteArray(64 * 1024) { (it % 251).toByte() }
            while (sent < uploadBytes) {
                if (deadline != 0L && System.nanoTime() > deadline) break
                val n = minOf(chunk.size.toLong(), uploadBytes - sent).toInt()
                conn.out.write(chunk, 0, n)
                sent += n
                onBytes?.invoke(sent)
            }
        }
        conn.out.flush()
        if (uploadBytes > 0 && sent < uploadBytes) {
            // Stopped early (deadline): the server still expects the rest of the
            // body, so there is no response to wait for — report what was sent.
            return HttpResult(0, emptyMap(), ByteArray(0), 0, sent)
        }

        val (status, headers) = readHead(conn)
        val stored = if (collect) ByteArrayOutputStream() else null
        var received = 0L
        fun sink(buf: ByteArray, off: Int, len: Int) {
            received += len
            if (stored != null && stored.size() < MAX_COLLECT)
                stored.write(buf, off, minOf(len.toLong(), MAX_COLLECT - stored.size()).toInt())
            if (uploadBytes == 0L) onBytes?.invoke(received)
        }
        readBody(conn, status, headers, deadline, ::sink)
        return HttpResult(status, headers, stored?.toByteArray() ?: ByteArray(0), received, sent)
    }

    /** Status line + headers, up to the blank line. Header names lower-cased. */
    private fun readHead(conn: Conn): Pair<Int, Map<String, String>> {
        val buf = ByteArrayOutputStream()
        var last4 = 0
        while (buf.size() < 64 * 1024) {
            val b = conn.inp.read()
            if (b < 0) throw IOException("connection closed before the response")
            buf.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A || (buf.size() >= 2 && last4 and 0xFFFF == 0x0A0A)) break
        }
        val lines = String(buf.toByteArray(), Charsets.ISO_8859_1).split("\r\n", "\n")
        val status = lines.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull()
            ?: throw IOException("unparseable HTTP response")
        val headers = mutableMapOf<String, String>()
        for (line in lines.drop(1)) {
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        return status to headers
    }

    /** Body per Content-Length / chunked / close-delimited framing; stops at [deadline] if set. */
    private fun readBody(
        conn: Conn, status: Int, headers: Map<String, String>, deadline: Long,
        sink: (ByteArray, Int, Int) -> Unit
    ) {
        if (status == 204 || status == 304 || status in 100..199) return
        val buf = ByteArray(64 * 1024)
        fun expired() = deadline != 0L && System.nanoTime() > deadline
        // Read up to [want] bytes (or to EOF when want<0); false when we should stop.
        fun pump(want: Long): Boolean {
            var left = want
            while (want < 0 || left > 0) {
                if (expired()) return false
                if (deadline != 0L) {
                    val remainMs = (deadline - System.nanoTime()) / 1_000_000
                    if (remainMs <= 0) return false
                    conn.socket.soTimeout = minOf(conn.socket.soTimeout.toLong(), remainMs + 1_000).toInt()
                        .coerceAtLeast(1)
                }
                val toRead = if (want < 0) buf.size else minOf(buf.size.toLong(), left).toInt()
                val n = try { conn.inp.read(buf, 0, toRead) } catch (e: Exception) {
                    if (expired()) return false else throw e
                }
                if (n < 0) return want < 0     // EOF: fine only for close-delimited bodies
                if (n > 0) { sink(buf, 0, n); left -= n }
            }
            return true
        }
        when {
            headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> {
                while (true) {
                    val sizeLine = readLine(conn) ?: return
                    val size = sizeLine.substringBefore(';').trim().toLongOrNull(16) ?: return
                    if (size == 0L) {           // trailers until the blank line
                        while (true) { val t = readLine(conn); if (t.isNullOrEmpty()) break }
                        return
                    }
                    if (!pump(size)) return
                    readLine(conn)              // CRLF after the chunk
                }
            }
            headers["content-length"]?.toLongOrNull() != null ->
                pump(headers.getValue("content-length").toLong())
            else -> pump(-1)                    // close-delimited
        }
    }

    /** One CRLF/LF-terminated line without the terminator; null at EOF with nothing read. */
    private fun readLine(conn: Conn): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val b = conn.inp.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    // -------------------------------------------------------------- DNS egress

    /**
     * Asks 1.1.1.1 (DNS-over-TCP) for the `whoami.cloudflare` TXT record; the
     * answer is the public IP of the resolver that actually recursed for us,
     * which is what a DNS leak test needs. "" when anything goes wrong.
     */
    private fun dnsEgress(route: Route): String {
        val query = dnsTxtQuery("whoami.cloudflare", (System.nanoTime() and 0xFFFF).toInt())
        openTcp(route, "1.1.1.1", 53, LEAK_TIMEOUT_MS).use { s ->
            val out = s.getOutputStream(); val inp = s.getInputStream()
            out.write((query.size shr 8) and 0xFF); out.write(query.size and 0xFF)
            out.write(query); out.flush()
            fun readFully(n: Int): ByteArray {
                val buf = ByteArray(n); var got = 0
                while (got < n) {
                    val r = inp.read(buf, got, n - got)
                    if (r < 0) throw IOException("DNS server closed the connection")
                    got += r
                }
                return buf
            }
            val lenBytes = readFully(2)
            val len = ((lenBytes[0].toInt() and 0xFF) shl 8) or (lenBytes[1].toInt() and 0xFF)
            if (len <= 0 || len > 65535) throw IOException("bad DNS response length")
            val answers = parseDnsTxt(readFully(len))
            return answers.firstOrNull { looksLikeIp(it) }?.trim() ?: ""
        }
    }

    private fun looksLikeIp(s: String): Boolean {
        val t = s.trim()
        if (t.contains(':')) return t.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        val parts = t.split('.')
        return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.all { it.isDigit() } && (p.toIntOrNull() ?: 999) <= 255 }
    }

    // -------------------------------------------------------------------- JSON

    /** First `"key": "value"` string in a flat-ish JSON body, unescaped; "" when absent. */
    private fun jsonString(json: String, key: String): String {
        val m = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(json)
            ?: return ""
        val raw = m.groupValues[1]
        if (!raw.contains('\\')) return raw
        val sb = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val e = raw[i + 1]) {
                    'u' -> {
                        val hex = raw.substring(i + 2, minOf(i + 6, raw.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && hex.length == 4) { sb.append(code.toChar()); i += 6 }
                        else { sb.append(e); i += 2 }
                    }
                    'n' -> { sb.append('\n'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    else -> { sb.append(e); i += 2 }   // \" \\ \/ and anything else, literally
                }
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }
}
