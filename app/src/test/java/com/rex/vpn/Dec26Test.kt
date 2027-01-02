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

class Dec31Test {
    @Test fun flagsOnlyForCountries() {
        for (s in listOf("VLESS WS TLS", "SSH TLS", "SSH 50GB", "100 GB", "SS server", "Server CF", "WS-1", "[WS] fast", "1.5 GB VIP")) assertNull(s, Geo.codeFromName(s))
        assertEquals("GB", Geo.codeFromName("GB 1")); assertEquals("DE", Geo.codeFromName("DE WS TLS")); assertEquals("NL", Geo.codeFromName("NL 100GB")); assertEquals("DE", Geo.codeFromName("Germany SSH")); assertEquals("US", Geo.codeFromName("us2 TLS"))
    }
    @Test fun tabOrder() {
        val l = listOf(Group("default", "Default", ""), Group("a", "A", "https://a"), Group("b", "B", ""), Group("c", "C", "https://c"))
        assertEquals("default,c,a,b", Store.ordered(l, listOf("default", "c", "a", "b")).joinToString(",") { it.id })
        assertEquals("default,b,a,c", Store.ordered(l, listOf("b", "a")).joinToString(",") { it.id })   // one that came meanwhile stays, at the end
        assertTrue(l[2].own); assertFalse(l[0].own); assertFalse(l[1].own)
        val back = Store.decodeGroups(Store.encodeGroups(Store.ordered(l, listOf("c", "b", "a")))); assertEquals("default,c,b,a", back.joinToString(",") { it.id }); assertTrue(back[2].own)
    }
    @Test fun loginOrWebsite() {
        assertFalse(AuthFail.isAuth("HTTP/1.1 401 Unauthorized")); assertTrue(AuthFail.isAuth("HTTP/1.1 407 Proxy Authentication Required")); assertTrue(AuthFail.isAuth("Auth fail"))
    }
    @Test fun ipv6InPayload() {
        assertEquals("CONNECT [2001:db8::1]:443 HTTP/1.1\r\nHost: [2001:db8::1]\r\n\r\n", Payload.expand("CONNECT [host_port] HTTP/1.1[crlf]Host: [host][crlf][crlf]", "2001:db8::1", 443, "", 0))
        assertEquals("CONNECT a.com:443 HTTP/1.0\r\n\r\n", Payload.expand("[real_raw]", "a.com", 443, "", 0))
    }
    @Test fun portBeforeTls() {
        val free = java.net.ServerSocket(0).use { it.localPort }; val t = NetTest(Way())
        val x = t.tls(java.net.InetAddress.getByName("127.0.0.1"), free, "a.com", { _, _ -> null })[0]; assertEquals(Finding.BAD, x.state); assertEquals("Port $free is closed", x.detail)
        java.net.ServerSocket(0).use { s -> Thread { try { val c = s.accept(); c.getOutputStream().write("SSH-2.0-x\r\n".toByteArray()); Thread.sleep(300); c.close() } catch (e: Exception) { } }.start()
            val y = t.tls(java.net.InetAddress.getByName("127.0.0.1"), s.localPort, "a.com", { _, _ -> null })[0]; assertEquals(Finding.BAD, y.state); assertFalse(y.detail, y.detail.startsWith("Port ")) }
    }
    @Test fun otherPingPage() { assertTrue(Core.otherPage("https://www.gstatic.com/generate_204").contains("cloudflare")); assertTrue(Core.otherPage("https://wrong.example").contains("gstatic")) }
    @Test fun resultsOfTheNetworkTest() {
        val lines = java.io.File("src/main/res/raw/words.txt").readLines().filter { !it.startsWith("#") && it.isNotBlank() }; val ru = Words.Table(lines.asSequence(), "ru")
        // every sentence that the test can say is there
        val src = java.io.File("src/main/java/com/rex/vpn/NetTest.kt").readText()
        for (m in Regex("\"([A-Z][^\"$\\\\]{24,}\\.)\"").findAll(src)) { val s = m.groupValues[1]; if ("HTTP/1" !in s) assertNotEquals(s, s, ru.tr(s)) }
        for (s in listOf("Port 443 is closed", "2 of 3 open: 22, 80", "average 20 · lowest 10 · highest 30 · jitter 4 ms · loss 0%", "None of 19 is open", "example.com was not found")) assertNotEquals(s, s, ru.tr(s))
        assertEquals("Новая вкладка", ru.tr("New tab"))
    }

