package com.rex.vpn

/** Words in five languages: English, Persian, Russian, Chinese, Arabic. The phone's language (or the one chosen for this app) decides; every other one gets English. */
object Words {
    private val lang: String get() = java.util.Locale.getDefault().language
    internal fun pick(l: String, en: String, fa: String, ru: String, zh: String, ar: String) = when (l) { "fa" -> fa; "ru" -> ru; "zh" -> zh; "ar" -> ar; else -> en }

    fun useNew(l: String = lang) = pick(l, "Use new list", "استفاده از فهرست جدید", "Взять новый список", "使用新列表", "استخدام القائمة الجديدة")
    fun keepOld(l: String = lang) = pick(l, "Keep old", "نگه داشتن قبلی", "Оставить старый", "保留旧列表", "الإبقاء على القديمة")
    fun fewer(got: Int, had: Int, l: String = lang) = pick(l,
        "The panel now sends $got config${if (got == 1) "" else "s"}, you had $had. Use the new list?",
        "پنل اکنون $got کانفیگ می\u200cفرستد، شما $had کانفیگ داشتید. از فهرست جدید استفاده شود؟",
        "Панель теперь отправляет конфигов: $got, у вас было: $had. Взять новый список?",
        "面板现在发送 $got 个配置，您之前有 $had 个。要使用新列表吗？",
        "عدد الإعدادات التي ترسلها اللوحة الآن: $got، وكان لديك: $had. هل تريد استخدام القائمة الجديدة؟")
    fun panelProxy(l: String = lang) = pick(l,
        "For the ReXUI panel's own proxy, port 3128. OpenVPN must be on in the panel. The config must use port 443 with TLS.",
        "برای پروکسی خود پنل ReXUI، پورت 3128. OpenVPN باید در پنل روشن باشد. کانفیگ باید از پورت 443 با TLS استفاده کند.",
        "Для собственного прокси панели ReXUI, порт 3128. В панели должен быть включён OpenVPN. Конфиг должен использовать порт 443 с TLS.",
        "用于 ReXUI 面板自带的代理，端口 3128。面板中必须开启 OpenVPN。配置必须使用 443 端口和 TLS。",
        "لبروكسي لوحة ReXUI نفسها، المنفذ 3128. يجب أن يكون OpenVPN مفعّلاً في اللوحة. يجب أن يستخدم الإعداد المنفذ 443 مع TLS.")
}
