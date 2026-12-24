package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.*
import java.net.URI

class XdaDevelopers : AppSource() {
    override val name = "XDA Developers"
    override val id = "XdaDevelopers"
    override var hosts: List<String> = listOf("xda-developers.com", "forum.xda-developers.com")

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        val m = Regex("""^https?://(forum\.)?xda-developers\.com/t/[a-zA-Z0-9\-]+\.\d+/?""", RegexOption.IGNORE_CASE).find(url)
            ?: throw InvalidUrlError(name)
        return m.value.removeSuffix("/")
    }

    override fun changeLogPageFromStandardUrl(standardUrl: String) = standardUrl

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val html = getText(standardUrl, settings)
        val seg = URI(standardUrl).path.split('/').filter { it.isNotEmpty() }
        var thread = if (seg.size > 1) seg[1] else "Unknown"
        if (thread.contains('.')) thread = thread.substring(0, thread.lastIndexOf('.'))
        val names = AppNames("XdaDevelopers", thread)
        val re = Regex("""<a\b[^>]*?href\s*=\s*["']([^"']*attachments/[^"']*)["'][^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (m in re.findAll(html)) {
            val text = stripTags(m.groupValues[2]).lowercase()
            if (!text.endsWith(".apk")) continue
            var href = decodeHtmlEntities(m.groupValues[1])
            if (href.startsWith("/")) href = "https://forum.xda-developers.com$href"
            val version = Regex("v?(\\d+\\.\\d+(\\.\\d+)?)", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1) ?: text.replace(".apk", "")
            return APKDetails(version, apkUrlsFromUrls(listOf(href)), names)
        }
        throw NoApkError()
    }
}
