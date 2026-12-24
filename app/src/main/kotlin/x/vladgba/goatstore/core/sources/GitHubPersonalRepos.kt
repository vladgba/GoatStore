package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.Loc
import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*

/** Mass import of a user's own repositories (ObtainiumPlus). Register in massUrlSourcesList. */
class GitHubPersonalRepos : MassAppUrlSource {
    override val name = "GitHub Personal Repos"
    override val requiredArgs = listOf("Username")

    private fun page(gh: GitHub, username: String, page: Int, auth: Boolean): Map<String, List<String>> {
        val url = if (auth) "https://api.github.com/user/repos?per_page=100&page=$page&sort=updated&affiliation=owner,collaborator,organization_member"
        else "https://api.github.com/users/$username/repos?per_page=100&page=$page&sort=updated&type=all"
        val res = Http.request(url, headers = gh.requestHeaders(emptyMap(), url))
        if (!res.ok) {
            if (res.header("x-ratelimit-remaining") == "0") {
                val reset = res.header("x-ratelimit-reset")?.toLongOrNull() ?: (System.currentTimeMillis() / 1000 + 3600)
                throw RateLimitError(((reset - System.currentTimeMillis() / 1000) / 60).toInt().coerceIn(0, 9999))
            }
            throw HttpError(res.code, res.finalUrl)
        }
        val arr = JSONArray(res.body)
        val out = linkedMapOf<String, List<String>>()
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val desc = r.optString("description").takeIf { !r.isNull("description") }?.trim().orEmpty()
            val stars = r.optInt("stargazers_count")
            val lang = r.optString("language").takeIf { !r.isNull("language") }.orEmpty()
            val badges = listOfNotNull(
                if (stars > 0) "⭐$stars" else null,
                lang.ifEmpty { null },
                if (r.optBoolean("fork")) "fork" else null,
                if (r.optBoolean("archived")) "archived" else null,
                if (r.optBoolean("private")) "private" else null,
            ).joinToString(" · ")
            out[r.getString("html_url")] = listOf(r.getString("full_name"), listOf(desc, badges).filter { it.isNotEmpty() }.joinToString("\n"))
        }
        return out
    }

    override fun getUrlsWithDescriptions(args: List<String>): Map<String, List<String>> {
        if (args.size != requiredArgs.size) throw ObtainiumError(Loc.t("Wrong number of arguments"))
        var username = args[0].trim()
        if (username.startsWith("@")) username = username.substring(1).trim()
        if (username.contains("github.com/")) {
            username = username.substringAfter("github.com/").split('/').firstOrNull { it.isNotEmpty() } ?: username
        }
        val gh = GitHub()
        var authUser = false
        val authHeader = gh.requestHeaders(emptyMap(), "https://api.github.com/user")["Authorization"]
        if (authHeader != null) {
            runCatching {
                val r = Http.request("https://api.github.com/user", headers = mapOf("Authorization" to authHeader, "User-Agent" to "Obtainium"))
                if (r.ok) {
                    val login = JSONObject(r.body).optString("login")
                    val l = username.lowercase()
                    if (login.isNotEmpty() && (username.isEmpty() || l == login.lowercase() || l == "me" || l == "self")) {
                        authUser = true; username = login
                    }
                }
            }
        }
        if (username.isEmpty()) throw ObtainiumError(Loc.t("Invalid input"))
        val out = linkedMapOf<String, List<String>>()
        var p = 1
        while (true) {
            val got = page(gh, username, p++, authUser)
            out.putAll(got)
            if (got.size < 100) break
        }
        return out
    }
}
