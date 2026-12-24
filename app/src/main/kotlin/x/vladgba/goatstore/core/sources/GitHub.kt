package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.Loc
import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.APKDetails
import x.vladgba.goatstore.core.ApkFilter
import x.vladgba.goatstore.core.AppNames
import x.vladgba.goatstore.core.AppSource
import x.vladgba.goatstore.core.FormDropdown
import x.vladgba.goatstore.core.FormHeader
import x.vladgba.goatstore.core.FormItem
import x.vladgba.goatstore.core.FormSwitch
import x.vladgba.goatstore.core.FormText
import x.vladgba.goatstore.core.HttpError
import x.vladgba.goatstore.core.HttpResponse
import x.vladgba.goatstore.core.InvalidUrlError
import x.vladgba.goatstore.core.MassAppUrlSource
import x.vladgba.goatstore.core.NoReleasesError
import x.vladgba.goatstore.core.NoVersionError
import x.vladgba.goatstore.core.ObtainiumError
import x.vladgba.goatstore.core.RateLimitError
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.core.SourceProvider
import x.vladgba.goatstore.core.TypedSettings
import x.vladgba.goatstore.core.VersionCapabilities
import x.vladgba.goatstore.core.VersionPlan
import x.vladgba.goatstore.core.VersionService
import x.vladgba.goatstore.core.VersionSource
import x.vladgba.goatstore.core.parseIsoDate
import x.vladgba.goatstore.core.urlEncode
import java.net.URI
import java.util.Base64

/** Alphanumeric natural comparison (numbers compared numerically). */
fun compareAlphaNumeric(a: String, b: String): Int {
    val re = Regex("\\d+|\\D+")
    val pa = re.findAll(a).map { it.value }.toList()
    val pb = re.findAll(b).map { it.value }.toList()
    for (i in 0 until minOf(pa.size, pb.size)) {
        val x = pa[i]; val y = pb[i]
        val c = if (x[0].isDigit() && y[0].isDigit()) x.toBigInteger().compareTo(y.toBigInteger()) else x.compareTo(y)
        if (c != 0) return c
    }
    return pa.size - pb.size
}

/**
 * Release selection shared by GitHub-like APIs (GitHub, Codeberg/Forgejo/Gitea, GitLab adapter).
 * Each release is a JSONObject with GitHub's field names.
 */
object GitReleaseSelector {
    private val versionCapabilities = VersionCapabilities(supportsReleaseTitle = true, supportsReleaseDate = true)

    val releaseFormItems: List<FormItem> = listOf(
        FormHeader("Release options"),
        FormSwitch("includePrereleases", "Include prereleases"),
        FormSwitch("includeDrafts", "Include drafts"),
        FormSwitch("fallbackToOlderReleases", "Fall back to older releases", value = true),
        FormText("filterReleaseTitlesByRegEx", "Filter release titles by regular expression", isRegex = true),
        FormSwitch("invertReleaseTitlesFilter", "Invert release title filter"),
        FormText("filterReleaseNotesByRegEx", "Filter release notes by regular expression", isRegex = true),
        FormSwitch("invertReleaseNotesFilter", "Invert release notes filter"),
        FormSwitch("verifyLatestTag", "Verify the 'latest' tag"),
        FormDropdown(
            "sortMethodChoice", "Release sort method",
            listOf(
                "date" to "Release date", "smartname" to "Smart name", "none" to "None (API order)",
                "smartname-datefallback" to "Smart name, falling back to date", "name" to "Name",
            ),
            "date",
        ),
        FormSwitch("useLatestAssetDateAsReleaseDate", "Use latest asset upload as release date"),
    )

    private fun tag(r: JSONObject) = r.optString("tag_name").ifEmpty { r.optString("name") }

    fun releaseDate(r: JSONObject, useAssetDate: Boolean): Long? {
        if (useAssetDate) {
            val assets = r.optJSONArray("assets") ?: return null
            return (0 until assets.length()).mapNotNull { parseIsoDate(assets.optJSONObject(it)?.optString("updated_at")) ?: parseIsoDate(assets.optJSONObject(it)?.optString("created_at")) }.maxOrNull()
        }
        return parseIsoDate(r.optString("published_at").takeIf { it.isNotEmpty() && it != "null" })
            ?: parseIsoDate(r.optJSONObject("commit")?.optString("created"))
            ?: parseIsoDate(r.optString("created_at").takeIf { it.isNotEmpty() && it != "null" })
    }

