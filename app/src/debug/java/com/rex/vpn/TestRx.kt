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
                    v.findViewById<android.widget.TextView>(R.id.n_title).text.toString() + " / " + listOf("n_text", "n_proxy", "n_direct", "n_total").map { n -> c.resources.getIdentifier(n, "id", c.packageName) }.filter { it != 0 }.mapNotNull { v.findViewById<android.widget.TextView>(it) }.filter { it.visibility == 0 }.joinToString(" ") { it.text.toString().replace("\n", " ; ") } } catch (e: Throwable) { "?" + e }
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
                    a("s4", "ss://" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("aes-256-gcm:pw".toByteArray()) + "@vpn.example.com:8388#Singapore%20Shadowsocks", 104, 89_400_000)
                    a("s5", "hysteria2://pw@vpn.example.com:443?sni=a.example.com&insecure=1#Netherlands%20Hysteria", 640, 1_000_000)
                    a("s6", "trojan://pw@vpn.example.com:443?security=tls&type=ws&path=%2F#France%20Trojan", 72, 41_000_000)
                    a("s7", "wireguard://cHJpdmF0ZWtleXByaXZhdGVrZXlwcml2YXRla2V5MTI=@vpn.example.com:51820?publickey=cHVibGlja2V5cHVibGlja2V5cHVibGlja2V5cHVibGk=&address=10.0.0.2/32#Germany%20WireGuard", 89, 640_000)
                    a("s8", "vmess://" + java.util.Base64.getEncoder().encodeToString("{\"v\":\"2\",\"ps\":\"USA VMess\",\"add\":\"vpn.example.com\",\"port\":\"443\",\"id\":\"11111111-2222-3333-4444-555555555555\",\"net\":\"grpc\",\"tls\":\"tls\"}".toByteArray()), 255, 816_000)
                    a("s9", "socks5://u:p@vpn.example.com:1080#SOCKS%20home", -1, 0)
                    for (x in 1..6) l.add(Profile("f$x", "gFriends", "vless://11111111-2222-3333-4444-555555555555@f$x.example.com:443?security=tls&type=ws#Japan%20Friend%20$x", 100 + x * 40))
                    for (x in 1..2) l.add(Profile("o$x", "gOffice", "vless://11111111-2222-3333-4444-555555555555@o$x.example.com:443?security=tls&type=ws#Canada%20Office%20$x", 180 + x))
                }
                Store.select(c, i.getStringExtra("id")!!); Log.i("REX", "TEST sample " + Store.profiles(c).size)
            }
            "draw" -> {
                val d = c.resources.displayMetrics.density; fun px(v: Int) = (v * d).toInt()
                val b = android.graphics.Bitmap.createBitmap(px(270), px(120), android.graphics.Bitmap.Config.ARGB_8888); val cv = android.graphics.Canvas(b); cv.drawColor(0xFF1F4058.toInt())
                var x = 4
                for ((w, h) in listOf(80 to 104, 70 to 86, 60 to 74)) {
                    val v = android.view.LayoutInflater.from(c).inflate(R.layout.widget, null)
                    v.measure(android.view.View.MeasureSpec.makeMeasureSpec(px(w), 1 shl 30), android.view.View.MeasureSpec.makeMeasureSpec(px(h), 1 shl 30)); v.layout(0, 0, px(w), px(h))
                    cv.save(); cv.translate(px(x).toFloat(), px(6).toFloat()); v.draw(cv); cv.restore(); x += w + 8
                }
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
            "upd" -> { val t0 = System.currentTimeMillis(); Update.check(c) { i2 -> Log.i("REX", "TEST upd " + (if (i2 == null) "NO ANSWER" else "latest=" + i2.latest + " newer=" + i2.newer + " vc=" + i2.vc + " apk=" + i2.apk.substringAfterLast('/')) + " in " + (System.currentTimeMillis() - t0) + " ms") } }
            "get" -> Thread {
                val t0 = System.currentTimeMillis()
                val r = try { Net.fetch(i.getStringExtra("u")!!, "ReXVPN-Updater", tries = 1) { h -> var n = 0L; val code = h.responseCode; h.inputStream.use { x -> val b = ByteArray(65536); while (true) { val k = x.read(b); if (k < 0) break; n += k } }; "HTTP " + code + " " + n + " bytes" } } catch (e: Throwable) { "ERROR " + e }
                Log.i("REX", "TEST get " + r + " in " + (System.currentTimeMillis() - t0) + " ms")
            }.start()
            "real" -> Thread {   // the updater's own download code, both ways
                val f = java.io.File(c.cacheDir, "t.part"); f.delete()
                val m = Installer::class.java.declaredMethods.first { it.name == "download" }.apply { isAccessible = true }
                for (d in Net.ways(Net.tunnel())) { val t0 = System.currentTimeMillis()
                    val r = try { m.invoke(Installer, i.getStringExtra("u")!!, f, d, { false }, { _: Int, _: Long -> }); "ok " + f.length() } catch (e: java.lang.reflect.InvocationTargetException) { "ERROR " + e.targetException }
                    Log.i("REX", "REAL " + (if (d) "normal internet " else "vpn ") + r + " in " + (System.currentTimeMillis() - t0) + " ms"); if (r.startsWith("ok")) break }
                Log.i("REX", "TEST real " + f.length()); f.delete()
            }.start()
            "geo" -> Thread { java.io.File(c.filesDir, Core.geoFile).delete(); Log.i("REX", "TEST geo " + (Core.downloadGeo(c) ?: "ok")) }.start()
            "set" -> { Store.setStr(c, i.getStringExtra("k")!!, i.getStringExtra("v")!!) }
        }
    }
}
