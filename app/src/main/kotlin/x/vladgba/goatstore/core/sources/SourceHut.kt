package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

import java.text.SimpleDateFormat
import java.util.Locale

class SourceHut : AppSource() {
    override var hosts = listOf("git.sr.ht")
    override val name = "SourceHut"
    override val id = "SourceHut"
    override val changeLogPageIsStandardUrl = true
    override val showReleaseDateAsVersionToggle = true
    override val appSettingItems: List<FormItem> = listOf(
        FormHeader("Release selection"),
        FormSwitch("fallbackToOlderReleases", "Fall back to older releases", value = true),
    )

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String =
        regexMatches(url, hosts, "(www\\.)?", "/[^/]+/[^/]+", name)

    private fun tag(item: org.jsoup.nodes.Element, t: String): org.jsoup.nodes.Element? = item.selectFirst(t)

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        var url = standardUrl
        if (url.endsWith("/refs")) url = url.substringBeforeLast('/')
        val appName = url.trimEnd('/').substringAfterLast('/')
        val s = TypedSettings(settings)
        val fallback = s.bool("fallbackToOlderReleases")
        val rss = getText("$url/refs/rss.xml", settings)
        val minAge = SourceProvider.effectiveMinAgeDays(settings)
        var list = mutableListOf<APKDetails>()
        var ind = 0
        var skipped = 0
        val items = parseHtml(rss).select("item").take(6)
        for (entry in items) {
            ind++
            val releasePage = tag(entry, "guid")?.html()?.trim().orEmpty()
            if (!releasePage.startsWith("$url/refs")) continue
            if (!fallback && ind > skipped + 1) break
            val version = tag(entry, "title")?.wholeText()?.trim()
            if (version.isNullOrEmpty()) throw NoVersionError()
            val date = tag(entry, "pubDate")?.html()?.let { runCatching { SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).parse(it)?.time }.getOrNull() }
            if (SourceProvider.isReleaseTooYoung(date, minAge)) skipped++
            val res2 = sourceRequest(releasePage, settings)
            var apkUrls = emptyList<Pair<String, String>>()
            if (res2.ok) {
                apkUrls = apkUrlsFromUrls(
                    parseHtml(res2.body).select("a").map { it.attr("href") }.filter { isApkOrContainer(it) }.map { ensureAbsoluteUrl(it, url) }
                )
            }
            list += APKDetails(version, apkUrls, AppNames(tag(entry, "author")?.html()?.trim() ?: appName, appName), releaseDate = date)
        }
        if (list.isEmpty()) throw NoReleasesError()
        if (minAge > 0) list.filter { !SourceProvider.isReleaseTooYoung(it.releaseDate, minAge) }.takeIf { it.isNotEmpty() }?.let { list = it.toMutableList() }
        if (fallback) {
            if (!s.bool("trackOnly")) list = list.filter { it.apkUrls.isNotEmpty() }.toMutableList()
            if (list.isEmpty()) throw NoReleasesError()
        }
        return list.first()
    }
}