    /** A small SOCKS5 server with a login, like the app's own door into the tunnel: TCP goes on to this machine, whatever the address. */
    private fun door(to: Int): java.net.ServerSocket { val lo = java.net.InetAddress.getByName("127.0.0.1"); val s = java.net.ServerSocket(0, 50, lo)
        kotlin.concurrent.thread(isDaemon = true) { while (true) { val c = s.accept(); kotlin.concurrent.thread(isDaemon = true) { try { val i = java.io.DataInputStream(c.getInputStream()); val o = c.getOutputStream()
            i.readFully(ByteArray(4)); o.write(byteArrayOf(5, 2)); i.read(); i.readFully(ByteArray(i.read())); i.readFully(ByteArray(i.read())); o.write(byteArrayOf(1, 0))
            i.readFully(ByteArray(4)); i.readFully(ByteArray(i.read())); val port = i.readUnsignedShort(); o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush()
            val u = java.net.Socket(); try { u.connect(java.net.InetSocketAddress(lo, if (port == 80 || port == 443) to else port), 1000) } catch (e: Exception) { c.close(); return@thread }
            kotlin.concurrent.thread(isDaemon = true) { try { c.getInputStream().copyTo(u.getOutputStream()) } catch (e: Exception) { }; try { u.close() } catch (e: Exception) { } }
            try { u.getInputStream().copyTo(c.getOutputStream()) } catch (e: Exception) { }; c.close() } catch (e: Exception) { } } } }
        return s }

    @Test fun testsThroughTheVpn() {
        val lo = java.net.InetAddress.getByName("127.0.0.1"); val web = java.net.ServerSocket(0, 50, lo)
        kotlin.concurrent.thread(isDaemon = true) { while (true) { val c = web.accept(); kotlin.concurrent.thread(isDaemon = true) { try { c.use { val i = c.getInputStream(); val b = StringBuilder(); while (!b.endsWith("\r\n\r\n")) { val x = i.read(); if (x < 0) return@use; b.append(x.toChar()) }
            val path = b.toString().split(' ')[1]; Thread.sleep(20)
            c.getOutputStream().write(when (path) { "/a" -> "HTTP/1.1 301 Moved Permanently\r\nLocation: /b?x=1\r\n\r\n"; "/b?x=1" -> "HTTP/1.1 302 Found\r\nLocation: http://93.184.216.34/c\r\n\r\n"; "/round" -> "HTTP/1.1 302 Found\r\nLocation: /round\r\n\r\n"; else -> "HTTP/1.1 200 OK\r\nX-Got: " + b.contains("Authorization") + "\r\n\r\nhi" }.toByteArray()) } } catch (e: Exception) { } } } }
        val d = door(web.localPort); val t = NetTest(TunnelWay(d.localPort, "u", "p", listOf("1.1.1.1"))); val far = java.net.InetAddress.getByName("93.184.216.34")
        assertTrue(t.tunnel); assertEquals(Finding.OK, t.port(far, 80).state); val ms = t.beat(far, 80); assertTrue("$ms", ms != null && ms in 15..900)
        java.net.ServerSocket(0, 5, lo).use { q -> kotlin.concurrent.thread(isDaemon = true) { try { while (true) { val c = q.accept(); kotlin.concurrent.thread(isDaemon = true) { try { c.getInputStream().read(); c.close() } catch (e: Exception) { } } } } catch (e: Exception) { } }; assertEquals(Finding.WARN, t.port(far, q.localPort).state) }   // ends without a word: not "open"
        val no = java.net.ServerSocket(0).use { it.localPort }; assertEquals(Finding.BAD, t.port(far, no).state); assertNull(t.beat(far, no)); assertTrue(t.tls(far, no, "a.com", { _, _ -> null })[0].detail.startsWith("Closed"))
        val r = t.respond("http://93.184.216.34/a", "GET", "Authorization: x", null); assertTrue(r[0].title.contains(" 301 ")); val l = t.chain("http://93.184.216.34/a", r, "GET", "Authorization: x")
        assertEquals("HTTP/1.1 302 Found|HTTP/1.1 200 OK", l.joinToString("|") { it.title }); assertTrue(l[1].detail.startsWith("http://93.184.216.34/c"))
        val o = t.respond("http://93.184.216.34/round", "GET", "", null); assertEquals("It goes in a circle", t.chain("http://93.184.216.34/round", o, "GET", "").single().title)
        d.close(); web.close()
    }
    @Test fun whereItLeads() {
        assertEquals("https://b.com/x", NetTest.target("http://a.com/y", "https://b.com/x#z")); assertEquals("http://a.com/x/z", NetTest.target("http://a.com/x/y?q", "z")); assertEquals("http://b.com/", NetTest.target("http://a.com", "//b.com/")); assertNull(NetTest.target("http://a.com", "intent://x"))
        assertEquals("http://a.com", NetTest.full("a.com")); assertEquals("https://a.com:443/x", NetTest.full("a.com:443/x"))
    }

