package com.rex.vpn

import java.net.InetAddress
import java.text.Normalizer
import java.util.Locale

/**
 * Server country for the flag shown next to a config's share button.
 *
 * Privacy: the country is taken from the config's own name first (no network at all).
 * Only when the name says nothing is the server host resolved (exactly like ping/connect
 * already do) and the resulting public IP — nothing else, no hostname, no credentials,
 * no config contents — asked of ipwho.is, the same service "What's my IP?" already uses.
 * The answer is cached persistently per host (see Store.geoCache) so it is asked once.
 * Private/reserved addresses are never queried, and locked configs never reach the
 * lookup at all: for them only the (unencrypted) display name may yield a flag.
 */
object Geo {
    const val GLOBE = "🌐"
    /** In place of a country: the address belongs to Cloudflare's CDN. It says nothing about where the server behind it is. */
    const val CDN = "~"
    const val CLOUD = "☁️"
    private const val OK_TTL = 86_400_000L              // asked again with a ping after a day: addresses move, and the service corrects its answers
    private const val MISS_TTL = 6L * 3_600_000L        // retry a failed lookup later, not on every row draw

    private val iso: Set<String> = Locale.getISOCountries().toSet() + setOf("EU", "XK")
    private val iso3: Map<String, String> by lazy {
        Locale.getISOCountries().mapNotNull { c ->
            try { Locale("", c).isO3Country.takeIf { it.length == 3 }?.let { it to c } } catch (e: Exception) { null }
        }.toMap()
    }

