package x.vladgba.goatstore.core.sources

import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLEncoder

class VivoAppStore : AppSource() {
    override var hosts = listOf("h5.appstore.vivo.com.cn", "h5coml.vivo.com.cn", "detail-browser.vivo.com.cn")
    override val name = "vivo App Store (CN)"
    override val id = "VivoAppStore"
    override val naiveStandardVersionDetection = true
    override val canSearch = true
    override val allowOverride = false

    private val appDetailUrl = "https://detail-browser.vivo.com.cn/v115/index.html?appId="
    private val appDetailJsonUrl = "https://h5-api.appstore.vivo.com.cn/detailInfo?appId="
    private val apkDownloadUrl = "https://appstore.vivo.com.cn/appinfo/downloadApkFile?id="
    private val appSearchUrl = "https://h5-api.appstore.vivo.com.cn/h5appstore/search/result-list?app_version=2100&page_index=1&apps_per_page=20&target=local&cfrom=2&key="

    // Vivo endpoints redirect to plain-HTTP CDN URLs.
    override val allowInsecureRedirects = true
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) = "$appDetailUrl${parseVivoAppId(url)}"

    override fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? =
        packageName(getDetailJson(standardUrl, settings).opt("package_name"))

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val json = getDetailJson(standardUrl, settings)
        fun s(k: String) = if (json.isNull(k)) null else json.opt(k)?.toString()?.trim()
        val versionName = s("version_name")
        val vid = s("id")
        if (versionName.isNullOrEmpty()) throw NoVersionError()
        if (vid.isNullOrEmpty()) throw NoApkError()
        val apkUrl = "$apkDownloadUrl${enc(vid)}"
        val pkg = packageName(json.opt("package_name"))
        val appName = s("title_zh")
        val dev = s("developer")
        return APKDetails(
            versionName, listOf("${pkg ?: ""}_${json.opt("version_code")?.toString() ?: ""}.apk" to apkUrl),
            AppNames(if (!dev.isNullOrEmpty()) dev else name, if (!appName.isNullOrEmpty()) appName else pkg ?: "App"),
            releaseDate = parseIsoDate(s("upload_time")?.replace(' ', 'T')),
            appId = pkg,
        )
    }

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val res = sourceRequest("$appSearchUrl${enc(query)}", emptyMap()).requireOk()
        val json = JSONObject(res.body)
        val resp = json.optJSONObject("data")?.optJSONObject("appSearchResponse")
        if (json.opt("code")?.toString() != "0" || resp?.opt("result") != true) throw NoReleasesError()
        val out = LinkedHashMap<String, List<String>>()
        val arr = resp.optJSONArray("value") ?: return out
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val raw = item.opt("id")
            if (raw !is String && raw !is Number) continue
            val vid = raw.toString().trim()
            val title = item.opt("title_zh") as? String
            if (vid.isEmpty() || title == null || title.isBlank()) continue
            val dev = if (item.isNull("developer")) null else item.opt("developer")?.toString()?.trim()
            out["$appDetailUrl${enc(vid)}"] = listOf(title.trim(), if (!dev.isNullOrEmpty()) dev else name)
        }
        return out
    }

    private fun getDetailJson(standardUrl: String, settings: Map<String, Any?>): JSONObject {
        val vid = parseVivoAppId(standardUrl)
        val res = sourceRequest("$appDetailJsonUrl${enc(vid).replace("+", "%20")}", settings).requireOk()
        val json = runCatching { JSONObject(res.body) }.getOrNull()
        if (json == null || json.opt("id")?.toString()?.trim().isNullOrEmpty()) throw NoReleasesError()
        return json
    }

    private fun parseVivoAppId(url: String): String {
        val q = runCatching { URI(url.replaceFirst("/#", "")).rawQuery }.getOrNull() ?: throw InvalidUrlError(name)
        val v = q.split('&').firstOrNull { it.startsWith("appId=") }?.substringAfter('=')
            ?.let { java.net.URLDecoder.decode(it, "UTF-8") }
        if (v.isNullOrEmpty()) throw InvalidUrlError(name)
        return v
    }

    private fun packageName(v: Any?): String? {
        val p = (v as? String)?.trim() ?: return null
        return p.takeIf { Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$").matches(it) }
    }
}
