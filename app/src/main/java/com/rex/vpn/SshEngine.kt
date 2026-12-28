package com.rex.vpn

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Socket
import java.util.Base64

/**
 * The fast SSH engine (librexssh.so, engine/ssh in the source): SSH in Go, as its own small program.
 *
 * The app still makes the way to the server itself (TCP, proxy, TLS, WebSocket, payload: [LayeredSocketFactory]) and
 * then gives it to the engine: plain SSH as the TCP connection itself, so its data never passes through the app, all
 * other ways as a stream. The engine opens a SOCKS5 port on 127.0.0.1 (with [LocalLogin]) and reports on [ctl].
 */
internal class SshEngine(private val c: Context) {
    /** This engine can not do it (not in this build, or a very old server): the classic one can. */
    class Unusable(m: String) : Exception(m)

    private val file = File(c.filesDir, "ssh-" + java.lang.Long.toString(System.nanoTime() and Long.MAX_VALUE, 36) + ".sock")
    @Volatile private var proc: Process? = null
    @Volatile private var ctl: LocalSocket? = null
    @Volatile private var way: LocalSocket? = null
    @Volatile private var sock: Socket? = null
    @Volatile private var dead = false
    @Volatile private var up = false
    @Volatile var port = 0
        private set
    val alive: Boolean get() = up && proc?.isAlive == true

    /** Start the program. Nothing is sent to the server yet. */
    fun launch() {
        val bin = File(c.applicationInfo.nativeLibraryDir, LIB)
        if (!bin.exists()) throw Unusable("not in this build")
        val old = System.currentTimeMillis() - 60_000
        c.filesDir.listFiles()?.forEach { if (it.name.startsWith("ssh-") && it.name.endsWith(".sock") && it.lastModified() < old) it.delete() }
        val p = try { Procs.add(ProcessBuilder(bin.absolutePath, file.absolutePath).redirectErrorStream(true).start()) }
            catch (e: Exception) { throw Unusable(e.message ?: "does not start") }
        proc = p
        if (dead) { Procs.stop(p); throw IOException("stopped") }
        Thread { try { p.inputStream.bufferedReader().forEachLine { Core.log("SSH engine: " + it.take(200)) } } catch (e: Exception) { } }.apply { isDaemon = true }.start()
        ctl = connect(5000)
    }

    private fun connect(ms: Long): LocalSocket {
        val t0 = System.nanoTime()
        while (true) {
            val s = LocalSocket()
            try { s.connect(LocalSocketAddress(file.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM)); return s }
            catch (e: IOException) {
                try { s.close() } catch (x: Exception) { }
                if (dead) throw IOException("stopped")
                if (proc?.isAlive != true || (System.nanoTime() - t0) / 1_000_000 > ms) throw Unusable("does not answer")
                Thread.sleep(10)
            }
        }
    }