    @Test fun cloudflareIsNoCountry() {
        for (ip in listOf("104.16.0.1", "104.27.255.255", "172.67.1.1", "188.114.96.3", "162.159.200.1", "131.0.75.9", "2606:4700::6810:1", "[2606:4700:3037::ac43:1]", "2a06:98c7::1")) assertTrue(ip, Geo.isCloudflare(ip))
        for (ip in listOf("104.28.0.1", "172.72.0.1", "188.114.112.1", "8.8.8.8", "49.12.1.1", "2606:4701::1", "2a06:98c8::1", "cdn.example.com", "")) assertFalse(ip, Geo.isCloudflare(ip))
        val now = 1_800_000_000_000L
        assertEquals(Geo.CDN, Geo.parseCache(Geo.encodeCache(Geo.CDN, now), now)!!.code); assertEquals("US", Geo.parseCache(Geo.encodeCache("US", now), now)!!.code)
        assertNull(Geo.parseCache("US@$now", now)); assertEquals("DE", Geo.parseCache("DE@$now", now)!!.code)   // only the old US is asked again
        assertEquals("☁️", Geo.flag(Geo.CDN)); assertEquals("DE", Flags.one(listOf(null, "DE", "DE"))); assertNull(Flags.one(listOf("DE", "NL"))); assertNull(Flags.one(listOf(null)))
        assertEquals("US", Geo.codeFromName("US CDN 1"))   // the name comes first
    }

    @Test fun tlsHello() {   // read by the JVM's own TLS server: it answers something
        val e = javax.net.ssl.SSLContext.getDefault().createSSLEngine(); e.useClientMode = false
        val inp = java.nio.ByteBuffer.wrap(NetTest.HELLO); val out = java.nio.ByteBuffer.allocate(65536)
        assertEquals(NetTest.HELLO.size, e.unwrap(inp, out).bytesConsumed()); assertEquals(javax.net.ssl.SSLEngineResult.HandshakeStatus.NEED_TASK, e.handshakeStatus)
    }

    @Test fun loginStaysWhereItBelongs() {
        assertTrue(NetTest.sameDoor("https://a.com/x", "https://a.com/y")); assertTrue(NetTest.sameDoor("http://a.com", "https://a.com/")); assertTrue(NetTest.sameDoor("https://a.com:443/", "https://A.com/"))
        assertFalse(NetTest.sameDoor("https://a.com/", "http://a.com/")); assertFalse(NetTest.sameDoor("https://a.com/", "https://b.com/")); assertFalse(NetTest.sameDoor("https://a.com/", "https://a.com:8443/")); assertFalse(NetTest.sameDoor("http://a.com:8080/", "http://a.com/"))
        assertTrue(NetTest.secret("Accept: x\nAuthorization: Basic a")); assertFalse(NetTest.secret("Accept: x"))
    }

    @Test fun subscriptionGoesTheOtherWayOnlyAfterAFailure() {
        assertTrue(Core.otherWay(java.net.SocketTimeoutException())); assertTrue(Core.otherWay(java.net.ConnectException())); assertTrue(Core.otherWay(Core.PanelSays(403))); assertTrue(Core.otherWay(Core.PanelSays(502)))
        assertFalse(Core.otherWay(Core.CertConfirm("aa"))); assertFalse(Core.otherWay(Core.PanelSays(404))); assertFalse(Core.otherWay(Exception("empty")))
    }

    @Test fun wordsOfTheTestDetails() {
        val ru = Words.Table(java.io.File("src/main/res/raw/words.txt").readLines().asSequence(), "ru")
        assertEquals("TLSv1.3  в этом Android его нет\nTLSv1.2  да", ru.tr("TLSv1.3  this Android does not have it\nTLSv1.2  yes"))
        assertTrue(ru.tr("Good (through the VPN, port 443)").endsWith("(через VPN, порт 443)"))
    }

    private fun line(l: String) = DnsSsh(android.content.ContextWrapper(null), Node.parse(l)!!).cmd("x", listOf("1.1.1.1:53"), "1.1.1.1:53", 5000).joinToString(" ")
    @Test fun dnsEngineSwitches() {
        val vay = line("rexdns://vay/u:p@y.a.b?ns=y.a.b&res=1.1.1.1:53&pubkey=ab")
        assertTrue("-max-qname-len 200" in vay); assertFalse("-kcp-window-size" in vay); assertFalse("-idle-timeout" in vay)
        val fast = line("rexdns://v2dns/u@v.a.b?ns=v.a.b&res=1.1.1.1:53&pubkey=ab&fe=1")
        assertTrue("-max-qname-len 200" in fast && "-dnstt-compat" in fast); assertFalse("-idle-timeout" in fast)
        val plain = line("rexdns://v2dns/u@v.a.b?ns=v.a.b&res=1.1.1.1:53&pubkey=ab")
        for (x in listOf("-idle-timeout", "-keepalive", "-kcp-window-size", "-max-qname-len")) assertFalse(x, x in plain)
        assertFalse(Node().fast); assertTrue(line("rexdns://v2dns/u@v.a.b?ns=v.a.b&res=1.1.1.1:53&pubkey=ab&fe=1&ql=101").contains("-max-qname-len 101"))
    }

