package com.rex.vpn

/**
 * Words in five languages: English, Arabic, Persian, Russian, Chinese. The phone's language decides, or the one chosen in Settings; every other one gets English.
 * The code is written in English. [tr] is asked where a text goes to the screen ([Tx], [Dlg], toast, input, notification) and looks it up in res/raw/words.txt;
 * a text that is not there (names, addresses, logs) stays as it is.
 */
object Words {
    /** What can be chosen: "" = like the phone. */
    val CHOICES = listOf("" to "Same as the phone", "en" to "English", "ar" to "العربية", "fa" to "فارسی", "ru" to "Русский", "zh" to "中文")
    @Volatile private var chosen = ""
    @Volatile private var app: android.content.Context? = null
    val lang: String get() = chosen.ifEmpty { java.util.Locale.getDefault().language }
    /** Called by every screen and service before its first text. */
    fun use(c: android.content.Context) { app = c.applicationContext; chosen = Store.str(c, "lang", "") }

    /** One language: whole texts, and texts with something put in. Pure, unit-tested. */
    class Table(lines: Sequence<String>, lang: String) {
        private class Form(val rx: Regex, val to: String, val size: Int)
        private val whole = HashMap<String, String>(); private val forms = ArrayList<Form>()
        private val known = object : LinkedHashMap<String, String>(256, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>?) = size > 400 }
        private val rtl = rtl(lang)
        init {
            val k = listOf("ar", "fa", "ru", "zh").indexOf(lang) + 1
            for (l in lines) {
                if (l.startsWith("#") || l.isBlank()) continue
                val c = l.split('¦'); if (c.size != 5) continue
                if (!c[0].contains("{0")) { whole[c[0]] = c[k]; continue }
                val rx = StringBuilder(); var at = 0
                for (m in Regex("""\{(\d)(#?)\}""").findAll(c[0])) { rx.append(Regex.escape(c[0].substring(at, m.range.first))).append(if (m.groupValues[2] == "#") "([\\d.,]+)" else "(.+?)"); at = m.range.last + 1 }
                forms.add(Form(Regex(rx.append(Regex.escape(c[0].substring(at))).toString()), c[k], c[0].length))
            }
            forms.sortByDescending { it.size }   // the most exact one first
        }
        fun tr(s: String): String { if (s.length > 1500 || s.none { it.isLetter() }) return s
            return synchronized(known) { known[s] } ?: (look(s, true)?.let { mark(it) } ?: s).also { synchronized(known) { known[s] = it } } }
        /** null = not known. */
        private fun look(s: String, parts: Boolean): String? {
            whole[s]?.let { return it }
            if ('\n' in s) { var any = false; val l = s.split('\n').map { x -> look(x, true)?.also { any = true }?.let { mark(it) } ?: x }; return if (any) l.joinToString("\n") else null }
            // for screen readers: "Panel proxy, on"
            for (e in listOf(", on", ", off")) if (s.endsWith(e)) look(s.removeSuffix(e), false)?.let { return it + ", " + (whole[if (e == ", on") "On" else "Off"] ?: "") }
            // a sign or a space in front or behind stays where it is
            val a = s.indexOfFirst { it.isLetterOrDigit() || it == '(' || it == '{' }; val b = s.trimEnd().length
            if (a > 0 || b < s.length) look(s.substring(a.coerceAtLeast(0), b), true)?.let { return s.substring(0, a.coerceAtLeast(0)) + it + s.substring(b) }
            if (parts && " · " in s) { var any = false; val l = s.split(" · ").map { x -> look(x, false)?.also { any = true } ?: x }; if (any && forms.none { " · " in it.to && it.rx.matches(s) }) return l.joinToString(" · ") }
            for (f in forms) { val m = f.rx.matchEntire(s) ?: continue
                return Regex("""\{(\d)\}""").replace(f.to) { x -> val v = m.groupValues[x.groupValues[1].toInt() + 1]; whole[v] ?: v.split("; ").map { p -> look(p, false) }.takeIf { p -> p.any { it != null } }?.let { p -> v.split("; ").mapIndexed { i, o -> p[i] ?: o }.joinToString("; ") } ?: if (rtl && v.any { it < '\u0590' && it.isLetterOrDigit() }) "\u2066$v\u2069" else v } }
            return null
        }
        /** The first letter would decide the reading direction: an unseen mark says "from right to left" when an Arabic line starts with an English word. */
        private fun mark(s: String): String { if (!rtl || '\n' in s) return s
            val first = s.firstOrNull { it.isLetter() } ?: return s
            return if (first < '\u0590' && s.any { it in '\u0590'..'\u08ff' }) "\u200F" + s else s }
    }
    @Volatile private var table: Pair<String, Table>? = null
    fun tr(s: String): String {
        val l = lang; if (l != "ar" && l != "fa" && l != "ru" && l != "zh") return s
        val c = app ?: return s
        val t = table?.takeIf { it.first == l }?.second ?: synchronized(this) { table?.takeIf { it.first == l }?.second ?: try {
            c.resources.openRawResource(R.raw.words).bufferedReader().use { Table(it.lineSequence(), l) }.also { table = l to it } } catch (e: Throwable) { return s } }
        return t.tr(s)
    }
    /** Styled text and other kinds stay as they are. */
    fun tr(s: CharSequence?): CharSequence? = if (s is String) tr(s) else s
    /** Persian and Arabic are read from right to left, also a line that starts with an English word. */
    fun rtl(l: String = lang) = l == "fa" || l == "ar"
    internal fun pick(l: String, en: String, fa: String, ru: String, zh: String, ar: String) = when (l) { "fa" -> fa; "ru" -> ru; "zh" -> zh; "ar" -> ar; else -> en }

    /** A line of the payload guide in the phone's language, by its English text. */
    fun t(en: String, l: String = lang): String = GUIDE[en]!!.let { pick(l, en, it[0], it[1], it[2], it[3]) }

    fun panelProxy(l: String = lang) = pick(l,
        "For the ReXUI panel's own proxy, port 3128. OpenVPN must be on in the panel. The config must use port 443 with TLS.",
        "برای پروکسی خود پنل ReXUI، پورت 3128. OpenVPN باید در پنل روشن باشد. کانفیگ باید از پورت 443 با TLS استفاده کند.",
        "Для собственного прокси панели ReXUI, порт 3128. В панели должен быть включён OpenVPN. Конфиг должен использовать порт 443 с TLS.",
        "用于 ReXUI 面板自带的代理，端口 3128。面板中必须开启 OpenVPN。配置必须使用 443 端口和 TLS。",
        "لبروكسي لوحة ReXUI نفسها، المنفذ 3128. يجب أن يكون OpenVPN مفعّلاً في اللوحة. يجب أن يستخدم الإعداد المنفذ 443 مع TLS.")

    /** The payload guide: English to Persian, Russian, Chinese, Arabic. The same words as in the panel. */
    internal val GUIDE: Map<String, List<String>> = mapOf(
        "How to set up payloads" to listOf("راه‌اندازی پیلود", "Как настроить payload", "如何设置载荷", "كيفية إعداد البايلود"),
        "A payload is a short text that the app sends first, so that the network takes the connection for a normal website. Use it only where a direct connection does not work, because it makes everything a little slower." to listOf("پیلود متن کوتاهی است که برنامه اول می‌فرستد تا شبکه اتصال را یک سایت معمولی بداند. فقط جایی از آن استفاده کنید که اتصال مستقیم کار نمی‌کند، چون همه چیز را کمی کندتر می‌کند.", "Payload это короткий текст, который приложение отправляет первым, чтобы сеть приняла соединение за обычный сайт. Используйте его только там, где прямое соединение не работает: с ним всё немного медленнее.", "载荷是应用最先发送的一小段文字，让网络把连接当作普通网站。只在直接连接不可用时使用，因为它会让速度稍微变慢。", "البايلود نص قصير يرسله التطبيق أولاً حتى تظن الشبكة أن الاتصال موقع عادي. استخدمه فقط حيث لا يعمل الاتصال المباشر، لأنه يجعل كل شيء أبطأ قليلاً."),
        "Before you start" to listOf("پیش از شروع", "Перед началом", "开始之前", "قبل أن تبدأ"),
        "Turn on 443 mode in Settings → Network ports." to listOf("حالت 443 را در تنظیمات ← پورت‌های شبکه روشن کنید.", "Включите режим 443 в разделе Настройки → Сетевые порты.", "在 设置 → 网络端口 中开启 443 模式。", "شغّل وضع 443 من الإعدادات ← منافذ الشبكة."),
        "First make the config work without a payload. Then add the payload." to listOf("اول کانفیگ را بدون پیلود وصل کنید. بعد پیلود را اضافه کنید.", "Сначала добейтесь, чтобы конфиг работал без payload. Потом добавьте payload.", "先让配置在没有载荷时能用，然后再加载荷。", "اجعل الإعداد يعمل أولاً بدون بايلود، ثم أضف البايلود."),
        "The path" to listOf("مسیر", "Путь", "路径", "المسار"),
        "The path tells the server what comes after the payload. With the wrong path it does not connect." to listOf("مسیر به سرور می‌گوید بعد از پیلود چه چیزی می‌آید. با مسیر اشتباه وصل نمی‌شود.", "Путь говорит серверу, что идёт после payload. С неверным путём соединения не будет.", "路径告诉服务器载荷之后是什么。路径错误就无法连接。", "المسار يخبر الخادم بما يأتي بعد البايلود. مع مسار خاطئ لن يتم الاتصال."),
        "Copy a payload" to listOf("کپی پیلود", "Скопируйте payload", "复制载荷", "انسخ بايلود"),
        "Start with Simple. When the network does not let it through, try the next one." to listOf("با Simple شروع کنید. اگر شبکه آن را رد نکرد، بعدی را امتحان کنید.", "Начните с Simple. Если сеть его не пропускает, попробуйте следующий.", "先用 Simple。如果网络不放行，再试下一个。", "ابدأ بـ Simple. إذا لم تسمح به الشبكة، جرّب التالي."),
        "Without the CDN" to listOf("بدون CDN", "Без CDN", "不用 CDN", "بدون CDN"),
        "With the CDN" to listOf("با CDN", "С CDN", "使用 CDN", "مع CDN"),
        "With an HTTP proxy" to listOf("با پروکسی HTTP", "С HTTP-прокси", "使用 HTTP 代理", "مع بروكسي HTTP"),
        "Address" to listOf("آدرس", "Адрес", "地址", "العنوان"),
        "Your server, port 443 or 80" to listOf("سرور شما، پورت 443 یا 80", "Ваш сервер, порт 443 или 80", "你的服务器，端口 443 或 80", "خادمك، المنفذ 443 أو 80"),
        "V2Ray: leave TLS and SNI as in the link. SSH: no TLS on port 80, with or without TLS on port 443." to listOf("V2Ray: TLS و SNI را مثل لینک نگه دارید. SSH: روی پورت 80 بدون TLS، روی پورت 443 با TLS یا بدون آن.", "V2Ray: TLS и SNI оставьте как в ссылке. SSH: на порту 80 без TLS, на порту 443 с TLS или без него.", "V2Ray：TLS 和 SNI 保持与链接一致。SSH：80 端口不用 TLS，443 端口用不用都可以。", "V2Ray: اترك TLS و SNI كما في الرابط. SSH: بدون TLS على المنفذ 80، ومع TLS أو بدونه على المنفذ 443."),
        "Your CDN domain, port 80" to listOf("دامنه CDN شما، پورت 80", "Ваш домен CDN, порт 80", "你的 CDN 域名，端口 80", "نطاق CDN الخاص بك، المنفذ 80"),
        "V2Ray: TLS stays on, and the SNI is the domain of your server, not the CDN domain. SSH and OpenVPN: no TLS." to listOf("V2Ray: TLS روشن می‌ماند و SNI دامنه سرور شماست، نه دامنه CDN. SSH و OpenVPN: بدون TLS.", "V2Ray: TLS остаётся включённым, а SNI это домен вашего сервера, а не домен CDN. SSH и OpenVPN: без TLS.", "V2Ray：TLS 保持开启，SNI 是你服务器的域名，不是 CDN 域名。SSH 和 OpenVPN：不用 TLS。", "V2Ray: يبقى TLS مفعّلاً، و SNI هو نطاق خادمك وليس نطاق CDN. ‏SSH و OpenVPN: بدون TLS."),
        "SSH and OpenVPN also work on port 443 with TLS. There the SNI is the CDN domain." to listOf("SSH و OpenVPN روی پورت 443 با TLS هم کار می‌کنند. آنجا SNI دامنه CDN است.", "SSH и OpenVPN работают и на порту 443 с TLS. Там SNI это домен CDN.", "SSH 和 OpenVPN 也可以用 443 端口加 TLS，此时 SNI 是 CDN 域名。", "يعمل SSH و OpenVPN أيضاً على المنفذ 443 مع TLS. هناك يكون SNI هو نطاق CDN."),
        "In Cloudflare: Always Use HTTPS off, WebSockets on, SSL/TLS mode Full." to listOf("در Cloudflare: گزینه Always Use HTTPS خاموش، WebSockets روشن، حالت SSL/TLS روی Full.", "В Cloudflare: Always Use HTTPS выключено, WebSockets включено, режим SSL/TLS Full.", "在 Cloudflare 中：关闭 Always Use HTTPS，开启 WebSockets，SSL/TLS 模式选 Full。", "في Cloudflare: ‏Always Use HTTPS مغلق، و WebSockets مفعّل، ووضع SSL/TLS هو Full."),
        "V2Ray through the CDN on port 443 needs no payload. Use the CDN link of the user." to listOf("V2Ray از راه CDN روی پورت 443 پیلود نمی‌خواهد. از لینک CDN کاربر استفاده کنید.", "V2Ray через CDN на порту 443 не требует payload. Используйте CDN-ссылку пользователя.", "V2Ray 走 CDN 的 443 端口不需要载荷，直接用用户的 CDN 链接。", "لا يحتاج V2Ray عبر CDN على المنفذ 443 إلى بايلود. استخدم رابط CDN الخاص بالمستخدم."),
        "Your server, port 443, with TLS" to listOf("سرور شما، پورت 443، با TLS", "Ваш сервер, порт 443, с TLS", "你的服务器，端口 443，使用 TLS", "خادمك، المنفذ 443، مع TLS"),
        "Write the address and port of the proxy into the proxy fields of the app. These two payloads have no path." to listOf("آدرس و پورت پروکسی را در بخش پروکسی برنامه بنویسید. این دو پیلود مسیر ندارند.", "Впишите адрес и порт прокси в поля прокси в приложении. У этих двух payload нет пути.", "把代理的地址和端口填入应用的代理栏。这两个载荷没有路径。", "اكتب عنوان البروكسي ومنفذه في خانات البروكسي في التطبيق. هذان البايلودان بلا مسار."),
        "Proxy of your network or company" to listOf("پروکسی شبکه یا شرکت شما", "Прокси вашей сети или компании", "你的网络或公司的代理", "بروكسي شبكتك أو شركتك"),
        "Proxy of this server" to listOf("پروکسی همین سرور", "Прокси этого сервера", "本服务器的代理", "بروكسي هذا الخادم"),
        "The proxy of this server runs together with OpenVPN. The panel can not see the real address of a V2Ray user who comes through it, so his device limit and IP bans do not work there." to listOf("پروکسی این سرور همراه OpenVPN کار می‌کند. پنل آدرس واقعی کاربر V2Ray را که از آن می‌آید نمی‌بیند، پس محدودیت دستگاه و مسدودی IP او آنجا کار نمی‌کند.", "Прокси этого сервера работает вместе с OpenVPN. Панель не видит настоящий адрес пользователя V2Ray, который идёт через него, поэтому его лимит устройств и блокировка IP там не действуют.", "本服务器的代理随 OpenVPN 一起运行。面板看不到经由它的 V2Ray 用户的真实地址，所以他的设备限制和 IP 封禁在那里不起作用。", "يعمل بروكسي هذا الخادم مع OpenVPN. لا ترى اللوحة العنوان الحقيقي لمستخدم V2Ray القادم عبره، لذلك لا يعمل حد الأجهزة وحظر IP معه هناك."),
        "Words in a payload" to listOf("کلمه‌های داخل پیلود", "Слова в payload", "载荷中的标记", "الكلمات داخل البايلود"),
        "The address in the config" to listOf("آدرس داخل کانفیگ", "Адрес из конфига", "配置中的地址", "العنوان الموجود في الإعداد"),
        "The address with the port" to listOf("آدرس همراه با پورت", "Адрес вместе с портом", "地址加端口", "العنوان مع المنفذ"),
        "A new line. A payload ends with two of them." to listOf("خط جدید. پیلود با دو تا از آن تمام می‌شود.", "Новая строка. Payload заканчивается двумя такими.", "换行。载荷以两个换行结尾。", "سطر جديد. ينتهي البايلود باثنين منه."),
        "The name of a browser" to listOf("نام یک مرورگر", "Имя браузера", "浏览器名称", "اسم متصفح"),
        "The rest is sent a moment later" to listOf("بقیه یک لحظه بعد فرستاده می‌شود", "Остальное отправляется чуть позже", "其余部分稍后发送", "يُرسل الباقي بعد لحظة"),
        "When it does not connect" to listOf("وقتی وصل نمی‌شود", "Если не подключается", "无法连接时", "عندما لا يتم الاتصال"),
        "101 comes, then it stops" to listOf("101 می‌آید، بعد قطع می‌شود", "Приходит 101, потом обрыв", "收到 101 后中断", "يصل 101 ثم يتوقف"),
        "The path is wrong, or 443 mode is off." to listOf("مسیر اشتباه است یا حالت 443 خاموش است.", "Неверный путь, или режим 443 выключен.", "路径错误，或 443 模式未开启。", "المسار خاطئ، أو وضع 443 مغلق."),
        "Turn off Always Use HTTPS in Cloudflare." to listOf("گزینه Always Use HTTPS را در Cloudflare خاموش کنید.", "Выключите Always Use HTTPS в Cloudflare.", "在 Cloudflare 中关闭 Always Use HTTPS。", "أغلق Always Use HTTPS في Cloudflare."),
        "The payload is not complete. Copy it again." to listOf("پیلود کامل نیست. دوباره کپی کنید.", "Payload неполный. Скопируйте его ещё раз.", "载荷不完整，请重新复制。", "البايلود غير مكتمل. انسخه مرة أخرى."),
        "The proxy does not allow this address. For the proxy of this server the payload must say 127.0.0.1:443." to listOf("پروکسی این آدرس را اجازه نمی‌دهد. برای پروکسی این سرور باید در پیلود 127.0.0.1:443 باشد.", "Прокси не разрешает этот адрес. Для прокси этого сервера в payload должно быть 127.0.0.1:443.", "代理不允许此地址。使用本服务器的代理时，载荷中必须写 127.0.0.1:443。", "البروكسي لا يسمح بهذا العنوان. مع بروكسي هذا الخادم يجب أن يحتوي البايلود على 127.0.0.1:443."),
        "The proxy wants a username and password." to listOf("پروکسی نام کاربری و رمز می‌خواهد.", "Прокси требует имя пользователя и пароль.", "代理需要用户名和密码。", "البروكسي يطلب اسم مستخدم وكلمة مرور."),
        "Certificate error" to listOf("خطای گواهی", "Ошибка сертификата", "证书错误", "خطأ في الشهادة"),
        "The SNI must be the domain of your server." to listOf("SNI باید دامنه سرور شما باشد.", "SNI должен быть доменом вашего сервера.", "SNI 必须是你服务器的域名。", "يجب أن يكون SNI هو نطاق خادمك."),
        "Nothing works" to listOf("هیچ چیز کار نمی‌کند", "Ничего не работает", "全都不行", "لا شيء يعمل"),
        "Try the config without payload and proxy. When that fails too, the payload is not the reason." to listOf("کانفیگ را بدون پیلود و پروکسی امتحان کنید. اگر آن هم وصل نشد، مشکل از پیلود نیست.", "Проверьте конфиг без payload и прокси. Если и так не работает, дело не в payload.", "先不用载荷和代理测试配置。如果也不行，问题就不在载荷。", "جرّب الإعداد بدون بايلود وبروكسي. إذا فشل أيضاً، فالسبب ليس البايلود."),
        "What do you connect with?" to listOf("با چه چیزی وصل می‌شوید؟", "Чем вы подключаетесь?", "你用什么连接？", "بماذا تتصل؟"))
}

