package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

class Farsroid : AppSource() {
    override var hosts = listOf("farsroid.com")
    override val name = "Farsroid"
    override val id = "Farsroid"
    override val supportsReleaseTitleVersionSource = true
    override val appSettingItems: List<FormItem> = listOf(
        FormHeader("Release selection"),
        FormSwitch("useFirstApkOfVersion", "Use first APK of version", value = true),
    )

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "([^\\.]+\\.)", "/[^/]+", name)

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val appName = standardUrl.trimEnd('/').substringAfterLast('/')
        val s = TypedSettings(settings)
        val res = sourceRequest(standardUrl, settings).requireOk()
        val doc = parseHtml(res.body)
        val dlinks = doc.select("#secure-json [data-j]")
        if (dlinks.isEmpty()) throw NoReleasesError()
        val b64 = dlinks.joinToString("") { it.attr("data-j") }
        var version = doc.selectFirst("h3.version-name")?.wholeText()?.trim()?.split(' ')?.last().orEmpty()
        if (b64.isEmpty() || version.isEmpty()) throw NoVersionError()
        val arr = try { JSONArray(String(Base64.getDecoder().decode(b64), Charsets.UTF_8)) } catch (e: Exception) { throw NoApkError() }
        var links = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.optString("url")?.takeIf { it.isNotEmpty() } }
            .map { runCatching { URI(res.finalUrl).resolve(it).toString() }.getOrDefault(it) }
            .filter { isApkOrContainer(it) }
            .map { URI(it).path.split('/').last { p -> p.isNotEmpty() } to it }
        links = ApkFilter.filter(links, s.str("apkFilterRegEx"), s.bool("invertAPKFilter"))
        if (links.isEmpty()) throw NoApkError()
        if (s.bool("autoApkFilterByArch")) links = ApkFilter.filterByArch(links)
        if (s.bool("useFirstApkOfVersion")) links = listOf(links.firstOrNull { it.first.lowercase().contains(version.lowercase()) } ?: links.first())
        if (VersionPlan.sourceOf(versionCapabilities, settings) == VersionSource.RELEASE_TITLE) {
            if (links.size != 1) throw NoVersionError()
            version = links.single().first
        }
        return APKDetails(version, links, AppNames(name, appName))
    }
}