    @Test fun dnsWay() {
        assertTrue("-udp-shared-socket" in line("rexdns://vay/u:p@y.a.b?ns=y.a.b&res=1.1.1.1:53&pubkey=ab"))
        assertEquals("8.8.8.8 does not answer in this network. Write another DNS resolver in the config.", DnsWay.silent(listOf("8.8.8.8:53"), false))
        assertEquals("8.8.8.8, 45.1.2.3:5353 do not answer in this network. Write another DNS resolver in the config.", DnsWay.silent(listOf("8.8.8.8:53", "45.1.2.3:5353"), false))
        assertTrue(DnsWay.silent(listOf("8.8.8.8:53"), true).startsWith("8.8.8.8 answers, but does not take this tunnel's domain now")); assertFalse(AuthFail.isAuth(DnsWay.silent(listOf("8.8.8.8:53"), true)))
        for (d in listOf("t.a.b", "tunnel.some-longer-name.example.org")) for (l in DnsWay.LENS) { val x = DnsWay.name(d, l); assertTrue(x, x.length in l - 4..l - 2 && x.endsWith(".$d") && x.split('.').all { it.length in 1..63 }) }
        // a server that answers names up to a length, or only the common name, or nothing; the questions leave over the given port
        val seen = java.util.concurrent.CopyOnWriteArrayList<Int>()
        fun server(most: Int) = java.net.DatagramSocket(0, java.net.InetAddress.getByName("127.0.0.1")).also { s -> Thread { try { while (true) {
            val p = java.net.DatagramPacket(ByteArray(600), 600); s.receive(p); seen.add(p.port); val common = String(p.data, 0, p.length, Charsets.ISO_8859_1).contains("google")
            if (most > 0 && (common || p.length - 16 <= most)) { p.data[2] = 0x81.toByte(); s.send(p) } } } catch (e: Exception) { } }.apply { isDaemon = true }.start() }
        val free = java.net.DatagramSocket(0).use { it.localPort }
        val all = listOf(250, 160, 20, 0).map { server(it) }; val at = all.map { "127.0.0.1:" + it.localPort }
        val said = DnsWay.probe(at, free, "t.a.b", ms = 600); assertEquals(listOf(200, 150, 0, 0), said.map { it.len })
        assertEquals(listOf(DnsWay.Reply.TUNNEL, DnsWay.Reply.TUNNEL, DnsWay.Reply.RESOLVER, DnsWay.Reply.NONE), said.map { it.reply })
        assertEquals(listOf(200, 200, 150, 150, 101, 0), listOf(listOf(200), listOf(200, 200, 150), listOf(200, 150), listOf(0, 200, 150, 150), listOf(101, 101), listOf(0, 0)).map { DnsWay.length(it) })
        val t = System.currentTimeMillis(); assertEquals(200, DnsWay.probe(at.take(1), free, "t.a.b")[0].len); assertTrue(System.currentTimeMillis() - t < 1000)   // no waiting when it answers
        assertEquals(setOf(free), seen.toSet()); all.forEach { it.close() }
        java.net.DatagramSocket(free).use { assertEquals(DnsWay.Reply.NONE, DnsWay.probe(listOf("127.0.0.1:9"), free, "t.a.b", ms = 200)[0].reply) }   // the port is taken: not a crash
    }

    @Test fun flagIsAskedAgain() {
        val now = 1_700_000_000_000L
        for (old in listOf("NL", "US2")) { val x = Geo.parseCache("$old@$now", now + 1000)!!; assertEquals(old.take(2), x.code); assertFalse(x.fresh) }   // kept for 30 days by older versions: shown, but asked again
        assertTrue(Geo.parseCache(Geo.encodeCache("US", now), now + 1000)!!.fresh); assertTrue(Geo.parseCache(Geo.encodeCache(Geo.CDN, now), now)!!.fresh)
        assertFalse(Geo.parseCache(Geo.encodeCache("DE", now), now + 86_400_001L)!!.fresh)
    }

