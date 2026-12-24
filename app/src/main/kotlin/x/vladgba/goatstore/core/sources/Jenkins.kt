package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

class Jenkins : AppSource() {
    override val name = "Jenkins"
    override val id = "Jenkins"
    override val versionDetectionDisallowed = true
    override val neverAutoSelect = true
    override val showReleaseDateAsVersionToggle = true
    override val changeLogPageIsStandardUrl = true

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String =
        Regex("https?://[^/]+/job/[^/]+", RegexOption.IGNORE_CASE).find(url)?.value ?: throw InvalidUrlError(name)

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val url = sourceSpecificStandardizeUrl(standardUrl, false)
        val json = JSONObject(getText("$url/lastSuccessfulBuild/api/json", settings))
        val date = json.opt("timestamp")?.toString()?.toLongOrNull()
        val version = if (json.isNull("number")) null else json.optInt("number").toString()
        if (version.isNullOrEmpty()) throw NoVersionError()
        val arts = json.optJSONArray("artifacts") ?: JSONArray()
        val apks = (0 until arts.length()).mapNotNull { i ->
            val e = arts.optJSONObject(i) ?: return@mapNotNull null
            val rel = e.optString("relativePath")
            if (rel.isEmpty()) return@mapNotNull null
            val file = e.optString("fileName").ifEmpty { rel }
            file to "$url/lastSuccessfulBuild/artifact/$rel"
        }.filter { isApkOrContainer(it.first) }
        return APKDetails(version, apks, AppNames(URI(url).host, url.split('/').last()), releaseDate = date)
    }
}
