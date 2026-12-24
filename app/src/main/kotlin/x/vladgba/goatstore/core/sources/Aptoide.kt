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

    private val apiBaseUrl = "https://ws2.aptoide.com/api/7/getApp"

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "([^\\.]+\\.)+", "", name)

    override fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? =
        getAppDetailsJson(standardUrl, settings, null).optString("package").takeIf { it.isNotEmpty() }

    /** The app pages are behind Cloudflare, so apps are looked up through the API by the name in the URL's subdomain. */
    private fun getAppDetailsJson(standardUrl: String, settings: Map<String, Any?>, packageName: String?): JSONObject {
        val labels = java.net.URI(standardUrl).host.orEmpty().lowercase().split('.')
        val query = when {
            labels.size >= 4 && labels[0] != "www" -> "package_uname=${labels[0].urlEncode()}"
            !packageName.isNullOrBlank() -> "package_name=${packageName.urlEncode()}"
            else -> throw NoReleasesError()
        }
        val body = getText("$apiBaseUrl?$query", settings)
        return runCatching { JSONObject(body).getJSONObject("nodes").getJSONObject("meta").getJSONObject("data") }.getOrNull()
            ?: throw NoReleasesError()
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails = getLatestApkDetailsWithContext(standardUrl, settings, null)

    override fun getLatestApkDetailsWithContext(standardUrl: String, settings: Map<String, Any?>, currentApp: App?): APKDetails {
        val d = getAppDetailsJson(standardUrl, settings, currentApp?.takeIf { !it.isTempId }?.id)
        fun str(o: JSONObject?, k: String): String? = if (o == null || o.isNull(k)) null else o.optString(k)
        val appName = str(d, "name") ?: "App"
        val author = str(d.optJSONObject("developer"), "name") ?: name
        val file = d.optJSONObject("file")
        val version = str(file, "vername")
        val apkUrl = str(file, "path")
        if (version.isNullOrEmpty()) throw NoVersionError()
        if (apkUrl == null) throw NoApkError()
        return APKDetails(version, apkUrlsFromUrls(listOf(apkUrl)), AppNames(author, appName), releaseDate = parseIsoDate(str(d, "updated")?.replace(' ', 'T')), appId = str(d, "package"))
    }
}