fun tr(s: String): String = Words.tr(s)

/** A text on the screen, in the chosen language. */
open class Tx(c: android.content.Context) : android.widget.TextView(c) {
    /** Everything starts at the side of its page: on a page that is turned around numbers and English words too, under their Arabic title; on the main screen Arabic words at the left, beside the others. Payloads and links stay as they are. */
    override fun onRtlPropertiesChanged(d: Int) {
        super.onRtlPropertiesChanged(d)
        if (Words.rtl() && textAlignment == TEXT_ALIGNMENT_GRAVITY && !isTextSelectable && typeface != android.graphics.Typeface.MONOSPACE) when (gravity and android.view.Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK) {
            android.view.Gravity.START -> textAlignment = TEXT_ALIGNMENT_VIEW_START
            android.view.Gravity.END -> textAlignment = TEXT_ALIGNMENT_VIEW_END
        }
    }
    override fun setText(t: CharSequence?, type: BufferType?) = super.setText(Words.tr(t), type)
    override fun setContentDescription(d: CharSequence?) = super.setContentDescription(Words.tr(d))
}

/** A dialog that stays open, with everything typed, until [act] says it is done (true). */
fun androidx.appcompat.app.AlertDialog.Builder.ask(yes: String, no: String = "Cancel", act: () -> Boolean) {
    val d = setPositiveButton(yes, null).setNegativeButton(no, null).create()
    d.setOnShowListener { d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (act()) d.dismiss() } }
    d.show()
}