    @Test fun dnsAnswersAreChecked() {
        val q = DnsWay.ask(77, "0ab.t.a.b", 16); val a = q.copyOf(); a[2] = 0x81.toByte()
        assertTrue(DnsWay.answers(q, a, a.size)); assertTrue(DnsWay.answers(q, String(a, Charsets.ISO_8859_1).uppercase().toByteArray(Charsets.ISO_8859_1).also { it[2] = a[2] }, a.size))
        assertFalse(DnsWay.answers(q, DnsWay.ask(77, "0ac.t.a.b", 16), q.size)); assertFalse(DnsWay.answers(q, a, a.size - 1)); assertFalse(DnsWay.answers(null, a, a.size))
        // answers from another address than the one that was asked, and with a wrong name, do not count
        val lo = java.net.InetAddress.getByName("127.0.0.1")
        for (wrongName in listOf(false, true)) java.net.DatagramSocket(0, lo).use { s -> java.net.DatagramSocket(0, lo).use { other ->
            Thread { try { while (true) { val p = java.net.DatagramPacket(ByteArray(600), 600); s.receive(p); p.data[2] = 0x81.toByte()
                if (wrongName) { p.data[14] = '-'.code.toByte(); s.send(p) } else other.send(p) } } catch (e: Exception) { } }.apply { isDaemon = true }.start()
            val free = java.net.DatagramSocket(0).use { it.localPort }
            assertEquals(DnsWay.Reply.NONE, DnsWay.probe(listOf("127.0.0.1:" + s.localPort), free, "t.a.b", ms = 300)[0].reply) } }
    }

    @Test fun dnsErrorsAreNoTunnel() {
        // what the resolver says to the tunnel's names / to the common one: 3 = no such name (a healthy tunnel server), 2 = failed, 5 = refused
        for ((codes, want) in listOf((3 to 0) to DnsWay.Reply.TUNNEL, (0 to 0) to DnsWay.Reply.TUNNEL, (2 to 0) to DnsWay.Reply.RESOLVER, (5 to 0) to DnsWay.Reply.RESOLVER, (5 to 5) to DnsWay.Reply.NONE))
            java.net.DatagramSocket(0, java.net.InetAddress.getByName("127.0.0.1")).use { s ->
                Thread { try { while (true) { val p = java.net.DatagramPacket(ByteArray(600), 600); s.receive(p); val common = String(p.data, 0, p.length, Charsets.ISO_8859_1).contains("google")
                    p.data[2] = 0x81.toByte(); p.data[3] = (if (common) codes.second else codes.first).toByte(); s.send(p) } } catch (e: Exception) { } }.apply { isDaemon = true }.start()
                val free = java.net.DatagramSocket(0).use { it.localPort }
                assertEquals("$codes", want, DnsWay.probe(listOf("127.0.0.1:" + s.localPort), free, "t.a.b", ms = 400)[0].reply) }
    }

    @Test fun addressWithPort() {
        for (a in listOf("2001:db8::1", "::1", "fe80::1:2", "1.2.3.4", "vpn.example.com", "[2001:db8::1]")) assertNull(a, Node.splitPort(a))
        assertEquals("vpn.example.com" to 443, Node.splitPort("vpn.example.com:443")); assertEquals("2001:db8::1" to 8443, Node.splitPort("[2001:db8::1]:8443")); assertEquals("1.2.3.4" to 80, Node.splitPort("1.2.3.4:80"))
        for (a in listOf("vpn.example.com:", "vpn.example.com:abc", "1.2.3.4:123456")) assertEquals(a, 0, Node.splitPort(a)!!.second)
    }

    @Test fun flagWordsOfEnglish() {
        for (s in listOf("MY VPN", "MY SERVER", "NO TLS", "NO CDN", "IT team", "VLESS IN 443", "IS FAST", "ARM VPS", "TUN mode", "FREE AND FAST")) assertNull(s, Geo.codeFromName(s))
        assertEquals("IN", Geo.codeFromName("[IN] 1")); assertEquals("IN", Geo.codeFromName("IN2 fast")); assertEquals("NO", Geo.codeFromName("no-oslo")); assertEquals("MY", Geo.codeFromName("MY")); assertEquals("IT", Geo.codeFromName("IT Milan"))
    }

    @Test fun queryLengths() {
        assertEquals(DnsWay.LENS, DnsWay.lengths("t4.example.org", true, 0)); assertEquals(DnsWay.LENS, DnsWay.lengths("t4.example.org", false, 200))   // 200 from a panel's link
        assertEquals(listOf(150), DnsWay.lengths("t4.example.org", false, 150)); assertEquals(listOf(253), DnsWay.lengths("t4.example.org", true, 253))
        assertEquals(listOf(60), DnsWay.lengths("v.abcdef.io", false, 60)); assertEquals(listOf(68), DnsWay.lengths("v.abcdefghijklmnop.io", false, 60))   // 11 characters fit, 21 do not
        assertEquals(listOf(200, 150, 105), DnsWay.lengths("a".repeat(30) + ".bcdefgh.org", true, 0))   // a domain of 42 characters
    }

