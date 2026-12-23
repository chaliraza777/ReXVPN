package com.rex.vpn

import android.content.Context
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Hysteria2 with a self-signed certificate and no pin in the link ("insecure=1"): Xray has no
 * "do not check" switch any more, it wants the certificate's fingerprint. A normal TLS connection
 * can not read it (Hysteria2 is QUIC), so the small reader in tools/qpin.go does; it is built
 * into libvaydns.so.
 */
object QuicPin {
    /** The reader's answer: (fingerprint, "") or ("", reason). Pure, tested. */
    internal fun parse(out: String): Pair<String, String> {
        val l = out.lines().map { it.trim() }.firstOrNull { it.startsWith("PIN ") || it.startsWith("ERR") } ?: return "" to "no answer from the reader"
        val pin = if (l.startsWith("PIN ")) Node.pinNormalize(l.substring(4)) else ""
        return pin to (if (pin.isNotEmpty()) "" else l.removePrefix("ERR").trim().ifEmpty { "failed" }.take(120))
    }

    fun fetch(c: Context, n: Node): Pair<String, String> {
        val bin = File(c.applicationInfo.nativeLibraryDir, "libvaydns.so")
        if (!bin.exists()) return "" to "the reader is missing in this build"
        val ip = try { InetAddress.getByName(n.addr).hostAddress?.substringBefore('%') } catch (e: Exception) { null } ?: return "" to "could not find the server's address"
        var p: Process? = null
        return try {
            val pb = ProcessBuilder(bin.absolutePath, "qpin", (if (ip.contains(':')) "[$ip]" else ip) + ":" + n.port,
                n.sni.ifEmpty { n.addr }, n.alpn.replace(" ", "").ifEmpty { "h3" }).redirectErrorStream(true)
            pb.environment()["QPIN_OBFS"] = n.obfs   // not on the command line
            p = Procs.add(pb.start())
            if (!p.waitFor(9, TimeUnit.SECONDS)) return "" to "no answer from the server"
            parse(p.inputStream.bufferedReader().readText())
        } catch (e: Exception) { "" to (e.message ?: "failed") }
        finally { Procs.stop(p) }
    }
}