    /** Regional-indicator flag for an ISO alpha-2 code, or the globe when unknown/invalid. */
    fun flag(code: String?): String {
        if (code == CDN) return CLOUD
        val c = normCode(code) ?: return GLOBE
        return c.map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }.joinToString("")
    }

    fun countryName(code: String?): String {
        if (code == CDN) return "Behind the Cloudflare CDN"
        val c = normCode(code) ?: return ""
        return when (c) {
            "EU" -> "Europe"
            "XK" -> "Kosovo"
            else -> try { Locale("", c).getDisplayCountry(Locale.ENGLISH) } catch (e: Exception) { c }
        }
    }

    /** Uppercase valid alpha-2 code (UK folded to GB, whose flag it is), or null. */
    fun normCode(code: String?): String? {
        val c = code?.trim()?.uppercase(Locale.ROOT) ?: return null
        val fixed = if (c == "UK") "GB" else c
        return fixed.takeIf { it.length == 2 && it in iso }
    }

    // ---- country from the config name (remarks), no network ----

    private fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace("&", " and ")
            .replace(Regex("[^a-z0-9]+"), " ").trim()

    /** Country names + common aliases -> code, longest phrase first so "United States" beats "States"-like fragments. */
    private val names: List<Pair<String, String>> by lazy {
        val m = LinkedHashMap<String, String>()
        for (c in Locale.getISOCountries()) {
            val d = try { Locale("", c).getDisplayCountry(Locale.ENGLISH) } catch (e: Exception) { "" }
            if (d.isNotEmpty()) m[norm(d)] = c
        }
        // Display-name variants Java/Android spell differently, native names, and everyday aliases.
        val alias = mapOf(
            "usa" to "US", "america" to "US", "united states of america" to "US", "american" to "US",
            "uk" to "GB", "britain" to "GB", "great britain" to "GB", "england" to "GB", "scotland" to "GB",
            "wales" to "GB", "british" to "GB",
            "holland" to "NL", "nederland" to "NL", "dutch" to "NL",
            "uae" to "AE", "emirates" to "AE",
            "korea" to "KR", "republic of korea" to "KR", "korean" to "KR",
            "vietnam" to "VN", "czechia" to "CZ", "turkiye" to "TR", "turkey" to "TR", "turkish" to "TR",
            "russia" to "RU", "russian" to "RU", "iran" to "IR", "iranian" to "IR",
            "syria" to "SY", "laos" to "LA", "brunei" to "BN", "moldova" to "MD", "bolivia" to "BO",
            "venezuela" to "VE", "tanzania" to "TZ", "palestine" to "PS", "micronesia" to "FM",
            "congo" to "CG", "dr congo" to "CD", "democratic republic of the congo" to "CD",
            "ivory coast" to "CI", "cape verde" to "CV", "east timor" to "TL", "swaziland" to "SZ",
            "macedonia" to "MK", "bosnia" to "BA", "kosovo" to "XK",
            "europe" to "EU", "european union" to "EU",
            "deutschland" to "DE", "german" to "DE", "espana" to "ES", "italia" to "IT",
            "schweiz" to "CH", "suisse" to "CH", "swiss" to "CH", "osterreich" to "AT",
            "polska" to "PL", "polish" to "PL", "sverige" to "SE", "norge" to "NO", "danmark" to "DK",
            "suomi" to "FI", "eesti" to "EE", "latvija" to "LV", "lietuva" to "LT", "cesko" to "CZ",
            "magyarorszag" to "HU", "hrvatska" to "HR", "srbija" to "RS", "ukraina" to "UA",
            "french" to "FR", "japanese" to "JP", "indian" to "IN", "pakistani" to "PK",
            "saint lucia" to "LC", "saint kitts" to "KN", "saint vincent" to "VC",
            "hong kong" to "HK", "taiwan" to "TW",
        )
        for ((k, v) in alias) m[k] = v
        m.entries.map { it.key to it.value }.sortedByDescending { it.first.length }
    }

    /** Well-known server cities (only consulted after names and explicit codes). */
    private val cities: List<Pair<String, String>> by lazy {
        mapOf(
            "frankfurt" to "DE", "berlin" to "DE", "munich" to "DE", "nuremberg" to "DE", "falkenstein" to "DE", "dusseldorf" to "DE",
            "amsterdam" to "NL", "rotterdam" to "NL",
            "london" to "GB", "manchester" to "GB",
            "paris" to "FR", "marseille" to "FR", "roubaix" to "FR", "gravelines" to "FR", "strasbourg" to "FR",
            "zurich" to "CH", "geneva" to "CH", "vienna" to "AT", "warsaw" to "PL", "prague" to "CZ",
            "stockholm" to "SE", "oslo" to "NO", "copenhagen" to "DK", "helsinki" to "FI", "dublin" to "IE",
            "madrid" to "ES", "barcelona" to "ES", "milan" to "IT", "rome" to "IT", "lisbon" to "PT",
            "brussels" to "BE", "tallinn" to "EE", "riga" to "LV", "vilnius" to "LT", "budapest" to "HU",
            "bucharest" to "RO", "sofia" to "BG", "zagreb" to "HR", "belgrade" to "RS",
            "kyiv" to "UA", "kiev" to "UA", "moscow" to "RU", "saint petersburg" to "RU", "st petersburg" to "RU",
            "istanbul" to "TR", "ankara" to "TR", "dubai" to "AE", "tel aviv" to "IL", "cairo" to "EG",
            "johannesburg" to "ZA", "cape town" to "ZA", "lagos" to "NG", "nairobi" to "KE",
            "mumbai" to "IN", "delhi" to "IN", "bangalore" to "IN", "bengaluru" to "IN", "chennai" to "IN", "hyderabad" to "IN",
            "karachi" to "PK", "lahore" to "PK", "islamabad" to "PK", "dhaka" to "BD", "colombo" to "LK", "kathmandu" to "NP",
            "bangkok" to "TH", "kuala lumpur" to "MY", "jakarta" to "ID", "manila" to "PH",
            "hanoi" to "VN", "ho chi minh" to "VN", "saigon" to "VN",
            "tokyo" to "JP", "osaka" to "JP", "seoul" to "KR", "taipei" to "TW",
            "beijing" to "CN", "shanghai" to "CN", "shenzhen" to "CN", "guangzhou" to "CN",
            "sydney" to "AU", "melbourne" to "AU", "perth" to "AU", "brisbane" to "AU", "auckland" to "NZ",
            "toronto" to "CA", "vancouver" to "CA", "montreal" to "CA",
            "new york" to "US", "los angeles" to "US", "chicago" to "US", "dallas" to "US", "miami" to "US",
            "seattle" to "US", "san jose" to "US", "ashburn" to "US", "phoenix" to "US", "denver" to "US",
            "atlanta" to "US", "houston" to "US", "virginia" to "US", "texas" to "US", "california" to "US",
            "oregon" to "US", "illinois" to "US", "florida" to "US",
            "sao paulo" to "BR", "buenos aires" to "AR", "bogota" to "CO", "lima" to "PE", "mexico city" to "MX",
            "tehran" to "IR", "baghdad" to "IQ", "riyadh" to "SA", "jeddah" to "SA", "doha" to "QA",
            "kuwait city" to "KW", "muscat" to "OM", "manama" to "BH", "amman" to "JO", "beirut" to "LB",
            "kabul" to "AF", "tashkent" to "UZ", "almaty" to "KZ", "tbilisi" to "GE", "yerevan" to "AM",
            "baku" to "AZ", "minsk" to "BY", "reykjavik" to "IS", "athens" to "GR", "skopje" to "MK",
            "tirana" to "AL", "sarajevo" to "BA", "podgorica" to "ME", "ljubljana" to "SI",
            "bratislava" to "SK", "valletta" to "MT", "nicosia" to "CY", "chisinau" to "MD",
        ).entries.map { it.key to it.value }.sortedByDescending { it.first.length }
    }

    private fun phraseIn(padded: String, table: List<Pair<String, String>>): String? =
        table.firstOrNull { padded.contains(" " + it.first + " ") }?.second

    /**
     * Country code from a config name/remarks, or null. Order: a flag emoji already in the
     * name, then a country name/alias, then an explicit code (DE, DEU, de1, [de], de-…),
     * then a known server city. Lowercase prose words that happen to be codes ("in", "it",
     * "us") deliberately do not match.
     */
    /** Words of config names that only look like a country: WS is WebSocket, TLS not Timor, 50 GB no flag. */
    private val TECH = setOf("WS", "SS", "CF", "AI", "TV", "PM", "TG", "MB", "KB", "TB", "IP", "SH", "MS", "CC", "TLS", "SSL", "TCP", "UDP", "SSH", "VPN", "CDN", "SNI", "DNS", "VIP", "PRO", "GPT", "NEW", "MAX")
    /** Codes that are also English words: "MY VPN", "NO TLS", "VLESS IN 443", "IT team". Alone in capitals they say nothing; "[IN]", "in-1" and "IN2" still do. */
    private val ENGLISH = setOf("AD", "AM", "AS", "AT", "BE", "BY", "DO", "ID", "IN", "IS", "IT", "LA", "ME", "MY", "NO", "SO", "TO",
        "AND", "ANT", "ARM", "BEN", "CAN", "COM", "CUB", "DOM", "GAB", "GIN", "GUM", "JAM", "LIE", "MAC", "MAR", "MUS", "NIC", "PAN", "PER", "PRY", "SUR", "TON", "TUN", "VAT")
    private val SIZE = Regex("""(?i)\b\d+(?:[.,]\d+)?\s*[kmgt]b\b""")

    fun codeFromName(name0: String?): String? {
        val name = name0?.replace(SIZE, " ")
        fun normCode(c: String?): String? = if (c != null && c.uppercase(Locale.ROOT) in TECH) null else this.normCode(c)
        val n = name?.trim().orEmpty()
        if (n.isEmpty()) return null
        // 1) flag emoji already present: a pair of regional indicators (U+1F1E6..U+1F1FF,
        //    each a surrogate pair D83C DDE6..DDFF)
        fun ri(i: Int): Int? =
            if (i + 1 < n.length && n[i] == '\uD83C' && n[i + 1] in '\uDDE6'..'\uDDFF') n[i + 1] - '\uDDE6' else null
        for (i in 0 until n.length - 3) {
            val a = ri(i); val b = ri(i + 2)
            if (a != null && b != null) normCode("" + ('A' + a) + ('A' + b))?.let { return it }
        }
        val padded = " " + norm(n) + " "
        // 2) country name / alias
        phraseIn(padded, names)?.let { return it }
        // 3) explicit codes
        Regex("""[\(\[]\s*([A-Za-z]{2})\s*[\)\]]""").find(n)?.let { normCode(it.groupValues[1])?.let { c -> return c } }
        Regex("""^\s*([A-Za-z]{2})[-_.]""").find(n)?.let {
            if (!it.groupValues[1].equals("my", true)) normCode(it.groupValues[1])?.let { c -> return c }
        }
        for (tok in n.split(Regex("[^A-Za-z0-9]+"))) {
            if (tok.isEmpty()) continue
            if (tok.length == 2 && tok.all { it in 'A'..'Z' } && (tok !in ENGLISH || tok == n)) normCode(tok)?.let { return it }
            if (tok.length == 3 && tok !in TECH && (tok !in ENGLISH || tok == n) && tok.all { it in 'A'..'Z' }) iso3[tok]?.let { return it }
            Regex("""^([A-Za-z]{2})\d+$""").find(tok)?.let { m -> normCode(m.groupValues[1])?.let { return it } }
            Regex("""^\d+([A-Za-z]{2})$""").find(tok)?.let { m -> normCode(m.groupValues[1])?.let { return it } }
        }
        // 4) server city
        return phraseIn(padded, cities)
    }

    // ---- persistent per-host cache (value only; the key is a hash, never the hostname) ----

    data class Cached(val code: String?, val fresh: Boolean)

    fun cacheKey(host: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(host.trim().lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

    /** "DE3": written since answers last a day. One without the 3 was kept for 30 days: it is shown, but asked again with the next ping.
     *  An old "US" is not even shown, it can be Cloudflare's. */
    fun encodeCache(code: String?, now: Long): String = (if (code == CDN) CDN else normCode(code)?.let { it + "3" } ?: "-") + "@" + now

    /** Counts up with every new answer, so that the notification reads its flag again. */
    @Volatile var version = 0

    /** Null = nothing cached. A fresh miss (code null) means "asked recently, still unknown". */
    fun parseCache(raw: String?, now: Long): Cached? {
        val at = raw?.lastIndexOf('@') ?: return null
        if (at <= 0) return null
        val ts = raw.substring(at + 1).toLongOrNull() ?: return null
        val word = raw.substring(0, at)
        if (word == "US") return null
        val code = if (word == CDN) CDN else if (word == "US2") "US" else normCode(word.removeSuffix("3"))
        val ttl = if (code != null) OK_TTL else MISS_TTL
        return Cached(code, now - ts in 0..ttl && (code == null || code == CDN || word.endsWith("3")))
    }

    // ---- IP lookup (blocking: call off the UI thread) ----

    private val CLOUDFLARE = listOf("173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22", "141.101.64.0/18", "108.162.192.0/18", "190.93.240.0/20", "188.114.96.0/20",
        "197.234.240.0/22", "198.41.128.0/17", "162.158.0.0/15", "104.16.0.0/13", "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22",
        "2400:cb00::/32", "2606:4700::/32", "2803:f800::/32", "2405:b500::/32", "2405:8100::/32", "2a06:98c0::/29", "2c0f:f248::/32")
        .map { InetAddress.getByName(it.substringBefore('/')).address to it.substringAfter('/').toInt() }
    /** An address of Cloudflare's network (cloudflare.com/ips). It is registered in the USA wherever the server is. Pure, tested. */
    fun isCloudflare(ip: String): Boolean {
        val h = ip.trim().trim('[', ']'); if (!Core.isIp(h)) return false
        val a = try { InetAddress.getByName(h).address } catch (e: Exception) { return false }
        return CLOUDFLARE.any { (net, bits) -> net.size == a.size && (0 until bits).all { i -> (net[i / 8].toInt() xor a[i / 8].toInt()) and (0x80 shr (i % 8)) == 0 } }
    }

    /** Only globally routable addresses are ever sent to the geo service. */
    fun isPublicIp(ip: String): Boolean {
        val a = try { InetAddress.getByName(ip.trim()) } catch (e: Exception) { return false }
        // getByName on a non-literal would resolve DNS; require the literal to round-trip as an IP.
        if (!ip.trim().matches(Regex("""[0-9.]+""")) && !ip.contains(':')) return false
        if (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isMulticastAddress || a.isAnyLocalAddress) return false
        val b = a.address
        if (b.size == 4) {
            val o = b.map { it.toInt() and 0xFF }
            if (o[0] == 0 || o[0] >= 240) return false                       // "this host" / reserved
            if (o[0] == 100 && o[1] in 64..127) return false                  // CGNAT shared space
            if (o[0] == 192 && o[1] == 0 && o[2] == 0) return false           // IETF special registry
            if (o[0] == 198 && o[1] in 18..19) return false                   // benchmarking
            if (o[0] == 192 && o[1] == 88 && o[2] == 99) return false         // 6to4 relay (deprecated)
        } else if (b.size == 16) {
            val first = b[0].toInt() and 0xFF
            if (first and 0xFE == 0xFC) return false                          // unique-local fc00::/7
            if (b.all { it.toInt() == 0 }) return false                       // ::
            // Documentation / benchmarking prefixes are not real servers.
            if (first == 0x20 && (b[1].toInt() and 0xFF) == 0x01 && (b[2].toInt() and 0xFF) == 0x0D && (b[3].toInt() and 0xF0) == 0xB8) return false
        } else return false
        return true
    }

    /**
     * Country of a server host, or null on any failure (silent: the row keeps the globe).
     * Resolves the host like ping does, then asks ipwho.is about the IP only.
     */
    fun lookupCode(host: String): String? {
        val h = host.trim().trim('[', ']')
        if (h.isEmpty()) return null
        return try {
            val ip = resolve(h) ?: return null
            if (isCloudflare(ip)) return CDN
            if (!isPublicIp(ip)) return null
            // Through the tunnel while connected (Net), like the app's other requests.
            val body = Net.fetch("https://ipwho.is/" + ip + "?fields=success,country_code", "ReXVPN") { c ->
                c.connectTimeout = 5000; c.readTimeout = 5000
                if (c.responseCode != 200) return@fetch ""
                c.inputStream.use { Net.readCapped(it, 65536) }
            }
            if (!body.contains("\"success\":true") && !body.contains("\"success\": true")) return null
            normCode(Regex(""""country_code"\s*:\s*"([A-Za-z]{2})"""").find(body)?.groupValues?.get(1))
        } catch (e: Exception) { null }
    }

    /** The country where the running VPN comes out, asked through it. Null = not known, or that end is Cloudflare too. */
    fun exitCode(): String? = try {
        val body = Net.fetch("https://ipwho.is/?fields=success,ip,country_code", "ReXVPN", tries = 1, vpnOnly = true) { c ->
            c.connectTimeout = 6000; c.readTimeout = 6000
            if (c.responseCode != 200) "" else c.inputStream.use { Net.readCapped(it, 65536) }
        }
        val o = org.json.JSONObject(body)
        if (!o.optBoolean("success") || isCloudflare(o.optString("ip"))) null else normCode(o.optString("country_code"))
    } catch (e: Exception) { null }

    /** Server name to IP. VPN off: the phone's DNS. VPN on: DNS-over-HTTPS through the tunnel
     *  (the app itself is outside its own VPN, so a normal lookup would leave it). */
    internal fun resolve(h: String): String? {
        if (Core.isIp(h)) return h
        if (Core.state == Core.OFF) return InetAddress.getByName(h).hostAddress
        val body = Net.fetch("https://cloudflare-dns.com/dns-query?name=" + java.net.URLEncoder.encode(h, "UTF-8") + "&type=A", "ReXVPN") { c ->
            c.setRequestProperty("Accept", "application/dns-json")
            c.connectTimeout = 5000; c.readTimeout = 5000
            if (c.responseCode != 200) return@fetch ""
            c.inputStream.use { Net.readCapped(it, 65536) }
        }
        return Regex(""""type"\s*:\s*1\s*,[^}]*"data"\s*:\s*"([0-9.]+)"""").find(body)?.groupValues?.get(1)
    }
}
