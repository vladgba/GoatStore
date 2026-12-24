package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.*
import java.net.URI

class OpenAPK : AppSource() {
    override val name = "OpenAPK"
    override val id = "OpenAPK"
    override var hosts: List<String> = listOf("openapk.net")
    override val showReleaseDateAsVersionToggle = true
    override val canSearch = true

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String =
        regexMatches(url, hosts, "(www\\.)?", "/+[^/]+/+[^/]+", name)

    override fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? =
        runCatching { URI(standardUrl).path.split('/').last { it.isNotEmpty() } }.getOrNull()

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean) =
        mapOf("User-Agent" to "curl/8.0.1", "Accept" to "*/*", "Connection" to "keep-alive")

    private val opts = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)

    private fun apkUrls(html: String, standardUrl: String): List<Pair<String, String>> {
        val href = Regex("""<a\b[^>]*?href\s*=\s*["']([^"']*/apk/download[^"']*)["']""", opts).find(html)?.groupValues?.get(1) ?: throw NoApkError()
        val abs = if (href.startsWith("/")) "https://${hosts[0]}$href" else href
        val version = Regex("""<span[^>]*class\s*=\s*["'][^"']*\btext-primary\b[^"']*["'][^>]*>(.*?)</span>""", opts).find(html)?.groupValues?.get(1)?.let { stripTags(it) }
        val appId = tryInferringAppId(standardUrl, emptyMap())
        return listOf((if (appId != null && !version.isNullOrEmpty()) "$appId-$version.apk" else "app.apk") to abs)
    }

    override fun assetUrlPrefetchModifier(assetUrl: String, standardUrl: String, settings: Map<String, Any?>): String {
        val fresh = apkUrls(getText(standardUrl, settings), standardUrl)
        return fresh.firstOrNull { it.second.contains("/apk/download") }?.second ?: throw NoApkError()
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val appId = tryInferringAppId(standardUrl, settings) ?: throw NoVersionError()
        val html = getText(standardUrl, settings)
        var version = Regex("""<span[^>]*class\s*=\s*["'][^"']*\btext-primary\b[^"']*["'][^>]*>(.*?)</span>""", opts).find(html)?.groupValues?.get(1)?.let { stripTags(it) }
        val spec = Regex("""<section[^>]*class\s*=\s*["'][^"']*\bspecifications\b[^"']*["'][^>]*>(.*?)</section>""", opts).find(html)?.groupValues?.get(1).orEmpty()
        if (version.isNullOrEmpty()) {
            version = Regex("""<a\b[^>]*href\s*=\s*["'][^"']*/app/[^"']*["'][^>]*>(.*?)</a>""", opts).find(spec)?.groupValues?.get(1)?.let { stripTags(it) }
        }
        if (version.isNullOrEmpty()) throw NoVersionError()
        var appName = Regex("""<h1[^>]*class\s*=\s*["'][^"']*is-marginless[^"']*["'][^>]*>\s*<a[^>]*>(.*?)</a>""", opts).find(html)?.groupValues?.get(1)?.let { stripTags(it) }
        if (appName.isNullOrEmpty()) appName = Regex("""<h1[^>]*>(.*?)</h1>""", opts).find(html)?.groupValues?.get(1)?.let { stripTags(it) }
        if (appName.isNullOrEmpty()) appName = appId
        var author = Regex("""<span[^>]*class\s*=\s*["'][^"']*\btext-grey\b[^"']*["'][^>]*>(.*?)</span>""", opts).find(spec)?.groupValues?.get(1)?.let { stripTags(it) }
        if (author.isNullOrEmpty()) {
            author = Regex("""<b>\s*developer\s*</b>.*?<span[^>]*>(.*?)</span>""", opts).find(spec)?.groupValues?.get(1)?.let { stripTags(it) }
        }
        if (author.isNullOrEmpty()) author = appName
        val dt = Regex("""<time[^>]*datetime\s*=\s*["']([^"']+)["']""", opts).find(spec)?.groupValues?.get(1)
        val date = parseIsoDate(dt) ?: parseIsoDate(dt?.substringBefore('.'))
        return APKDetails(version, apkUrls(html, standardUrl), AppNames(author, appName), releaseDate = date)
    }

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val html = getText("https://${hosts[0]}/search/?q=${query.urlEncode()}", emptyMap())
        val out = linkedMapOf<String, List<String>>()
        for ((href, text) in extractLinks(html, "https://${hosts[0]}/")) {
            if (!href.startsWith("https://${hosts[0]}/")) continue
            val path = URI(href).path
            if (path.split('/').count { it.isNotEmpty() } != 2) continue
            if (text.isNotEmpty() && !out.containsKey(href)) out[href] = listOf(text, "")
        }
        return out
    }
}