    /**
     * Log in on [layered] and open the local port. [tcp] = the TCP connection itself when nothing is around it.
     * [keyOk] decides about the server's key, [say] gets what the server says ("VERSION" or "SAYS", text).
     */
    fun login(user: String, pw: String, layered: Socket, tcp: Socket?, udpPort: Int, limitMs: Int,
              keyOk: (ByteArray) -> Boolean, say: (String, String) -> Unit) {
        sock = layered
        val s = ctl ?: throw Unusable("does not answer")
        val job = (JSONObject().put("user", user).put("pass", pw).put("su", LocalLogin.user).put("sp", LocalLogin.pass)
            .put("udp", udpPort).put("maxwin", 2L * SSH_WINDOW).put("limitms", limitMs).put("say", tcp != null).put("alive", 30).put("game", Core.game(c))
            .put("direct", tcp != null).toString() + "\n").toByteArray()
        s.soTimeout = limitMs + 5000
        if (tcp != null) {
            ParcelFileDescriptor.fromSocket(tcp).use { fd ->
                s.setFileDescriptorsForSend(arrayOf(fd.fileDescriptor))
                s.outputStream.write(job); s.outputStream.flush()
                s.setFileDescriptorsForSend(null)
            }
        } else {
            s.outputStream.write(job); s.outputStream.flush()
            val w = connect(3000)
            way = w
            try { w.sendBufferSize = 256 shl 10 } catch (e: Exception) { }
            pump(layered.getInputStream(), w.outputStream) { try { w.shutdownOutput() } catch (e: Exception) { } }
            pump(w.inputStream, layered.getOutputStream()) { try { layered.close() } catch (e: Exception) { } }
        }
        val r = s.inputStream.bufferedReader()
        while (true) {
            val l = (try { r.readLine() } catch (e: IOException) { if (dead) null else throw IOException("No SSH answer from the server") })
                ?: throw if (dead) IOException("stopped") else Unusable("ended")
            val (what, text) = split(l)
            when (what) {
                "HOSTKEY" -> { s.outputStream.write((if (keyOk(text)) "OK\n" else "NO\n").toByteArray()); s.outputStream.flush() }
                "VERSION", "SAYS" -> say(what, String(text, Charsets.UTF_8))
                "ERR" -> { val m = String(text, Charsets.UTF_8); if (m.startsWith("ALGO ")) throw Unusable(m.drop(5)); throw IOException(clean(m)) }
                "READY" -> { port = String(text).toInt(); break }
            }
        }
        s.soTimeout = 0
        up = true
        if (dead) { stop(); throw IOException("stopped") }
        Thread {
            try {
                while (true) {
                    val (what, text) = split(r.readLine() ?: break)
                    val t = String(text, Charsets.UTF_8)
                    if (what == "TOP") topLine(t)?.let { Core.log(it) }
                    if (what == "END") { if (!dead) Core.log("SSH: the connection ended (" + clean(t).take(120) + ")"); break }
                }
            } catch (e: Exception) { }
            up = false
        }.apply { isDaemon = true }.start()
    }

    private fun pump(i: java.io.InputStream, o: java.io.OutputStream, end: () -> Unit) {
        Thread {
            val b = ByteArray(64 shl 10)
            try { while (true) { val k = i.read(b); if (k < 0) break; o.write(b, 0, k); o.flush() } } catch (e: Exception) { }
            end()
        }.apply { isDaemon = true; priority = Thread.MAX_PRIORITY }.start()
    }

    fun stop() {
        dead = true
        up = false
        try { ctl?.close() } catch (e: Exception) { }   // the engine ends when the app is gone
        try { way?.close() } catch (e: Exception) { }
        val p = proc; proc = null
        Procs.stop(p, 500)
        try { file.delete() } catch (e: Exception) { }
    }

    companion object {
        const val LIB = "librexssh.so"
        /** Servers (host:port) that need the classic engine, until the app starts again. */
        val CLASSIC: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        /** "WHAT base64" → what, bytes (pure, unit-tested). */
        fun split(l: String): Pair<String, ByteArray> = l.substringBefore(' ') to
            (try { Base64.getDecoder().decode(l.substringAfter(' ', "")) } catch (e: IllegalArgumentException) { ByteArray(0) })
        /** The library's error chains, short (pure, unit-tested). */
        fun clean(m: String): String = m.replace("ssh: handshake failed: ", "").replace(Regex("(read|write) (tcp|unix)[^:]*:\\d+->[^:]*:\\d+: "), "").replace("ssh: ", "")
            .let { if (it == "EOF") "the server closed the connection" else it }
        /** "170 4096 101" → log line (pure, unit-tested). */
        fun topLine(t: String): String? { val f = t.split(' '); if (f.size != 3) return null
            return "SSH speed: " + f[0] + " Mbps · line " + f[2] + " ms · window " + String.format(java.util.Locale.US, "%.1f", (f[1].toLongOrNull() ?: return null) / 1024.0) + " MB" }

        /** At most 256 KB ([game] mode: 32 KB) wait unsent in the phone: an upload no longer makes every ping wait behind megabytes. */
        fun shortQueue(s: Socket, game: Boolean = false) = try {
            ParcelFileDescriptor.fromSocket(s).use { android.system.Os.setsockoptInt(it.fileDescriptor, android.system.OsConstants.IPPROTO_TCP, 25 /* TCP_NOTSENT_LOWAT */, if (game) 32 shl 10 else 256 shl 10)
                // sent and no answer for 20 s: the line is dead, connect again (see tune() in engine/ssh/main.go)
                android.system.Os.setsockoptInt(it.fileDescriptor, android.system.OsConstants.IPPROTO_TCP, 18 /* TCP_USER_TIMEOUT */, 20_000) }
        } catch (e: Throwable) { }
    }
}
