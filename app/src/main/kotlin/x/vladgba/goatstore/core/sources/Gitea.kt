package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI

class Gitea : AppSource() {
    override val name = "Gitea"
    override val id = "Gitea"
    override val supportsReleaseTitleVersionSource = true
    override val versionSourceStandardLabel = "release tag"
    override var hosts: List<String> = listOf("gitea.com")
    override val canSearch = true
    override val showReleaseDateAsVersionToggle = true
    override val allowIncludeZips = true
    override val sourceConfigItems: List<FormItem> = listOf(
        FormText("giteaTokenLabel", "Gitea access token", password = true),
    )

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String =
        regexMatches(url, hosts, "(www\\.)?", "/[^/]+/[^/]+", name)

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> {
        val h = mutableMapOf<String, String>()
        TypedSettings(settings).str("giteaTokenLabel").takeIf { it.isNotEmpty() }?.let { h["Authorization"] = "token $it" }
        if (forApkDownload) h["Accept"] = "application/octet-stream"
        return h
    }

    override fun changeLogPageFromStandardUrl(standardUrl: String) = "$standardUrl/releases"

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val json = JSONObject(getText("https://${hosts[0]}/api/v1/repos/search?q=${query.urlEncode()}", emptyMap()))
        val repos = json.optJSONArray("data") ?: return emptyMap()
        val out = linkedMapOf<String, List<String>>()
        for (i in 0 until repos.length()) {
            val e = repos.getJSONObject(i)
            val full = e.optString("full_name").ifEmpty { continue }
            out["https://${hosts[0]}/$full"] = listOf(e.optString("name"), e.optString("description").ifEmpty { "No description" })
        }
        return out
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val seg = URI(standardUrl).path.split('/').filter { it.isNotEmpty() }
        if (seg.size < 2) throw InvalidUrlError(name)
        val names = AppNames(seg[0], seg[1])
        val s = TypedSettings(settings)
        val trackOnly = s.bool("trackOnly")
        val includePre = s.bool("includePrereleases")
        val releases = JSONArray(getText("https://${hosts[0]}/api/v1/repos/${names.author}/${names.name}/releases", settings))
        if (releases.length() == 0) throw NoReleasesError()
        var target: JSONObject? = null
        for (i in 0 until releases.length()) {
            val r = releases.getJSONObject(i)
            if (!includePre && r.optBoolean("prerelease")) continue
            if (r.optBoolean("draft")) continue
            target = r; break
        }
        val rel = target ?: throw NoReleasesError()
        val version = rel.optString("tag_name").ifEmpty { rel.optString("name") }.ifEmpty { "unknown" }
        val apks = mutableListOf<Pair<String, String>>()
        rel.optJSONArray("assets")?.let { a ->
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val n = e.optString("name").ifEmpty { "unknown" }
                val u = e.optString("browser_download_url")
                if (u.isNotEmpty() && isApkOrContainer(n, s.bool("includeZips"))) apks += n to u
            }
        }
        val body = rel.optString("body")
        for (line in body.split('\n')) {
            if (apkContainerExtensions.none { line.lowercase().contains(it) }) continue
            val u = Regex("""\(([^)]+)\)""").find(line)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() } ?: continue
            val n = runCatching { URI(u).path.split('/').last { it.isNotEmpty() } }.getOrNull() ?: continue
            if (isApkOrContainer(n) && apks.none { it.second == u }) apks += n to u
        }
        if (apks.isEmpty() && !trackOnly) throw NoApkError()
        return APKDetails(
            version, apks, names,
            releaseDate = parseIsoDate(rel.optString("created_at").ifEmpty { rel.optString("published_at") }),
            changeLog = body.ifEmpty { null },
        )
    }
}
