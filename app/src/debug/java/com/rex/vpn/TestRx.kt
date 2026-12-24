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
                    v.findViewById<android.widget.TextView>(R.id.n_title).text.toString() + " / " + listOf(R.id.n_text, R.id.n_proxy, R.id.n_direct, R.id.n_total).mapNotNull { v.findViewById<android.widget.TextView>(it) }.filter { it.visibility == 0 }.joinToString(" ") { it.text.toString().replace("\n", " ; ") } } catch (e: Throwable) { "?" + e }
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
            "flag" -> Store.setFlagNow(c, i.getStringExtra("k")!!, i.getStringExtra("v") == "1")
            "sample" -> {
                val gs = mutableListOf(Store.groups(c).first())
                for (n in listOf("My servers", "Friends", "Office", "UDP")) gs.add(Group("g$n", n, "https://sub.example.com/$n").also { it.up = 1_200_000_000L; it.down = 30_000_000_000L; it.total = 107_374_182_400L; it.expire = System.currentTimeMillis() / 1000 + 20 * 86400; it.updated = System.currentTimeMillis() })
                Store.saveGroups(c, gs)
                Store.editProfiles(c) { l ->
                    val keep = l.filter { it.id == i.getStringExtra("id") }; l.clear()
                    keep.forEach { l.add(Profile(it.id, "default", it.link.substringBefore('#') + "#Germany%20Home%20SSH", 97, 3_680_000_000L, 180_000_000L, 3_500_000_000L)) }
                    fun a(id: String, link: String, ms: Int, u: Long) { l.add(Profile(id, "default", link, ms, u, u / 10, u - u / 10)) }
                    a("s2", "rexssh://wstls/u:p@vpn.example.com:443?path=/&host=h.example.com&insecure=1#Germany%20Work%20WebSocket", 105, 704_000)
                    a("s3", "vless://11111111-2222-3333-4444-555555555555@vpn.example.com:8443?security=reality&type=tcp&sni=a.example.com&pbk=abc&fp=chrome#Austria%20Fast%20Reality", 84, 750_000_000)
                    a("s4", "ovpn://" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("client\ndev tun\nproto tcp\nremote vpn.example.com 3128\n".toByteArray()) + "#Germany%20Office%20OpenVPN", 104, 89_400_000)
                    a("s5", "hysteria2://pw@vpn.example.com:443?sni=a.example.com&insecure=1#Netherlands%20Hysteria", 640, 1_000_000)
                    a("s6", "trojan://pw@vpn.example.com:443?security=tls&type=ws&path=%2F#A%20very%20long%20config%20name%20that%20does%20not%20fit%20on%20one%20line%20of%20the%20phone", 0, 0)
                    a("s7", "wireguard://cHJpdmF0ZWtleXByaXZhdGVrZXlwcml2YXRla2V5MTI=@vpn.example.com:51820?publickey=cHVibGlja2V5cHVibGlja2V5cHVibGlja2V5cHVibGk=&address=10.0.0.2/32#Germany%20WireGuard", 89, 640_000)
                    a("s8", "vmess://" + java.util.Base64.getEncoder().encodeToString("{\"v\":\"2\",\"ps\":\"USA VMess\",\"add\":\"vpn.example.com\",\"port\":\"443\",\"id\":\"11111111-2222-3333-4444-555555555555\",\"net\":\"grpc\",\"tls\":\"tls\"}".toByteArray()), 255, 816_000)
                    a("s9", "socks5://u:p@vpn.example.com:1080#SOCKS%20home", -1, 0)
                    for (x in 1..6) l.add(Profile("f$x", "gFriends", "vless://11111111-2222-3333-4444-555555555555@f$x.example.com:443?security=tls&type=ws#Japan%20Friend%20$x", 100 + x * 40))
                    for (x in 1..2) l.add(Profile("o$x", "gOffice", "vless://11111111-2222-3333-4444-555555555555@o$x.example.com:443?security=tls&type=ws#Canada%20Office%20$x", 180 + x))
                }
                Store.select(c, i.getStringExtra("id")!!); Log.i("REX", "TEST sample " + Store.profiles(c).size)
            }
            "draw" -> {   // icons and widgets as pictures (no launcher needed)
                val d = c.resources.displayMetrics.density; fun px(v: Int) = (v * d).toInt()
                val b = android.graphics.Bitmap.createBitmap(px(380), px(430), android.graphics.Bitmap.Config.ARGB_8888); val cv = android.graphics.Canvas(b); cv.drawColor(0xFF1F4058.toInt())
                fun pic(id: Int, x: Int, y: Int, z: Int, tint: Int = 0) { val p = c.getDrawable(id)!!.mutate(); if (tint != 0) p.setTint(tint); p.setBounds(px(x), px(y), px(x + z), px(y + z)); p.draw(cv) }
                listOf(R.drawable.ic_stat_off, R.drawable.ic_stat_wait, R.drawable.ic_stat, R.drawable.ic_stat_re, R.drawable.ic_stat_lost, R.drawable.ic_stat_game).forEachIndexed { n, r -> pic(r, 10 + n * 60, 10, 44); pic(r, 20 + n * 60, 60, 16) }
                listOf(R.drawable.ic_toggle_off, R.drawable.ic_toggle_wait, R.drawable.ic_toggle_on, R.drawable.ic_toggle_lost).forEachIndexed { n, r -> pic(r, 10 + n * 76, 90, 60) }
                listOf(R.drawable.ic_sc_connect, R.drawable.ic_sc_switch, R.drawable.ic_sc_ping, R.drawable.ic_sc_game, R.drawable.logo).forEachIndexed { n, r -> pic(r, 10 + n * 62, 165, 48) }
                pic(R.mipmap.ic_launcher, 322, 165, 48)
                var y = 225
                val w = RexWidget.Companion::class.java.declaredMethods.first { it.name == "wide" }.also { it.isAccessible = true }
                val was = Core.state; val nn = Core.noNet
                for ((st, no) in listOf(Core.OFF to false, Core.ON to false, Core.ON to true)) {
                    Core.state = st; Core.noNet = no
                    val v = (w.invoke(RexWidget.Companion, c) as android.widget.RemoteViews).apply(c.applicationContext, android.widget.FrameLayout(c))
                    v.measure(android.view.View.MeasureSpec.makeMeasureSpec(px(340), android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(px(60), android.view.View.MeasureSpec.EXACTLY)); v.layout(0, 0, px(340), px(60))
                    cv.save(); cv.translate(px(20).toFloat(), px(y).toFloat()); v.draw(cv); cv.restore(); y += 67
                }
                Core.state = was; Core.noNet = nn
                java.io.File(c.getExternalFilesDir(null), "draw.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                Log.i("REX", "TEST draw ok")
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