    @Test fun silentTunnelIsSeen() {
        val lo = java.net.InetAddress.getByName("127.0.0.1"); val id = "11111111-2222-3333-4444-555555555555"; var got = byteArrayOf()
        java.net.ServerSocket(0, 5, lo).use { s -> Thread { try { s.accept().use { c -> val b = ByteArray(300); val k = c.getInputStream().read(b); got = b.copyOf(k); c.getOutputStream().write(byteArrayOf(0, 0, 72)) } } catch (e: Exception) { } }.start(); assertTrue(Multi.answers(s.localPort, id, 2000)) }
        assertEquals(0, got[0].toInt()); assertEquals(0x11, got[1].toInt()); assertEquals(80, got[20].toInt()); assertEquals(29, got[22].toInt())
        java.net.ServerSocket(0, 5, lo).use { s -> assertFalse(Multi.answers(s.localPort, id, 300)) }   // it listens and says nothing
        assertTrue(Multi.answers(1, "no uuid"))
    }

    @Test fun standInPassesOn() {
        val lo = java.net.InetAddress.getByName("127.0.0.1")
        java.net.ServerSocket(0, 50, lo).use { live ->
            Thread { try { while (true) { val c = live.accept(); Thread { c.use { val b = it.getInputStream().readBytes(); it.getOutputStream().write(b) } }.start() } } catch (e: Exception) { } }.apply { isDaemon = true }.start()
            var to = live.localPort; val st = StandIn { to }
            fun echo(s: java.net.Socket, n: Int): Int { s.soTimeout = 5000; s.getOutputStream().write(ByteArray(n)); s.shutdownOutput(); return s.getInputStream().readBytes().size }
            repeat(5) { java.net.Socket(lo, st.port).use { assertEquals(300_000, echo(it, 300_000)) } }
            assertEquals(1_500_000L, st.came.get())   // what came out of the tunnel is counted: a slow one that brings data is not dead
            to = 0; java.net.Socket(lo, st.port).use { it.soTimeout = 3000; assertEquals(-1, try { it.getInputStream().read() } catch (e: java.io.IOException) { -1 }) }
            to = live.localPort; val open = java.net.Socket(lo, st.port); Thread.sleep(200); st.close()
            assertEquals(5000, echo(open, 5000)); open.close()   // a connection that runs is not cut
        }
    }

    @Test fun tunnelsComeBack() {
        assertEquals(listOf(3000L, 10000L, 30000L, 30000L), (0..3).map { Multi.again(it) }); assertEquals(120000L, Multi.again(9))
        assertEquals("b", DnsSsh.nextResolver(listOf("a", "b"), "a")); assertEquals("a", DnsSsh.nextResolver(listOf("a", "b"), "b")); assertEquals("a", DnsSsh.nextResolver(listOf("a", "b"), "gone"))
    }

    @Test fun ovpnOverTcp() {
        for (x in listOf("client\nproto tcp\nremote a.b 443", "proto tcp-client", "remote a.b 443 tcp", "  proto   tcp4")) assertTrue(x, Ovpn.overTcp(x))
        for (x in listOf("proto udp\nremote a.b 1194", "remote a.b 1194 udp", "remote tcp.a.b 1194", "proto tcp\nsocket-flags TCP_NODELAY", "")) assertFalse(x, Ovpn.overTcp(x))
    }

    @Test fun parallelInLinks() {
        val one = "udpcustom://a.example:36712@u:p#X"; val n = Node.parse(one)!!
        assertEquals(1, n.par); assertEquals(one, n.toLink())   // one tunnel: the link is the same as ever
        n.par = 5; assertEquals("udpcustom://a.example:36712@u:p?par=5#X", n.toLink()); assertEquals(5, Node.parse(n.toLink())!!.par); assertEquals("u:p", Node.parse(n.toLink())!!.id)
        assertEquals(5, Node.parse(one.replace("#", "?par=99#"))!!.par); assertEquals(1, Node.parse(one.replace("#", "?par=0#"))!!.par)
        n.id = "u:a?par=3"; Node.parse(n.toLink())!!.let { assertEquals("u:a?par=3", it.id); assertEquals(5, it.par) }   // a password that looks like it
        assertEquals("u:a?par=3", Node.parse("a.example:36712@u:a?par=3")!!.id)   // the panel's own line is taken as it is
        val slip = Node.parse("rexdns://slip/u:p@a.example?ns=t.a.example&res=1.1.1.1%3A53&par=5#S")!!
        assertEquals(5, slip.par); assertEquals(5, Node.parse(slip.toLink())!!.par)
    }

