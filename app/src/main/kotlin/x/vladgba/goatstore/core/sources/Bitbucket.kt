package x.vladgba.goatstore.core.sources

import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.util.Base64

class Bitbucket : AppSource() {
    override val name = "Bitbucket"
    override val id = "Bitbucket"
    override var hosts: List<String> = listOf("bitbucket.org")
    override val canSearch = true
    override val showReleaseDateAsVersionToggle = true
    override val sourceConfigItems: List<FormItem> = listOf(
        FormText("bitbucketAPITokenLabel", "Bitbucket API token", hint = "email@example.com:token", password = true),
    )

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String =
        regexMatches(url, hosts, "(www\\.)?", "/[^/]+/[^/]+", name)

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> {
        val t = TypedSettings(settings).str("bitbucketAPITokenLabel")
        return if (t.isNotEmpty()) mapOf("Authorization" to "Basic " + Base64.getEncoder().encodeToString(t.toByteArray())) else emptyMap()
    }

    override fun changeLogPageFromStandardUrl(standardUrl: String) = "$standardUrl/downloads"

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val json = JSONObject(getText("https://api.${hosts[0]}/2.0/repositories?q=${query.urlEncode()}", emptyMap()))
        val repos = json.optJSONArray("values") ?: return emptyMap()
        val out = linkedMapOf<String, List<String>>()
        for (i in 0 until repos.length()) {
            val e = repos.getJSONObject(i)
            val full = e.optString("full_name").ifEmpty { continue }
            out["https://${hosts[0]}/$full"] = listOf(e.optString("name"), e.optString("description").ifEmpty { "No description" })
        }
        return out
    }

    private fun appNames(standardUrl: String): AppNames {
        val seg = URI(standardUrl).path.split('/').filter { it.isNotEmpty() }
        if (seg.size < 2) throw InvalidUrlError(name)
        return AppNames(seg[0], seg[1])
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val names = appNames(standardUrl)
        val base = "https://api.${hosts[0]}/2.0/repositories/${names.author}/${names.name}"
        if (!TypedSettings(settings).bool("trackOnly")) {
            val res = sourceRequest("$base/downloads", settings)
            if (res.ok) {
                val vals = JSONObject(res.body).optJSONArray("values")
                val apks = buildList {
                    if (vals != null) for (i in 0 until vals.length()) vals.getJSONObject(i).takeIf { isApkOrContainer(it.optString("name")) }?.let { add(it) }
                }.sortedByDescending { it.optString("created_on") }
                if (apks.isNotEmpty()) {
                    val latest = apks.first()
                    val fname = latest.optString("name")
                    val version = Regex("""(\d+(\.\d+)+)""").find(fname)?.value ?: fname.ifEmpty { "unknown" }
                    val urls = apks.mapNotNull { d ->
                        val u = d.optJSONObject("links")?.optJSONObject("self")?.optString("href").orEmpty()
                        if (u.isEmpty()) null else d.optString("name") to u
                    }
                    return APKDetails(version, urls, names, releaseDate = parseIsoDate(latest.optString("created_on")))
                }
            }
        }
        val tagsRes = sourceRequest("$base/refs/tags?sort=-target.date", settings).requireOk()
        val tags = JSONObject(tagsRes.body).optJSONArray("values")
        if (tags == null || tags.length() == 0) throw NoReleasesError()
        val t = tags.getJSONObject(0)
        return APKDetails(
            t.optString("name").ifEmpty { "unknown" }, emptyList(), names,
            releaseDate = parseIsoDate(t.optJSONObject("target")?.optString("date")),
        )
    }
}
