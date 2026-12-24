package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

class RockMods : AppSource() {
    override var hosts = listOf("rockmods.net")
    override val name = "RockMods"
    override val id = "RockMods"
    override val enforceTrackOnly = true
    override val naiveStandardVersionDetection = true
    override val inferAppIdFromUrlPath = true

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "(www\\.)?", "/apps/[^/]+", name)

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val body = getText(standardUrl, settings)
        var appName: String? = null; var version: String? = null; var author: String? = null
        for (m in Regex("<script type=\"application/ld\\+json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL).findAll(body)) {
            val j = org.json.JSONTokener(m.groupValues[1]).nextValue() as? JSONObject ?: continue
            if (j.optString("@type") == "SoftwareApplication") {
                appName = j.optString("name").trim().takeIf { j.has("name") }
                version = j.optString("softwareVersion").trim().takeIf { j.has("softwareVersion") }
                author = j.optJSONObject("author")?.optString("name")
                break
            }
        }
        if (appName.isNullOrEmpty()) {
            appName = parseHtml(body).selectFirst("h1")?.wholeText()?.trim()
                ?: standardUrl.split('/').last()
        }
        if (version.isNullOrEmpty()) throw NoVersionError()
        return APKDetails(version, apkUrlsFromUrls(emptyList()), AppNames(author ?: name, appName))
    }
}