    @Test fun updateKeepsParallel() {
        val new = "udpcustom://a.example:36712@u:p#X"; val mine = Node.parse(new)!!.also { it.par = 4 }.toLink()
        assertEquals(mine, Store.keepPar(mine, new)); assertEquals(new, Store.keepPar(new, new))
        assertEquals("udpcustom://a.example:36712@u:q?par=4#X", Store.keepPar(mine, new.replace(":p#", ":q#")))   // a new password of the panel, and my tunnels
        val dns = "rexdns://dnstt/u:p@a.example?ns=t.a.example&res=1.1.1.1%3A53&pubkey=ab"
        assertEquals("$dns&par=2#D", Store.keepPar("$dns&par=5#D", "$dns&par=2#D"))   // the panel says how many: the panel counts
        assertEquals("vless://x@a.example:1#X", Store.keepPar(mine, "vless://x@a.example:1#X")); assertEquals("???", Store.keepPar(mine, "???"))
        val out = Store.mergeGroup(listOf(Profile("7", "s", mine, 55)), "s", listOf(new), { Node.parse(it)!!.addr }, { "9" })
        assertEquals("7", out[0].id); assertEquals(mine, out[0].link); assertEquals(55, out[0].ping)
    }

    @Test fun onePhoneForTheServer() {
        val top = 3809L * 65536 + 65535
        for (b in listOf(1L, 250_000_000L % top, top)) { val l = (0..16).map { PhoneId.conv(b, it) }
            assertEquals(17, l.toSet().size); assertTrue(l.all { it in 1..0xffffffffL }); assertEquals(1, l.map { (it shr 16) % 3810 to (it and 0xffff) }.toSet().size) }   // the same phone for the server
        val run = (0..4).flatMap { PhoneId.turns(it, 0) + PhoneId.turns(it, 1) }
        assertEquals((0..9).toSet(), run.toSet())
        for (t in 0..4) { assertEquals(t, PhoneId.turns(t, 0)[0]); assertEquals(t + 5, PhoneId.turns(t, 1)[0]); assertEquals(PhoneId.turns(t, 0).toSet(), PhoneId.turns(t, 7).toSet()) }   // never one of another tunnel
        for (s in listOf(0, 1, 6, 7, -1, Int.MAX_VALUE, Int.MIN_VALUE)) { val p = PhoneId.turns(-1, s); assertEquals(2, p.toSet().size); assertTrue(p.all { it in 10..16 }); PhoneId.turns(4, s) }
    }

    @Test fun newNumberForEveryConnection() {
        var t = 1_000_000_000L; var disk = "77"; var k = 100L; val min = 60_000L   // "77" = what beta 169 saved: not taken over
        fun app() = PhoneId.Base({ disk }, { disk = it }, { t }, { ++k })
        var b = app(); val one = b.take(); assertEquals(101, one)
        t += 300 * min; repeat(4) { assertEquals(one, b.take()) }; b.done(); t += 60 * min; assertEquals(one, b.take())   // five tunnels, hours later one starts again
        repeat(5) { b.done() }; t += 9 * min; assertEquals(one, b.take()); b.done()   // a quick reconnect, or a ping before it
        t += 11 * min; val two = b.take(); assertEquals(102, two)   // a later connection
        t += 120 * min; b = app(); assertEquals(two, b.take()); b.done(); b.done()   // the phone ended the app in the middle of it and it starts again
        t += 9 * min; b = app(); assertEquals(two, b.take()); b.done(); t += 11 * min; b = app(); assertEquals(103, b.take())
        t += 25 * 60 * min; b = app(); assertEquals(104, b.take()); b.done()   // ended in the middle of it, the next day
        t -= 999 * min; assertEquals(105, b.take())   // the clock was set back
    }

    @Test fun sharedUdpCustomLink() {
        val n = Node.parse("udpcustom://a.example:36712@u:p?par=5#X")!!
        assertEquals("udpcustom://a.example:36712@u:p#X", n.linkToShare()); assertEquals(5, n.par); assertEquals("udpcustom://a.example:36712@u:p?par=5#X", n.toLink())
        val d = Node.parse("rexdns://dnstt/u:p@a.example?ns=t.a.example&res=1.1.1.1%3A53&pubkey=ab&par=3#D")!!; assertEquals(d.toLink(), d.linkToShare())   // older apps know it there
    }