    fun sort(releases: MutableList<JSONObject>, method: String, useAssetDate: Boolean) {
        if (method == "none") return
        val byDate = Comparator<JSONObject> { a, b -> (releaseDate(a, useAssetDate) ?: 0L).compareTo(releaseDate(b, useAssetDate) ?: 0L) }
        if (method == "date") { releases.sortWith(byDate); return }
        // Mixing name and date comparisons per pair is not transitive and scrambles the order,
        // so fall back to date for the whole list when the tags do not share a version format.
        if (method == "smartname-datefallback" && releases.size > 1) {
            val shared = releases.map { VersionService.formatsFor(tag(it), false).toSet() }.reduce { acc, f -> acc intersect f }
            if (shared.isEmpty()) { releases.sortWith(byDate); return }
        }
        val cmp = Comparator<JSONObject> { a, b ->
            if (method == "date") return@Comparator (releaseDate(a, useAssetDate) ?: 0L).compareTo(releaseDate(b, useAssetDate) ?: 0L)
            val na = tag(a); val nb = tag(b)
            val common = VersionService.formatsFor(na, false).intersect(VersionService.formatsFor(nb, false))
            if (method == "smartname-datefallback" && common.isEmpty()) {
                return@Comparator (releaseDate(a, useAssetDate) ?: 0L).compareTo(releaseDate(b, useAssetDate) ?: 0L)
            }
            if (method != "name" && common.isNotEmpty()) {
                val re = Regex(common.maxBy { it.length })
                val ma = re.find(na); val mb = re.find(nb)
                if (ma != null && mb != null) return@Comparator compareAlphaNumeric(ma.value, mb.value)
            }
            compareAlphaNumeric(na, nb)
        }
        releases.sortWith(cmp)
    }

    /**
     * @param assetUrl maps an asset JSON to its download url
     * @param releasesNewestFirst list after sorting (newest first)
     */
    fun select(
        releasesNewestFirst: List<JSONObject>,
        settings: Map<String, Any?>,
        assetUrl: (JSONObject) -> String?,
        names: AppNames,
        isArchived: Boolean? = null,
        extraAssets: (JSONObject, String) -> List<Pair<String, String>> = { _, _ -> emptyList() },
    ): APKDetails {
        val s = TypedSettings(settings)
        val minAge = SourceProvider.effectiveMinAgeDays(settings)
        val useAssetDate = s.bool("useLatestAssetDateAsReleaseDate")
        for (age in if (minAge > 0) listOf(minAge, 0) else listOf(0)) {
            selectOnce(releasesNewestFirst, s, assetUrl, age, useAssetDate, extraAssets)?.let { (rel, apks, all, filtered, version) ->
                return APKDetails(
                    version = version,
                    apkUrls = apks,
                    names = names,
                    releaseDate = releaseDate(rel, useAssetDate),
                    changeLog = rel.optString("body").takeIf { it.isNotBlank() && it != "null" }
                        ?: rel.optString("description").takeIf { it.isNotBlank() && it != "null" },
                    releaseUrl = rel.optString("html_url").takeIf { it.isNotBlank() && it != "null" },
                    allAssetUrls = all,
                    isArchived = isArchived,
                    newerReleasesFilteredOut = filtered,
                )
            }
        }
        throw NoReleasesError()
    }

    private data class Sel(val rel: JSONObject, val apks: List<Pair<String, String>>, val all: List<Pair<String, String>>, val filtered: Int, val version: String)

