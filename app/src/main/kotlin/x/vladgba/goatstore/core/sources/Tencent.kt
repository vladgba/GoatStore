package x.vladgba.goatstore.core.sources

import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLEncoder

class Tencent : AppSource() {
    override var hosts = listOf("sj.qq.com")
    override val name = "Tencent App Store"
    override val id = "Tencent"
    override val naiveStandardVersionDetection = true
    override val showReleaseDateAsVersionToggle = true
    override val inferAppIdFromUrlPath = true

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "", "/appdetail/[^/]+", name)

    private fun releaseDate(appId: String, version: String, apkUrl: String, meta: JSONObject, settings: Map<String, Any?>): Long? {
        val digest = meta.opt("apkMd5")?.toString()?.lowercase() ?: ""
        val size = meta.optJSONObject("fileSize")?.opt("bytes")?.toString()?.toLongOrNull()
        if (apkUrl != meta.opt("apkUrl")?.toString() || !Regex("^[a-f0-9]{32}$").matches(digest) || size == null || size <= 0) return null
        return runCatching {
            val res = sourceRequest("https://sj.qq.com/appdetail/${URLEncoder.encode(appId, "UTF-8").replace("+", "%20")}", settings, followRedirects = false)
            if (res.code != 200 || res.body.length > 2_000_000) return null
            val scripts = Regex("""<script\b[^>]*\bid\s*=\s*["']__NEXT_DATA__["'][^>]*>(.*?)</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(res.body).toList()
            if (scripts.size != 1) return null
            val comps = JSONObject(scripts[0].groupValues[1]).getJSONObject("props").getJSONObject("pageProps")
                .getJSONObject("dynamicCardResponse").getJSONObject("data").getJSONArray("components")
            val records = mutableListOf<JSONObject>()
            for (i in 0 until comps.length()) {
                val c = comps.optJSONObject(i) ?: continue
                if (c.opt("cardId") != "yybn_game_basic_info") continue
                val data = c.optJSONObject("data") ?: continue
                val items = data.optJSONArray("itemData")
                if (data.opt("name") != "GameDetail" || data.opt("cardid") != "yybn_game_basic_info" || items == null) continue
                for (j in 0 until items.length()) items.optJSONObject(j)?.takeIf { it.opt("pkg_name") == appId }?.let { records += it }
            }
            if (records.size != 1) return null
            val r = records[0]
            if (r.opt("version_name") != version || r.opt("md_5")?.toString()?.lowercase() != digest ||
                r.opt("apk_size")?.toString()?.toLongOrNull() != size) return null
            val ts = r.opt("update_time")?.toString()?.toLongOrNull() ?: return null
            if (ts <= 0 || ts > (System.currentTimeMillis() + 86_400_000L) / 1000) return null
            ts * 1000
        }.getOrNull()
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val appId = tryInferringAppId(standardUrl, settings) ?: throw NoReleasesError()
        val baseHost = URI(standardUrl).host.split('.').takeLast(2).joinToString(".")
        val res = sourceRequest("https://a.app.$baseHost/o/simple.jsp?pkgname=$appId", settings, followRedirects = false)
        if (res.code != 200) throw HttpError(res.code, res.finalUrl)
        val json = runCatching {
            val line = res.body.lines().map { it.trim() }.first { it.startsWith("window.systemData=") }
            JSONObject(line.removePrefix("window.systemData=")).optJSONObject("appDetail")
        }.getOrNull() ?: throw NoReleasesError()
        fun s(k: String) = if (json.isNull(k)) null else json.opt(k)?.toString()
        val version = s("versionName")
        val apkUrl = s("apkUrl64") ?: s("apkUrl") ?: throw NoApkError()
        if (version.isNullOrEmpty()) throw NoVersionError()
        val apkName = runCatching {
            Regex("[?&]fsname=([^&]*)").find(apkUrl)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
        }.getOrNull() ?: "${appId}_$version.apk"
        return APKDetails(
            version, listOf(apkName to apkUrl), AppNames(s("author") ?: name, s("appName") ?: "App"),
            releaseDate = releaseDate(appId, version, apkUrl, json, settings),
        )
    }
}