/** A dialog in the chosen language. */
class Dlg(c: android.content.Context) : androidx.appcompat.app.AlertDialog.Builder(c) {
    override fun create(): androidx.appcompat.app.AlertDialog = super.create().also { it.window?.decorView?.layoutDirection = side() }
    /** A box to type in stands inside the window, with room on every side; alone it would touch the window's edges. */
    override fun setView(v: android.view.View?): androidx.appcompat.app.AlertDialog.Builder = super.setView(if (v !is android.widget.EditText) v else android.widget.FrameLayout(context).also { f ->
        val d = context.resources.displayMetrics.density; f.setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), (4 * d).toInt())
        f.addView(v, android.widget.FrameLayout.LayoutParams(-1, -2)) })
    override fun setTitle(t: CharSequence?) = super.setTitle(Words.tr(t))
    override fun setMessage(t: CharSequence?) = super.setMessage(Words.tr(t))
    override fun setPositiveButton(t: CharSequence?, l: android.content.DialogInterface.OnClickListener?) = super.setPositiveButton(Words.tr(t), l)
    override fun setNegativeButton(t: CharSequence?, l: android.content.DialogInterface.OnClickListener?) = super.setNegativeButton(Words.tr(t), l)
    override fun setNeutralButton(t: CharSequence?, l: android.content.DialogInterface.OnClickListener?) = super.setNeutralButton(Words.tr(t), l)
    override fun setItems(t: Array<out CharSequence>?, l: android.content.DialogInterface.OnClickListener?) = super.setItems(t?.map { Words.tr(it) ?: "" }?.toTypedArray<CharSequence>(), l)
    override fun setSingleChoiceItems(t: Array<out CharSequence>?, at: Int, l: android.content.DialogInterface.OnClickListener?) = super.setSingleChoiceItems(t?.map { Words.tr(it) ?: "" }?.toTypedArray<CharSequence>(), at, l)
}