    private fun selectOnce(
        releases: List<JSONObject>, s: TypedSettings, assetUrl: (JSONObject) -> String?, minAge: Int,
        useAssetDate: Boolean, extraAssets: (JSONObject, String) -> List<Pair<String, String>>,
    ): Sel? {
        var skipped = 0
        var userFiltered = 0
        val titleRe = s.strOrNull("filterReleaseTitlesByRegEx")?.let { Regex(it) }
        val notesRe = s.strOrNull("filterReleaseNotesByRegEx")?.let { Regex(it) }
        val fallback = s.bool("fallbackToOlderReleases", true)
        val useTitle = VersionPlan.sourceOf(versionCapabilities, s.raw) == VersionSource.RELEASE_TITLE
        val includeZips = s.bool("includeZips")
        for ((i, r) in releases.withIndex()) {
            if (!fallback && i > skipped) break
            if ((!s.bool("includePrereleases") && r.optBoolean("prerelease")) || (!s.bool("includeDrafts") && r.optBoolean("draft"))) {
                skipped++; continue
            }
            val title = r.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: tag(r)
            if (titleRe != null && titleRe.containsMatchIn(title.trim()) == s.bool("invertReleaseTitlesFilter")) { userFiltered++; continue }
            val notes = r.optString("body").ifEmpty { r.optString("description") }
            if (notesRe != null && notesRe.containsMatchIn(notes.trim()) == s.bool("invertReleaseNotesFilter")) { userFiltered++; continue }
            if (SourceProvider.isReleaseTooYoung(releaseDate(r, useAssetDate), minAge)) { skipped++; continue }
            val assets = r.optJSONArray("assets") ?: JSONArray()
            val all = (0 until assets.length()).mapNotNull { idx ->
                val a = assets.optJSONObject(idx) ?: return@mapNotNull null
                val name = a.optString("name").ifEmpty { return@mapNotNull null }
                val url = assetUrl(a) ?: return@mapNotNull null
                name to url
            }.toMutableList()
            val apkAssets = all.filter { AppSource.isApkOrContainer(it.first, includeZips) }
            val apks = ApkFilter.filter(apkAssets, s.str("apkFilterRegEx"), s.bool("invertAPKFilter"))
            if (apks.isEmpty() && !s.bool("trackOnly")) { userFiltered++; continue }
            val version = if (useTitle) title else tag(r)
            if (version.isBlank()) throw NoVersionError()
            all += extraAssets(r, version)
            return Sel(r, apks, all, userFiltered, version)
        }
        return null
    }
}

class GitHub : AppSource() {
    override var hosts = listOf("github.com")
    override val name = "GitHub"
    override val id = "GitHub"
    override val supportsReleaseTitleVersionSource = true
    override val versionSourceStandardLabel = "release tag"
    override val shareUpdateRequests = true
    override val appIdInferIsOptional = true
    override val showReleaseDateAsVersionToggle = true
    override val allowIncludeZips = true
    override val canSearch = true

    override val sourceConfigItems: List<FormItem> = listOf(
        FormText("github-creds", "GitHub personal access token (raises rate limits)", password = true),
        FormText("GHReqPrefix", "GitHub request proxy prefix", hint = "gh-proxy.com"),
        FormSwitch("checkRepoRename", "Check for repository renames"),
    )
    override val appSettingItems: List<FormItem> = GitReleaseSelector.releaseFormItems
    override val searchQueryItems: List<FormItem> = listOf(FormText("minStarCount", "Minimum star count", value = "0"))

    override val sourceNote: String?
        get() = if (!hostChanged && token(emptyMap()).isNullOrEmpty())
            "GitHub limits unauthenticated requests. Add a personal access token in Settings to avoid rate limits." else null

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String =
        regexMatches(url, hosts, "(www\\.)?", "/[^/]+/[^/]+", name).removeSuffix(".git")

    private fun token(settings: Map<String, Any?>): String? {
        val m = mergedSettings(settings)
        if (TypedSettings(m).str("GHReqPrefix").isNotEmpty()) return null
        var c = TypedSettings(m).str("github-creds").ifEmpty { return null }
        val idx = c.indexOf(':'); if (idx > 0) c = c.substring(idx + 1)
        return c
    }

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> {
        val h = mutableMapOf<String, String>()
        if (settings["skipAuth"] != true) token(settings)?.let { h["Authorization"] = "Token $it" }
        if (forApkDownload) h["Accept"] = "application/octet-stream"
        return h
    }

