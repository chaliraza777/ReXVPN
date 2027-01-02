package com.rex.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Only for the phone check: copied into the test build there, never a part of a released APK.
 *  Lines that end with "// new" are left out when the last public version is built to update from. */
class TestRx : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        fun x(k: String) = i.getStringExtra(k) ?: ""
        fun say(t: String) { Log.i("REX", "TEST $t") }
        when (x("do")) {
            "add" -> {
                val link = String(java.util.Base64.getDecoder().decode(x("b64")))
                Store.editProfiles(c) { l -> l.removeAll { it.id == x("id") }; l.add(Profile(x("id"), "default", link)) }
                say("add " + (Node.parse(link)?.label ?: "NO"))
            }
            "go" -> { android.net.VpnService.prepare(c.applicationContext); Store.select(c, x("id")); if (Core.state == Core.OFF) TunService.start(c) else TunService.switchTo(c); say("go") }
            "stop" -> { TunService.stop(c); say("stop") }
            "list" -> say("list " + Store.profiles(c).map { it.id + ":" + it.link.hashCode() }.sorted().joinToString(",") + " used=" + (Store.profiles(c).sumOf { it.used } > 0) + " selected=" + Store.selected(c)?.id)
            "fresh" -> { for (k in listOf("upchk", "upsnooze")) Store.setStr(c, k, "0"); Store.setStr(c, "upskip", ""); say("fresh") }
            "set" -> { Store.setStr(c, x("k"), x("v")); say("set") }
            "card" -> android.os.Handler(android.os.Looper.getMainLooper()).post {
                say("card " + (c.getSystemService(android.app.NotificationManager::class.java)).activeNotifications.joinToString(" | ") { s ->
                    @Suppress("DEPRECATION") val v = try { s.notification.bigContentView?.apply(c, android.widget.FrameLayout(c)) } catch (e: Throwable) { null }
                    v?.findViewById<android.widget.TextView>(c.resources.getIdentifier("n_text", "id", c.packageName))?.text?.toString() ?: "?" })
            }
            "flag" -> { Store.setFlag(c, x("k"), x("v") == "1"); say("flag") }
            "leak" -> Thread { // new
                val r = ToolsNet.leak(true, Core.testProxyPort, Core.testProxyUser, Core.testProxyPass, Core.dns(c)); val cm = c.getSystemService(android.net.ConnectivityManager::class.java) // new
                val vpn = cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true } // new
                val d = ToolsNet.behind(cm.getLinkProperties(vpn)?.dnsServers?.mapNotNull { it.hostAddress } ?: listOf(), Core.dns(c)) // new
                val at = Store.selected(c)?.node?.addr ?: ""; val own = ToolsNet.ownIp(r.ip.contains(":")) // new
                say("leak " + ToolsNet.verdict(true, r.ip, at, own, d, Core.dns(c), r.dnsEgressIp.isNotEmpty()).second + " dns=" + d + " seen=" + r.dnsEgressIp + " own=" + own.isNotEmpty() + " other=" + ToolsNet.verdict(true, r.ip, "9.9.9.9", own, d, Core.dns(c)).first) // new
            }.start() // new
            "open" -> { c.startActivity(android.content.Intent().setClassName(c, "com.rex.vpn." + x("act")).addFlags(268435456 or 67108864)); say("open") } // new
            "sub" -> { Store.editGroups(c) { l -> l.removeAll { it.id == x("id") }; l.add(Group(x("id"), x("name"), x("url"), pin = x("pin"))) }; say("sub") } // new
            "subs" -> say("subs " + Store.profiles(c).filter { it.group == x("id") }.joinToString(",") { it.id + "=" + (it.node?.name ?: "?") } + " selected=" + Store.selected(c)?.id + " updated=" + Store.groups(c).firstOrNull { it.id == x("id") }?.updated) // new
            "subauto" -> Thread { val r = SubSync.run(c, Store.groups(c).first { it.id == x("id") }, auto = true); say("subauto " + r?.message) }.start() // new
            "num" -> say("num " + String.format("%.1f", 1.5))
            "edit" -> { c.startActivity(android.content.Intent(c, EditActivity::class.java).putExtra("id", x("id").ifEmpty { null }).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); say("edit") }
            "link" -> say("link " + Store.profiles(c).firstOrNull { it.id == x("id") }?.node?.let { it.extra.lines().lastOrNull { l -> l.startsWith("# cover") } })
            "full" -> say("full " + Store.profiles(c).firstOrNull { it.id == x("id") }?.link)
            "ping" -> Thread { val p = Store.profiles(c).firstOrNull { it.id == i.getStringExtra("id") }?.node; say("ping " + if (p == null) "no config" else Core.pingWhy(c, p).let { "" + it.first + " " + it.second }) }.start() // new
            "state" -> say("state " + (if (Core.state == Core.OFF) "off" else "on") + " was_on=" + Store.flag(c, "was_on", false))
            "part" -> say("part " + (c.cacheDir.listFiles()?.filter { it.name.contains(".apk.") }?.joinToString(",") { it.name + "=" + it.length() } ?: ""))
            "check" -> Update.check(c) { u -> say("check " + (if (u == null) "NO ANSWER" else "ok " + u.latest)) }
            "download" -> Thread {
                val f = java.io.File(c.cacheDir, "t.part"); f.delete(); var r = "FAILED"
                val m = Installer::class.java.declaredMethods.first { it.name == "download" }.apply { isAccessible = true }
                for (d in Net.ways(Net.tunnel())) try { m.invoke(Installer, x("u"), f, d, { false }, { _: Int, _: Long -> }); r = "ok " + (if (d) "normal internet" else "vpn"); break } catch (e: java.lang.reflect.InvocationTargetException) { } // new
                say("download " + r + " " + f.length()); f.delete()
            }.start()
        }
    }
}