    @Test fun routesBesideOpenVpn() {
        val conf = "client\nroute 192.168.5.77 255.255.255.0 net_gateway\n  route 9.9.9.9 255.255.255.255 net_gateway 5\nroute 8.8.8.8 default net_gateway\nroute 10.1.0.0 255.255.0.0\nroute 10.2.0.0 255.255.0.0 vpn_gateway\n" +
            "#route 1.0.0.0 255.0.0.0 net_gateway\nroute a.example 255.255.255.255 net_gateway\nroute 0.0.0.0 0.0.0.0 net_gateway"
        assertEquals(setOf("192.168.5.0" to 24, "9.9.9.9" to 32, "8.8.8.8" to 32), Ovpn.besideOf(conf)); assertTrue(Ovpn.besideOf("client\nremote a 1194").isEmpty())
        fun hit(l: List<Pair<String, Int>>, ip: String) = l.count { Ovpn.network(ip, it.second) == it.first }
        for (base in listOf(listOf("0.0.0.0" to 0), listOf("0.0.0.0" to 1, "128.0.0.0" to 1))) { val w = Ovpn.without(base, listOf("192.168.5.0" to 24, "9.9.9.9" to 32))
            for (ip in listOf("192.168.5.0", "192.168.5.255", "9.9.9.9")) assertEquals(ip, 0, hit(w, ip))
            for (ip in listOf("192.168.4.255", "192.168.6.0", "9.9.9.8", "9.9.9.10", "0.0.0.1", "255.255.255.254", "10.0.0.1", "127.0.0.1", "128.0.0.1")) assertEquals(ip, 1, hit(w, ip)) }
        val some = (0 until 200).map { "9.$it.0.0" to 24 }; val all = listOf("0.0.0.0" to 0)
        assertEquals(1, Ovpn.around(all, listOf("128.0.0.0" to 1))!!.size); assertEquals(0, hit(Ovpn.around(all, some)!!, "9.77.0.5")); assertEquals(1, hit(Ovpn.around(all, some)!!, "9.77.1.5"))
        assertNull(Ovpn.around(all, (0 until 5000).map { "9.${it / 256}.${it % 256}.0" to 24 })); assertNull(Ovpn.around(all, listOf("0.0.0.0" to 1, "128.0.0.0" to 1))); assertEquals(all, Ovpn.around(all, listOf()))   // too many, and nothing left
        fun much(vararg r: Pair<String, Int>) = Ovpn.muchBeside(Ovpn.Spec().also { it.beside.addAll(r) })
        assertTrue(much("0.0.0.0" to 1)); assertTrue(much("9.0.0.0" to 8)); assertFalse(much("192.168.0.0" to 16, "10.0.0.0" to 8, "172.16.0.0" to 12)); assertFalse(much("8.8.8.8" to 32)); assertFalse(much())
        assertEquals(listOf("10.0.0.0" to 8), Ovpn.without(listOf("10.0.0.0" to 8, "9.9.9.9" to 32), listOf("9.9.9.0" to 24)))
    }

    @Test fun udpCustomRefused() {
        for (x in listOf("SOCKS5 TCP error: Application error 0x2 (remote): auth error", "SOCKS5 TCP error: auth error: too many", "Failed to initialize client: auth error: Wrong password")) for (c in listOf(true, false)) assertTrue(x, UdpCustom.refused(x, c))
        for (x in listOf("SOCKS5 TCP error: dial tcp 10.0.0.255:80: connect: permission denied", "SOCKS5 UDP error: connection rejected: unauthorized", "SOCKS5 TCP error: timeout: no recent network activity", "Connected"))
            assertFalse(x, UdpCustom.refused(x, true))   // a website's trouble is not the login's
    }

    @Test fun twoResolversInNewConfigs() {
        assertEquals(listOf("1.1.1.1:53", "9.9.9.9:53"), Node().resList)
        val n = Node.parse("rexdns://dnstt/u:p@t.a.b?ns=t.a.b&res=8.8.8.8%3A53&pubkey=ab#D")!!; assertEquals(listOf("8.8.8.8:53"), n.resList)   // a config keeps its own
        assertEquals(listOf("1.1.1.1:53"), Node.parse("rexdns://dnstt/u:p@t.a.b?ns=t.a.b&pubkey=ab#D")!!.resList)
        val x = Node().also { it.type = "dnstt"; it.ns = "t.a.b"; it.id = "u:p"; it.pbk = "ab"; it.addr = "t.a.b" }; assertEquals(x.resList, Node.parse(x.toLink())!!.resList)
    }

    /** Stop goes through the engines while others start and end: it crashed the app (a list that changed while it was read). */
    @Test fun stopWhileEnginesStart() {
        val bad = java.util.concurrent.atomic.AtomicReference<Throwable?>(); val end = System.currentTimeMillis() + 2500; val made = java.util.concurrent.atomic.AtomicInteger()
        class P : Process() { @Volatile var on = true
            override fun destroy() { on = false }
            override fun exitValue() = if (on) throw IllegalThreadStateException() else 0
            override fun waitFor() = 0
            override fun getInputStream(): java.io.InputStream = java.io.ByteArrayInputStream(ByteArray(0))
            override fun getErrorStream() = getInputStream()
            override fun getOutputStream(): java.io.OutputStream = java.io.ByteArrayOutputStream() }
        val ts = (0..3).map { Thread { try { while (System.currentTimeMillis() < end) { val p = Procs.add(P()); made.incrementAndGet(); Procs.stop(p) } } catch (e: Throwable) { bad.set(e) } } } +
            (0..3).map { Thread { try { while (System.currentTimeMillis() < end) Procs.stopAll() } catch (e: Throwable) { bad.set(e) } } }
        ts.forEach { it.start() }; ts.forEach { it.join() }; assertNull(bad.get()?.toString(), bad.get()); assertTrue(made.get() > 1000)
    }
}
