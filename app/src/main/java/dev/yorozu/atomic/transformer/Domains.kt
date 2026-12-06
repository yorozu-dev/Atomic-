package dev.yorozu.atomic.transformer

import android.net.Uri

/** Utilidades de dominio y bloqueo de anuncios/rastreadores. */
object Domains {
    private val twoLevelTlds = setOf(
        "co.uk", "org.uk", "ac.uk", "com.br", "com.mx", "com.ar", "com.co", "com.pe", "com.ve",
        "com.au", "co.jp", "co.kr", "com.tr", "com.cn", "com.tw", "co.id", "com.vn", "co.in", "com.es"
    )

    fun host(url: String): String = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")

    /** Aproximación a eTLD+1: "cdn.mangasite.com" -> "mangasite.com". */
    fun site(hostOrUrl: String): String {
        val h = if ("://" in hostOrUrl) host(hostOrUrl) else hostOrUrl.lowercase()
        val parts = h.removePrefix("www.").split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return parts.joinToString(".")
        val lastTwo = parts.takeLast(2).joinToString(".")
        return if (lastTwo in twoLevelTlds) parts.takeLast(3).joinToString(".") else lastTwo
    }

    fun sameSite(url: String, siteHost: String): Boolean =
        siteHost.isNotEmpty() && site(url) == site(siteHost)

    private val adDomains = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
        "googletagmanager.com", "googletagservices.com", "adservice.google.com", "pagead2.googlesyndication.com",
        "amazon-adsystem.com", "adnxs.com", "criteo.com", "criteo.net", "taboola.com", "outbrain.com",
        "mgid.com", "popads.net", "popcash.net", "propellerads.com", "propellerclick.com", "onclickads.net",
        "onclkds.com", "exoclick.com", "exosrv.com", "juicyads.com", "adsterra.com", "adsterratech.com",
        "hilltopads.net", "a-ads.com", "adcash.com", "clickadu.com", "trafficjunky.net", "trafficstars.com",
        "realsrv.com", "pubmatic.com", "rubiconproject.com", "openx.net", "smartadserver.com", "yieldmo.com",
        "media.net", "bidswitch.net", "casalemedia.com", "33across.com", "sharethrough.com", "zedo.com",
        "adform.net", "adroll.com", "quantserve.com", "scorecardresearch.com", "hotjar.com", "clarity.ms",
        "mc.yandex.ru", "yandex.ru", "histats.com", "statcounter.com", "cloudflareinsights.com",
        "facebook.net", "connect.facebook.net", "analytics.tiktok.com", "ads-twitter.com", "disqusads.com",
        "highperformanceformat.com", "profitablegatecpm.com", "displayvertising.com", "dolohen.com",
        "acint.net", "cdn4ads.com", "ad-maven.com", "admaven.com", "monetag.com", "galaksion.com",
        "pushwhy.com", "richpush.co", "evadav.com", "notix.io", "push.express", "adskeeper.com"
    )
    private val adPathHints = listOf(
        "/ads/", "/ad/", "/adserver", "/pagead/", "/advert", "popunder", "/pop.js", "/banner", "prebid",
        "/track", "/pixel", "/beacon", "/analytics", "/collect?", "/gtag/", "/gtm.js"
    )

    /** Dominios aprendidos en la sesión (los que intentaron redirigir). */
    val learned = mutableSetOf<String>()

    fun isAd(url: String): Boolean {
        val h = host(url)
        if (h.isEmpty()) return false
        val s = site(h)
        if (s in learned) return true
        if (adDomains.any { h == it || h.endsWith(".$it") }) return true
        val u = url.lowercase()
        return adPathHints.any { it in u }
    }
}