    private fun prefixed(url: String, settings: Map<String, Any?>): String {
        val p = TypedSettings(mergedSettings(settings)).str("GHReqPrefix")
        return if (p.isNotEmpty() && url.startsWith("https://")) "https://$p/${url.removePrefix("https://")}" else url
    }

    private fun undoPrefix(url: String, settings: Map<String, Any?>): String {
        val p = TypedSettings(mergedSettings(settings)).str("GHReqPrefix")
        return if (p.isNotEmpty()) url.removePrefix("https://$p/") else url
    }

    fun apiHost(): String {
        val h = hosts.firstOrNull() ?: "github.com"
        return if (h == "github.com" || h == "www.github.com") "https://api.github.com" else "https://$h/api/v3"
    }

    fun apiUrl(standardUrl: String): String = "${apiHost()}/repos${URI(standardUrl).path}"

    private fun req(url: String, settings: Map<String, Any?>, follow: Boolean = true): HttpResponse {
        var res = sourceRequest(prefixed(url, settings), settings, followRedirects = follow)
        if ((res.code == 401 || res.code == 403) && runCatching {
                JSONObject(res.body).optString("message").lowercase().let { "access token" in it || "bad credentials" in it }
            }.getOrDefault(false)
        ) {
            res = sourceRequest(prefixed(url, settings), settings + ("skipAuth" to true), followRedirects = follow)
        }
        return res
    }

    private fun errorCheck(res: HttpResponse) {
        if (res.header("x-ratelimit-remaining") == "0") {
            val reset = res.header("x-ratelimit-reset")?.toLongOrNull() ?: (System.currentTimeMillis() / 1000 + 3600)
            throw RateLimitError(((reset - System.currentTimeMillis() / 1000) / 60).toInt().coerceIn(0, 9999))
        }
        if (res.code == 401 || res.code == 403) {
            val msg = runCatching { JSONObject(res.body).optString("message").trim() }.getOrNull()
            if (!msg.isNullOrEmpty() && !msg.lowercase().contains("rate limit")) throw ObtainiumError(msg)
        }
        if (!res.ok) throw HttpError(res.code, res.finalUrl)
    }

    override fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? = GradleAppId.infer(
        listRepoFilePaths = {
            runCatching { req("${apiUrl(standardUrl)}/git/trees/HEAD?recursive=1", settings) }.getOrNull()
                ?.takeIf { it.ok }?.let { GradleAppId.repoFilePathsFromTreeApiBody(it.body) }
        },
        fetchFileContents = { path ->
            runCatching { req("${apiUrl(standardUrl)}/contents/$path", settings) }.getOrNull()
                ?.takeIf { it.ok }?.let { GradleAppId.decodeRepoContentsApiBody(it.body) }
        },
    )

    fun appNames(standardUrl: String): AppNames {
        val parts = URI(standardUrl).path.trim('/').split('/')
        if (parts.isEmpty() || parts[0].isEmpty()) throw InvalidUrlError(name)
        return AppNames(parts[0], parts.drop(1).joinToString("/"))
    }

