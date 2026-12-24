package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.*

class WhatsAppApp : AppSource() {
    override val name = "WhatsApp"
    override val id = "WhatsAppApp"
    override var hosts: List<String> = listOf("whatsapp.com")

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) = "https://${hosts[0]}/android"

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val html = getText("https://www.whatsapp.com/android", settings)
        val apkUrl = Regex("""<a\b[^>]*?href\s*=\s*["']([^"']*\.apk[^"']*)["']""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)?.let { decodeHtmlEntities(it) }
            ?: "https://www.whatsapp.com/android/current/WhatsApp.apk"
        var version = Regex("""<[^>]*(?:class\s*=\s*["'][^"']*\bversion-number\b[^"']*["']|data-version)[^>]*>(.*?)</""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1)?.let { stripTags(it) }.orEmpty()
        if (version.isEmpty()) version = Regex("""(\d+\.\d+\.\d+)""").find(apkUrl)?.groupValues?.get(1).orEmpty()
        if (version.isEmpty()) version = Regex("""_(\d+)_""").find(apkUrl)?.groupValues?.get(1).orEmpty()
        if (version.isEmpty()) throw NoVersionError()
        return APKDetails(version, listOf("WhatsApp-$version.apk" to apkUrl), AppNames("Meta", "WhatsApp"))
    }
}
