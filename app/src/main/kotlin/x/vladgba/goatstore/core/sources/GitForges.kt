package x.vladgba.goatstore.core.sources

import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.APKDetails
import x.vladgba.goatstore.core.AppNames
import x.vladgba.goatstore.core.AppSource
import x.vladgba.goatstore.core.FormHeader
import x.vladgba.goatstore.core.FormItem
import x.vladgba.goatstore.core.FormSwitch
import x.vladgba.goatstore.core.FormText
import x.vladgba.goatstore.core.InvalidUrlError
import x.vladgba.goatstore.core.NoApkError
import x.vladgba.goatstore.core.NoReleasesError
import x.vladgba.goatstore.core.SourceProvider
import x.vladgba.goatstore.core.TypedSettings
import x.vladgba.goatstore.core.parseIsoDate
import x.vladgba.goatstore.core.urlEncode
import java.net.URI

class GitLab : AppSource() {
    override var hosts = listOf("gitlab.com")
    override val name = "GitLab"
    override val id = "GitLab"
    override val versionSourceStandardLabel = "release tag"
    override val canSearch = true
    override val showReleaseDateAsVersionToggle = true
    override val sourceConfigItems: List<FormItem> = listOf(FormText("gitlab-creds", "GitLab personal access token", password = true))
    override val appSettingItems: List<FormItem> = listOf(
        FormHeader("Release selection"),
        FormSwitch("fallbackToOlderReleases", "Fall back to older releases", value = true),
    )

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        val segs = url.split('/')
        val cut = segs.indexOf("-")
        val u = if (cut > 0) segs.subList(0, cut).joinToString("/") else url
        return Regex("^https?://(www\\.)?${sourceRegex(hosts)}/[^/]+(/[^/]+){1,20}", RegexOption.IGNORE_CASE).find(u)?.value
            ?: throw InvalidUrlError(name)
    }

    private fun pat(settings: Map<String, Any?>): String? =
        TypedSettings(mergedSettings(if (hostChanged) settings else emptyMap())).strOrNull("gitlab-creds")

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean) =
        mapOf("Referer" to "https://${hosts[0]}")

    override fun changeLogPageFromStandardUrl(standardUrl: String) = "$standardUrl/-/releases"

    override fun assetUrlPrefetchModifier(assetUrl: String, standardUrl: String, settings: Map<String, Any?>): String {
        val p = pat(settings) ?: return assetUrl
        return assetUrl + (if (URI(assetUrl).query.isNullOrEmpty()) "?" else "&") + "private_token=$p"
    }

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val arr = JSONArray(getText("https://${hosts[0]}/api/v4/projects?search=${query.urlEncode()}", emptyMap()))
        return (0 until arr.length()).associate { i ->
            val e = arr.getJSONObject(i)
            "https://${hosts[0]}/${e.optString("path_with_namespace")}" to
                listOf(e.optString("name_with_namespace"), e.optString("description").takeIf { it != "null" }.orEmpty().ifEmpty { "No description" })
        }
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val path = URI(standardUrl).path.trim('/')
        val author = path.substringBefore('/')
        val repo = path.substringAfter('/')
        val proj = path.split('/').joinToString("%2F") { it.urlEncode() }
        val auth = pat(settings)?.let { "private_token=$it" } ?: ""
        val trackOnly = TypedSettings(settings).bool("trackOnly")
        val pj = JSONObject(getText("https://${hosts[0]}/api/v4/projects/$proj?$auth", settings))
        val projectId = pj.optInt("id", -1).takeIf { it >= 0 } ?: throw NoReleasesError()
        val archived = if (pj.has("archived")) pj.optBoolean("archived") else null
        val rp = if (trackOnly) "repository/tags" else "releases"
        val arr = JSONArray(getText("https://${hosts[0]}/api/v4/projects/$proj/$rp?${listOf(auth, "per_page=100").filter { it.isNotEmpty() }.joinToString("&")}", settings))
        var list = (0 until arr.length()).mapNotNull { i ->
            val e = arr.getJSONObject(i)
            val urls = linkedMapOf<String, String>()
            e.optJSONObject("assets")?.optJSONArray("links")?.let { links ->
                for (j in 0 until links.length()) {
                    val l = links.getJSONObject(j)
                    val u = l.optString("direct_asset_url").ifEmpty { l.optString("url") }
                    val n = l.optString("name").ifEmpty { u.substringAfterLast('/') }
                    if (u.isNotEmpty() && (isApkOrContainer(n) || isApkOrContainer(u) || l.optString("link_type") == "package")) urls[n] = u
                }
            }
            val desc = e.optString("description")
            Regex("""\((/uploads/[^)\s]+)\)""").findAll(desc).map { it.groupValues[1] }.filter { isApkOrContainer(it) }.forEach {
                val full = "https://${hosts[0]}/-/project/$projectId$it"
                urls[full.substringAfterLast('/')] = full
            }
            val version = e.optString("tag_name").ifEmpty { e.optString("name") }.ifEmpty { return@mapNotNull null }
            val date = parseIsoDate(e.optString("released_at").ifEmpty { e.optString("created_at") }.ifEmpty { e.optJSONObject("commit")?.optString("created_at") })
            APKDetails(
                version, urls.toList(), AppNames(author, repo.substringAfterLast('/')), releaseDate = date,
                changeLog = desc.takeIf { it.isNotBlank() && it != "null" },
                releaseUrl = "$standardUrl/-/releases/${version.urlEncode()}",
            )
        }
        if (list.isEmpty()) throw NoReleasesError()
        val minAge = SourceProvider.effectiveMinAgeDays(settings)
        if (minAge > 0) list.filter { !SourceProvider.isReleaseTooYoung(it.releaseDate, minAge) }.takeIf { it.isNotEmpty() }?.let { list = it }
        var result = list.first()
        if (result.apkUrls.isEmpty() && TypedSettings(settings).bool("fallbackToOlderReleases", true) && !trackOnly) {
            result = list.firstOrNull { it.apkUrls.isNotEmpty() } ?: throw NoReleasesError()
        }
        if (result.apkUrls.isEmpty() && !trackOnly) throw NoApkError()
        val jobRe = Regex("^${Regex.escape(standardUrl)}/-/jobs/[0-9]+/artifacts/file/[^/]+")
        return result.copy(
            isArchived = archived,
            apkUrls = result.apkUrls.map { if (jobRe.containsMatchIn(it.second)) it.first to it.second.replaceFirst("/file/", "/raw/") else it },
        )
    }
}

