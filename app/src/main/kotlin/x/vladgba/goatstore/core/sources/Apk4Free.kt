package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

class Apk4Free : AppSource() {
    override var hosts = listOf("apk4free.net")
    override val name = "Apk4Free"
    override val id = "Apk4Free"

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "(www\\.)?", "/[^/]+/?", name)

    private val verRe = Regex("v?(\\d+(\\.\\d+)+)")
    private fun dlHref(links: List<org.jsoup.nodes.Element>) = links.firstOrNull { it.attr("href").contains("/download/") }?.attr("href")

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val doc = parseHtml(getText(standardUrl, settings))
        val titleEl = doc.selectFirst("h1.main-box-title")
        val rawTitle = titleEl?.wholeText()?.trim()
        var fullTitle = rawTitle
        if (fullTitle.isNullOrEmpty()) fullTitle = standardUrl.split('/').last()
        else {
            fullTitle = fullTitle.replace(Regex("\\[.*?\\]|\\{.*?\\}"), "")
                .replace(Regex("\\b(APK|MOD|XAPK|HACK)\\b", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\((?:[^)]*?(?:Unlocked|Mod|Premium|Money|Menu|Full|Patched|Subscribed|AdFree|BG Play|Paid|Unlimited|God Mode)[^)]*?)\\)", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+v?\\d+(\\.\\d+)+.*$", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+[+\\-]\\s+"), " ").replace(Regex("\\s+"), " ").trim()
        }
        var appVersion = doc.selectFirst("div.version")?.wholeText()?.trim()?.takeIf { it.isNotEmpty() }
        if (appVersion == null) appVersion = verRe.find(rawTitle.orEmpty())?.groupValues?.get(1)
        var dlPage = dlHref(doc.select("a.downloadAPK"))
        if (dlPage.isNullOrEmpty()) dlPage = dlHref(doc.select("a"))
        if (dlPage.isNullOrEmpty()) throw NoReleasesError()
        val dl = parseHtml(getText(dlPage, settings))
        val apks = dl.select("a.downloadAPK").filter { it.hasAttr("href") }.map { it.wholeText().trim() to it.attr("href").trim() }.toMutableList()
        if (apks.isEmpty()) {
            for (a in dl.select("a")) {
                if (!a.hasAttr("href")) continue
                val href = a.attr("href").trim()
                if (isApkOrContainer(href)) apks += a.wholeText().trim().ifEmpty { href.split('/').last() } to href
            }
        }
        if (apks.isEmpty()) throw NoApkError()
        if (appVersion == null) {
            for ((k, v) in apks) {
                val m = verRe.find(k) ?: verRe.find(v)
                if (m != null) { appVersion = m.groupValues[1]; break }
            }
        }
        if (appVersion == null) throw NoVersionError()
        return APKDetails(appVersion.trim(), apks, AppNames(name, fullTitle))
    }
}
