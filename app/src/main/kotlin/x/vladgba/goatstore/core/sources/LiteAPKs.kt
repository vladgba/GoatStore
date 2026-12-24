package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

class LiteAPKs : AppSource() {
    override var hosts = listOf("liteapks.com")
    override val name = "LiteAPKs"
    override val id = "LiteAPKs"

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "(www\\.)?", "/+[^/]+", name)

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean) =
        mapOf("Referer" to url.split('#').last())

    override fun assetUrlPrefetchModifier(assetUrl: String, standardUrl: String, settings: Map<String, Any?>): String {
        val ts = (System.currentTimeMillis() / 1000 + 3 * 3600).toString()
        val inner = Base64.getEncoder().encodeToString(ts.toByteArray())
        val token = Base64.getEncoder().encodeToString(inner.toByteArray()).replace("=", "%3D")
        val arr = assetUrl.split('#').toMutableList()
        arr[0] = "${arr[0]}?token=$token"
        return arr.joinToString("#")
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val uri = URI(standardUrl)
        val origin = "${uri.scheme}://${uri.authority}"
        val slug = uri.path.split('/').last { it.isNotEmpty() }.substringBefore('.')
        val posts = JSONArray(getText("$origin/wp-json/wp/v2/posts?slug=$slug", settings))
        if (posts.length() == 0) throw NoReleasesError()
        val liteId = posts.getJSONObject(0).opt("id")?.takeIf { it != JSONObject.NULL } ?: throw NoReleasesError()
        val data = JSONObject(getText("$origin/wp-json/v2/posts/$liteId", settings)).optJSONObject("data")
        val appName = data?.optString("title")?.takeIf { it.isNotEmpty() }
        val author = data?.optString("publisher")?.takeIf { it.isNotEmpty() }
        val versions = data?.optJSONArray("versions")
        val first = versions?.optJSONObject(0)
        val version = first?.optString("version")
        if (version.isNullOrEmpty()) throw NoVersionError()
        val dl = first.optJSONArray("version_downloads")
        val apks = (0 until (dl?.length() ?: 0)).mapNotNull { i -> dl!!.optJSONObject(i)?.optString("version_download_link")?.takeIf { it.isNotEmpty() } }
            .map { l ->
                val seg = runCatching { URI(l).path.split('/').lastOrNull { it.isNotEmpty() } }.getOrNull() ?: l.split('/').last { it.isNotEmpty() }
                URLDecoder.decode(seg, "UTF-8") to "$l#$standardUrl"
            }
        return APKDetails(version, apks, AppNames(author ?: uri.host, appName ?: standardUrl.split('/').last()))
    }
}