/** Codeberg and any Forgejo/Gitea instance (via source override). */
class Codeberg : AppSource() {
    override var hosts = listOf("codeberg.org")
    override val name = "Forgejo (Codeberg)"
    override val id = "Codeberg"
    override val supportsReleaseTitleVersionSource = true
    override val versionSourceStandardLabel = "release tag"
    override val appIdInferIsOptional = true
    override val showReleaseDateAsVersionToggle = true
    override val allowIncludeZips = true
    override val canSearch = true
    override val sourceConfigItems: List<FormItem> = listOf(FormText("codeberg-creds", "Forgejo / Codeberg access token", password = true))
    override val appSettingItems: List<FormItem> = GitReleaseSelector.releaseFormItems

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String =
        regexMatches(url, hosts, "(www\\.)?", "/[^/]+/[^/]+", name).removeSuffix(".git")

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> {
        val t = TypedSettings(settings).strOrNull("codeberg-creds") ?: return emptyMap()
        return mapOf("Authorization" to "token $t")
    }

    override fun changeLogPageFromStandardUrl(standardUrl: String) = "$standardUrl/releases"

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val uri = URI(standardUrl)
        val base = "${uri.scheme}://${uri.authority}"
        val parts = uri.path.trim('/').split('/')
        val names = AppNames(parts[0], parts.getOrElse(1) { "" })
        val archived = runCatching { JSONObject(getText("$base/api/v1/repos${uri.path}", settings)).let { it.optBoolean("archived") } }.getOrNull()
        fun load(tags: Boolean): APKDetails {
            val all = mutableListOf<JSONObject>()
            var page = 1
            while (page <= 5) {
                val arr = JSONArray(getText("$base/api/v1/repos${uri.path}/${if (tags) "tags" else "releases"}?limit=50&page=$page", settings))
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    all += if (tags) JSONObject().put("tag_name", o.optString("name")).put("name", o.optString("name"))
                        .put("published_at", o.optJSONObject("commit")?.optString("created") ?: "") else o
                }
                if (arr.length() < 50) break
                page++
            }
            val method = TypedSettings(settings).str("sortMethodChoice").ifEmpty { "date" }
            if (method == "none") all.reverse() else GitReleaseSelector.sort(all, method, TypedSettings(settings).bool("useLatestAssetDateAsReleaseDate"))
            all.reverse()
            return GitReleaseSelector.select(all, settings, { it.optString("browser_download_url").ifEmpty { null } }, names, archived) { r, v ->
                buildList {
                    r.optString("tarball_url").takeIf { it.startsWith("http") }?.let { add("$v.tar.gz" to it) }
                    r.optString("zipball_url").takeIf { it.startsWith("http") }?.let { add("$v.zip" to it) }
                }
            }
        }
        return try { load(false) } catch (e: NoReleasesError) { if (TypedSettings(settings).bool("trackOnly")) load(true) else throw e }
    }

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val o = JSONObject(getText("https://${hosts[0]}/api/v1/repos/search?q=${query.urlEncode()}&limit=100", emptyMap()))
        val arr = o.optJSONArray("data") ?: JSONArray()
        return (0 until arr.length()).associate { i ->
            val e = arr.getJSONObject(i)
            e.optString("html_url") to listOf(e.optString("full_name"), e.optString("description").ifEmpty { "No description" })
        }
    }
}
