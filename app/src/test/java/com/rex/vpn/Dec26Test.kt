package com.rex.vpn

import org.junit.Assert.*
import org.junit.Test

class Dec26Test {
    @Test fun lockedLogsHaveNoPublicAddress() {
        val k = setOf("8.8.8.8", "8.8.4.4")
        assertEquals("OpenVPN: TCP connection established with [AF_INET]•••:1194", Core.maskIps("OpenVPN: TCP connection established with [AF_INET]45.12.3.4:1194", k))
        assertEquals("dial tcp [•••]:443: timeout", Core.maskIps("dial tcp [2a01:4f8:1:2::5]:443: timeout", k))
        for (s in listOf("DNS 8.8.8.8, 8.8.4.4", "listening on 127.0.0.1:3000", "HTTP, Address: 192.168.43.1:10809", "VPN routes: 0.0.0.0/0, ::/0", "Xray core 26.11.5", "Fingerprint: SHA256:ab12")) assertEquals(s, Core.maskIps(s, k))
        val n = Node().apply { type = "hy2"; id = "secretpass"; obfs = "obfspass" }; assertTrue("obfspass" in Core.logSecrets(n))
    }
    @Test fun ssRealityAndVmessExtraSurvive() {
        val ss = "ss://YWVzLTI1Ni1nY206cGFzcw@1.2.3.4:443/?type=tcp&security=reality&sni=a.com&fp=chrome&pbk=KEY123&sid=ab&spx=%2F#x"
        val a = Node.parse(Node.parse(ss)!!.toLink())!!; assertEquals("KEY123", a.pbk); assertEquals("ab", a.sid); assertEquals("/", a.spx)
        for (e in listOf("{\"xPaddingBytes\":\"100-200\"}", "\"{\\\"xPaddingBytes\\\":\\\"100-200\\\"}\"")) {
            val j = "{\"v\":\"2\",\"ps\":\"x\",\"add\":\"a.com\",\"port\":\"443\",\"id\":\"u\",\"net\":\"xhttp\",\"extra\":$e}"
            val b = Node.parse(Node.parse("vmess://" + java.util.Base64.getEncoder().encodeToString(j.toByteArray()))!!.toLink())!!
            assertEquals("100-200", org.json.JSONObject(b.extra).getString("xPaddingBytes"))
        }
        assertFalse(Node.parse(Node.parse(ss)!!.toLink())!!.toLink().contains("extra"))
    }
    @Test fun movedOrRenamedServerKeepsItsConfig() {
        var i = 0
        val loose = listOf<(String) -> String?>({ it.substringAfter('#') }, { it.substringBefore('#') })
        fun m(old: List<String>, new: List<String>) = Store.mergeGroup(old.mapIndexed { x, l -> Profile("o$x", "s", l) }, "s", new, { it }, { "n" + i++ }, loose).associate { it.link to it.id }
        assertEquals(mapOf("ip2#DE" to "o0", "ip3#US" to "o1"), m(listOf("ip1#DE", "ip3#US"), listOf("ip2#DE", "ip3#US")))
        assertEquals("o0", m(listOf("ip1#DE"), listOf("ip1#Germany"))["ip1#Germany"])
        assertTrue(m(listOf("a#X", "b#X"), listOf("c#X", "d#X")).values.all { it.startsWith("n") })   // two could fit: no guess
    }
    @Test fun cutList() {
        assertTrue(SubSync.looksCut(50, 1)); assertTrue(SubSync.looksCut(50, 30)); assertFalse(SubSync.looksCut(50, 40)); assertTrue(SubSync.looksCut(5, 1)); assertTrue(SubSync.looksCut(9, 3)); assertTrue(SubSync.looksCut(50, 20)); assertFalse(SubSync.looksCut(3, 1)); assertFalse(SubSync.looksCut(0, 3))
    }
    @Test fun wordsInFiveLanguages() {
        val l = listOf("en", "fa", "ru", "zh", "ar")
        assertEquals(5, l.map { Words.panelProxy(it) }.toSet().size); assertEquals(Words.panelProxy("en"), Words.panelProxy("ur"))
        for (x in l) { assertTrue(Words.panelProxy(x).let { "3128" in it && "443" in it && "TLS" in it && "OpenVPN" in it }) }
    }
    @Test fun wordsOfTheApp() {
        val lines = java.io.File("src/main/res/raw/words.txt").readLines().filter { !it.startsWith("#") && it.isNotBlank() }; val put = Regex("""\{\d""")
        for (l in lines) { val c = l.split('¦'); assertEquals(l, 5, c.size); assertTrue(l, c.all { it.isNotBlank() }); for (x in c) assertEquals(l, put.findAll(c[0]).map { it.value }.sorted().toList(), put.findAll(x).map { it.value }.sorted().toList()) }
        assertEquals(lines.size, lines.map { it.substringBefore('¦') }.toSet().size)
        val ar = Words.Table(lines.asSequence(), "ar"); val ru = Words.Table(lines.asSequence(), "ru")
        assertEquals("متصل", ar.tr("Connected")); assertEquals("● Подключено · только часть адресов", ru.tr("● Connected · only some addresses"))
        assertEquals("Удалить Berlin?\n\nОн из подписки и останется удалённым после обновления.", ru.tr("Delete Berlin?\n\nIt is from a subscription: it stays deleted when the subscription refreshes."))
        assertEquals("Удалить этот конфиг?", ru.tr("Delete this config?")); assertEquals("Работает · 85 мс. Сайт ответил через него.", ru.tr("It works · 85 ms. A website answered through it."))
        assertEquals("❌ Обнаружена утечка: сайты видят ваш адрес 1.2.3.4; тест DNS без ответа", ru.tr("❌ Leak detected — websites see your own address 1.2.3.4; the DNS test got no answer")); assertEquals("Прокси панели, Вкл", ru.tr("Panel proxy, on"))
        assertEquals("✅ Утечки нет: сайты видят ваш сервер", ru.tr("✅ No leak detected: websites see your server")); assertEquals("Конфигов: 5", ru.tr("5 configs"))
        assertTrue(ar.tr("V2Ray: leave it").let { it == "V2Ray: leave it" }); assertTrue(ar.tr("Skip TLS verification").first() in 'ء'..'ي'); assertTrue(ar.tr("SHA-256 fingerprint:").isNotEmpty())
        // names, addresses and payloads stay
        for (s in listOf("Berlin config", "Greencloud 1", "10.0.0.1:443", "GET / HTTP/1.1[crlf]Host: [host][crlf][crlf]", "VLESS · tcp · tls", "", "•••")) for (t in listOf(ar, ru)) assertEquals(s, t.tr(s))
        assertEquals("متصل", ar.tr("Connected"))
    }
    @Test fun payloadGuide() {
        for ((en, l) in Words.GUIDE) { assertEquals(en, 4, l.size); assertTrue(en, l.all { it.isNotBlank() }); assertEquals(en, Words.t(en, "de")); assertEquals(l[3], Words.t(en, "ar")) }
        for (en in listOf(GuideActivity.TITLE, GuideActivity.ABOUT) + GuideActivity.WORDS.map { it.second } + GuideActivity.WRONG.map { it.second }) assertTrue(en, en in Words.GUIDE)
        // every line the screen asks for is there: read from its own text
        val src = java.io.File("src/main/java/com/rex/vpn/GuideActivity.kt").readText()
        val asked = Regex("""(?:Words\.t|head)\("([^"]+)"\)""").findAll(src).map { it.groupValues[1] }.toList(); assertTrue(asked.size > 25); for (en in asked) assertTrue(en, en in Words.GUIDE)
        for (list in listOf(Node.V2_PAYLOADS, Node.PAYLOADS, Node.OVPN_PAYLOADS)) for (k in GuideActivity.EASY + GuideActivity.CDN) assertTrue(k, k in list)
        // the same payloads as in the panel's guide
        val g = "GET /v2 HTTP/1.1[crlf]Host: [host][crlf]"; val k = "Sec-WebSocket-Version: 13[crlf]Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==[crlf]"
        assertEquals(listOf(g + "Upgrade: websocket[crlf][crlf]", g + "Upgrade: websocket[crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf][crlf]", g + "Upgrade: websocket[crlf]Connection: Upgrade[crlf]" + k + "[crlf]", g + "[split]Upgrade: websocket[crlf][crlf]",
            g + "Upgrade: websocket[crlf]Connection: Upgrade[crlf]" + k + "User-Agent: [ua][crlf][crlf]"), (GuideActivity.EASY + GuideActivity.CDN).map { Node.V2_PAYLOADS[it] })
    }
    @Test fun openVpnAllOrSome() {
        val s = Ovpn.Spec(); assertTrue(Ovpn.allTraffic(s)); s.routes.add("10.8.0.0" to 24); assertFalse(Ovpn.allTraffic(s))
        s.routes.add("0.0.0.0" to 1); assertFalse(Ovpn.allTraffic(s)); s.routes.add("128.0.0.0" to 1); assertTrue(Ovpn.allTraffic(s))
    }
    @Test fun hotspotCanNotReachThePhoneItself() {
        val r = Core.tetherRules(); assertEquals(2, r.size); assertTrue(r.all { it.getString("outboundTag") == "block" }); assertTrue(r[1].getJSONArray("ip").toString().contains("127.0.0.0"))
    }
}
