package com.rex.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Test branch only (debug build): the emulator script drives the VPN with it. */
class TestRx : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getStringExtra("do")) {
            "add" -> {
                val id = i.getStringExtra("id")!!
                val link = String(java.util.Base64.getDecoder().decode(i.getStringExtra("b64")))
                Store.editProfiles(c) { l -> l.removeAll { it.id == id }; l.add(Profile(id, "default", link)) }
                Log.i("REX", "TEST added $id parsed=" + (Node.parse(link)?.label ?: "NO"))
            }
            "go" -> { Log.i("REX", "TEST prepare=" + android.net.VpnService.prepare(c.applicationContext)); Store.select(c, i.getStringExtra("id")!!); if (Core.state == Core.OFF) TunService.start(c) else TunService.switchTo(c) }
            "notif" -> {
                val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                val n = nm.activeNotifications.firstOrNull { it.id == 1 }?.notification
                if (n == null) { Log.i("REX", "TEST notif NONE"); return }
                fun txt(rv: android.widget.RemoteViews?) = try { val v = rv!!.apply(c.applicationContext, android.widget.FrameLayout(c))
                    v.findViewById<android.widget.TextView>(R.id.n_title).text.toString() + " / " + v.findViewById<android.widget.TextView>(R.id.n_text).text.toString().replace("\n", " ; ") } catch (e: Throwable) { "?" + e }
                Log.i("REX", "TEST notif closed=[" + txt(n.contentView) + "] open=[" + txt(n.bigContentView) + "] head=[" + n.extras.getCharSequence("android.subText") + "]")
                i.getStringExtra("tap")?.let { t -> val a = n.actions.firstOrNull { it.title.toString() == t }; Log.i("REX", "TEST tap $t " + (a != null)); a?.actionIntent?.send() }
            }
            "many" -> Store.editProfiles(c) { l -> val a = l.first().link; for (i in 1..(i.getStringExtra("n")!!.toInt())) l.add(Profile("m$i", "default", a.substringBefore('#') + "#Server%20$i")) }
            "groups" -> {   // four subscriptions: 1, 3, 40 and 300 configs
                val gs = Store.groups(c)
                for ((n, k) in listOf("One" to 1, "Three" to 3, "Forty" to 40, "Big" to i.getStringExtra("n")!!.toInt())) {
                    if (gs.none { it.id == "g$n" }) gs.add(Group("g$n", n, "https://example.com/$n"))
                    Store.editProfiles(c) { l -> val a = l.first { it.id == i.getStringExtra("id") }.link
                        for (x in 1..k) l.add(Profile("$n$x", "g$n", a.substringBefore('#') + "#$n%20server%20$x", if (x % 3 == 0) 120 + x else -1)) }
                }
                Store::class.java.declaredMethods.first { it.name == "saveGroups" }.invoke(Store, c, gs)
                Log.i("REX", "TEST groups " + Store.groups(c).size + " configs " + Store.profiles(c).size)
            }
            "usage" -> {
                val u = Store.profiles(c).filter { it.used > 0 }.joinToString { it.id + ":" + it.used + ":" + it.usedDown + ":" + it.usedUp }
                val h = Store.usageHist(c); val d = java.io.File(c.dataDir, "shared_prefs")
                Log.i("REX", "TEST usage [" + u + "] days=" + h.size + " hist=" + UsageHist.encode(h).length + " files=" + d.listFiles()!!.joinToString { it.name + " " + it.length() / 1024 + "KB" })
            }
            "token" -> Log.i("REX", "TEST token " + Store.internalToken(c))
            "watch" -> {
                val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                fun k(n: android.net.Network) = n.toString() + (if (cm.getNetworkCapabilities(n)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true) " VPN" else " real")
                cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: android.net.Network) { Log.i("REX", "TEST default-news up " + k(n)) }
                    override fun onLost(n: android.net.Network) { Log.i("REX", "TEST default-news lost $n") }
                })
            }
            "stop" -> TunService.stop(c)
            "set" -> { Store.setStr(c, i.getStringExtra("k")!!, i.getStringExtra("v")!!) }
        }
    }
}
