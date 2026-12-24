package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

class SourceForge : AppSource() {
    override var hosts = listOf("sourceforge.net")
    override val name = "SourceForge"
    override val id = "SourceForge"
    override val suppressStandardVersionExtraction = true

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        var u = url
        val src = sourceRegex(hosts)
        Regex("^https?://(www\\.)?$src/p/.+", RegexOption.IGNORE_CASE).find(u)?.let { m ->
            val parsed = URI(m.value)
            val segs = parsed.path.split('/').filter { it.isNotEmpty() }
            u = "https://${parsed.host}/projects/${segs.getOrElse(1) { "" }}"
        }
        val b = Regex("^https?://(www\\.)?$src/projects/[^/]+", RegexOption.IGNORE_CASE).find(u)
        if (b != null && b.value == u) u = "$u/files"
        return Regex("^https?://(www\\.)?$src/projects/[^/]+/files(/.+)?", RegexOption.IGNORE_CASE).find(u)?.value
            ?: throw InvalidUrlError(name)
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        var url = standardUrl
        var uri = URI(url)
        var segs = uri.path.split('/').filter { it.isNotEmpty() }
        if (segs.size == 2) { url = "$url/files"; uri = URI(url); segs = uri.path.split('/').filter { it.isNotEmpty() } }
        val origin = "${uri.scheme}://${uri.authority}"
        val body = getText("$origin/${segs.take(2).joinToString("/")}/rss?path=/", settings)
        val s = TypedSettings(settings)
        val all = parseHtml(body).select("guid").map { it.html() }.filter { it.startsWith(url) }.toList()
        fun getVersion(u: String): String? {
            val parts = u.substring(url.length).split('/').filter { it.isNotEmpty() }.toMutableList()
            if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
            if (parts.size > 1) parts.removeAt(parts.lastIndex)
            var version = if (parts.isNotEmpty()) parts.joinToString("/") else null
            if (version != null) {
                try {
                    VersionService.extractVersion(s.str("versionExtractionRegEx"), s.str("matchGroupToUse"), version)?.let { version = it }
                } catch (e: NoVersionError) { version = null }
            }
            return version
        }
        val releases = all.filter { val l = it.lowercase(); l.endsWith("/download") && isApkOrContainer(l.removeSuffix("/download")) }
            .map { it to getVersion(it) }.filter { it.second != null }
        if (releases.isEmpty()) throw NoReleasesError()
        val version = releases.first().second
        if (version.isNullOrEmpty()) throw NoVersionError()
        val urls = releases.filter { it.second == version }.map { it.first }
        val parts = url.split('/')
        return APKDetails(version, apkUrlsFromUrls(urls), AppNames(name, parts[parts.indexOf("files") - 1]))
    }
}