    override fun changeLogPageFromStandardUrl(standardUrl: String) = "$standardUrl/releases"

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val merged = mergedSettings(settings)
        var isArchived: Boolean? = null
        val ms = TypedSettings(merged)
        if (ms.bool("checkRepoRename") || Settings.current.updateHealthArchivedEnabled) {
            val res = runCatching { req(apiUrl(standardUrl), settings, follow = !ms.bool("checkRepoRename")) }.getOrNull()
            if (res != null && res.code in 300..399 && ms.bool("checkRepoRename")) {
                val loc = res.header("Location")
                val newRepo = loc?.let { runCatching { JSONObject(Http2.getFollow(it, requestHeaders(merged, it))).optString("html_url") }.getOrNull() }
                throw ObtainiumError(if (!newRepo.isNullOrEmpty()) Loc.t("Repository was renamed or moved to %1\$s", newRepo) else Loc.t("Repository was renamed or moved"))
            }
            if (res != null && res.ok) runCatching {
                val o = JSONObject(res.body)
                isArchived = o.optBoolean("archived") || o.optBoolean("disabled")
            }
        }
        fun load(useTags: Boolean): APKDetails {
            val url = "${apiUrl(standardUrl)}/${if (useTags) "tags" else "releases"}?per_page=100"
            val res = req(url, settings)
            errorCheck(res)
            val arr = JSONArray(res.body)
            var list = (0 until arr.length()).map { arr.getJSONObject(it) }.toMutableList()
            if (useTags) list = list.map { t -> JSONObject().put("tag_name", t.optString("name")).put("name", t.optString("name")) }.toMutableList()
            var latest: JSONObject? = null
            if (TypedSettings(settings).bool("verifyLatestTag") && !useTags) {
                val lr = req("${apiUrl(standardUrl)}/releases/latest", settings)
                errorCheck(lr)
                latest = JSONObject(lr.body)
                if (list.none { it.optString("tag_name") == latest.optString("tag_name") }) list.add(0, latest)
            }
            val method = TypedSettings(settings).str("sortMethodChoice").ifEmpty { "date" }
            if (method == "none") list.reverse() else GitReleaseSelector.sort(list, method, TypedSettings(settings).bool("useLatestAssetDateAsReleaseDate"))
            if (latest != null) {
                val idx = list.indexOfFirst { it.optString("tag_name") == latest.optString("tag_name") }
                if (idx >= 0) list.add(list.removeAt(idx))
            }
            list.reverse()
            return GitReleaseSelector.select(
                list, settings,
                assetUrl = { a ->
                    val n = a.optString("name")
                    val u = if (!isApkOrContainer(n, true)) a.optString("browser_download_url").ifEmpty { a.optString("url") }
                    else a.optString("url").ifEmpty { a.optString("browser_download_url") }
                    undoPrefix(u, settings).ifEmpty { null }
                },
                names = appNames(standardUrl),
                isArchived = isArchived,
                extraAssets = { r, v ->
                    buildList {
                        r.optString("tarball_url").takeIf { it.startsWith("http") }?.let { add("$v.tar.gz" to undoPrefix(it, settings)) }
                        r.optString("zipball_url").takeIf { it.startsWith("http") }?.let { add("$v.zip" to undoPrefix(it, settings)) }
                    }
                },
            )
        }
        return try {
            load(false)
        } catch (e: NoReleasesError) {
            if (TypedSettings(settings).bool("trackOnly")) load(true) else throw e
        }
    }

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val res = req("${apiHost()}/search/repositories?q=${query.urlEncode()}&per_page=100", emptyMap())
        errorCheck(res)
        val min = querySettings["minStarCount"]?.toString()?.toIntOrNull() ?: 0
        val items = JSONObject(res.body).optJSONArray("items") ?: JSONArray()
        return buildMap {
            for (i in 0 until items.length()) {
                val e = items.getJSONObject(i)
                if (e.optInt("stargazers_count") < min) continue
                put(
                    undoPrefix(e.getString("html_url"), emptyMap()),
                    listOf(e.optString("full_name"), (if (e.optBoolean("archived")) "[ARCHIVED] " else "") + e.optString("description").takeIf { it != "null" }.orEmpty().ifEmpty { "No description" }),
                )
            }
        }
    }
}

/** Small helper for one-off follow requests. */
internal object Http2 {
    fun getFollow(url: String, headers: Map<String, String>): String = x.vladgba.goatstore.core.Http.get(url, headers).body
}

class GitHubStars : MassAppUrlSource {
    override val name = "GitHub Starred Repos"
    override val requiredArgs = listOf("Username")
    override fun getUrlsWithDescriptions(args: List<String>): Map<String, List<String>> {
        require(args.size == 1) { "Wrong number of arguments" }
        val gh = GitHub()
        val out = linkedMapOf<String, List<String>>()
        var page = 1
        while (true) {
            val res = gh.sourceRequest("https://api.github.com/users/${args[0]}/starred?per_page=100&page=$page", emptyMap())
            if (!res.ok) throw HttpError(res.code, res.finalUrl)
            val arr = JSONArray(res.body)
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                out[e.getString("html_url")] = listOf(e.optString("full_name"), e.optString("description").takeIf { it != "null" }.orEmpty().ifEmpty { "No description" })
            }
            if (arr.length() < 100) break
            page++
        }
        return out
    }
}
