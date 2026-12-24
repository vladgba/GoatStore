package x.vladgba.goatstore.core.sources

import org.json.JSONObject
import x.vladgba.goatstore.core.*

class Aptoide : AppSource() {
    override var hosts = listOf("aptoide.com")
    override val name = "Aptoide"
    override val id = "Aptoide"
    override val allowSubDomains = true
    override val naiveStandardVersionDetection = true
    override val showReleaseDateAsVersionToggle = true

    private val apiBaseUrl = "https://ws2.aptoide.com/api/7/getApp/app_id"

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "([^\\.]+\\.)+", "", name)

    override fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? =
        getAppDetailsJson(standardUrl, settings).optString("package").takeIf { it.isNotEmpty() }

    private fun getAppDetailsJson(standardUrl: String, settings: Map<String, Any?>): JSONObject {
        val page = getText(standardUrl, settings)
        val appId = Regex("\"app\"\\s*:\\s*\\{\\s*\"id\"\\s*:\\s*([0-9]+)").find(page)?.groupValues?.get(1) ?: throw NoReleasesError()
        val body = getText("$apiBaseUrl/$appId", settings)
        return runCatching { JSONObject(body).getJSONObject("nodes").getJSONObject("meta").getJSONObject("data") }.getOrNull()
            ?: throw NoReleasesError()
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val d = getAppDetailsJson(standardUrl, settings)
        fun str(o: JSONObject?, k: String): String? = if (o == null || o.isNull(k)) null else o.optString(k)
        val appName = str(d, "name") ?: "App"
        val author = str(d.optJSONObject("developer"), "name") ?: name
        val file = d.optJSONObject("file")
        val version = str(file, "vername")
        val apkUrl = str(file, "path")
        if (version.isNullOrEmpty()) throw NoVersionError()
        if (apkUrl == null) throw NoApkError()
        return APKDetails(version, apkUrlsFromUrls(listOf(apkUrl)), AppNames(author, appName), releaseDate = parseIsoDate(str(d, "updated")?.replace(' ', 'T')))
    }
}
