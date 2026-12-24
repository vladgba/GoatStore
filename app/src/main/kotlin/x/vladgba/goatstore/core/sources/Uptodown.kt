package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.Loc
import android.util.Base64
import org.json.JSONObject
import org.jsoup.Jsoup
import x.vladgba.goatstore.core.*
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class Uptodown : AppSource() {
    override var hosts = listOf("uptodown.com")
    override val name = "Uptodown"
    override val id = "Uptodown"
    override val allowSubDomains = true
    override val naiveStandardVersionDetection = true
    override val showReleaseDateAsVersionToggle = true
    override val canSearch = true

    private val apiHost = "www.uptodown.app"
    private val authPath = "/eapi/auth/token"
    private val searchUrl = "https://en.uptodown.com/android/en/s"
    private val clientVersion = "739"
    private val userAgent = "Dalvik/2.1.0 (Linux; U; Android 16; Pixel 8 Pro Build/BP4A.260205.001)"
    // Anonymous client auth key. Looks like Base64, but isn't used like one.
    private val hmacKey = "MDGMXUMdvHJBG/vjdFgmqX6LUdy7ecfwvYNd0gyfOCs="

    private var token: String? = null
    private var expiresAt = 0L

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> {
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri?.host == apiHost) {
            val h = mutableMapOf("User-Agent" to userAgent, "Identificador" to "Uptodown_Android", "Identificador-Version" to clientVersion)
            if (uri.path == authPath) h["Content-Type"] = "application/x-www-form-urlencoded"
            else token?.let { h["Authorization"] = "Bearer $it" }
            return h
        }
        if (url == searchUrl) return mapOf("User-Agent" to userAgent, "Content-Type" to "application/x-www-form-urlencoded")
        return if (forApkDownload) mapOf("User-Agent" to userAgent) else emptyMap()
    }

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        val std = regexMatches(url, hosts, "([^\\\\.]+\\.)+", "", name)
        val host = URI(std).host
        return "https://${host.substringBefore('.')}.en.uptodown.com/android/download"
    }

    override fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? =
        appDetailsFromPage(standardUrl, settings)["appId"]

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val res = sourceRequest(searchUrl, querySettings, method = "POST", body = "queryString=${query.urlEncode()}").requireOk()
        val body = runCatching { JSONObject(res.body) }.getOrNull()
        if (body == null || body.optInt("success") != 1) throw ObtainiumError(Loc.t("Uptodown search failed"))
        val apps = body.optJSONObject("data")?.optJSONArray("apps")
        val out = LinkedHashMap<String, List<String>>()
        for (i in 0 until (apps?.length() ?: 0)) {
            val app = apps!!.optJSONObject(i) ?: continue
            if (app.optString("platformURL") != "/android") continue
            val url = app.optString("url").takeIf { it.isNotEmpty() } ?: continue
            val n = app.optString("name").replace(Regex("<[^>]+>"), "").trim().takeIf { it.isNotEmpty() } ?: continue
            val std = try { sourceSpecificStandardizeUrl(url, false) } catch (e: Exception) { continue }
            val author = app.optString("author").trim()
            out[std] = listOf(n, author.ifEmpty { "No description" })
        }
        return out
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val d = appDetailsFromPage(standardUrl, settings)
        val version = d["version"]
        val appId = d["appId"]
        val fileId = d["fileId"]
        val ext = d["extension"]
        if (version.isNullOrEmpty()) throw NoVersionError()
        if (fileId == null || (ext != "apk" && ext != "xapk")) throw NoApkError()
        val apkUrl = "$standardUrl/$fileId-x"
        if (appId == null) throw NoReleasesError()
        return APKDetails(version, listOf("$appId.$ext" to apkUrl), AppNames(d["author"] ?: name, d["name"] ?: "App"), releaseDate = parseDate(d["dateStr"]))
    }

    override fun assetUrlPrefetchModifier(assetUrl: String, standardUrl: String, settings: Map<String, Any?>): String {
        val doc = Jsoup.parse(getText(assetUrl, settings))
        val button = doc.selectFirst("#detail-download-button")
        val heading = doc.selectFirst("#detail-app-name")
        fun a(e: org.jsoup.nodes.Element?, k: String) = e?.takeIf { it.hasAttr(k) }?.attr(k)
        val appId = a(button, "data-app-id") ?: a(heading, "data-code")
        val fileId = a(button, "data-file-id") ?: a(heading, "data-file-id")
        if (appId == null || fileId == null) throw NoApkError()
        return resolveDownload(appId, fileId, settings)
    }

    private fun appDetailsFromPage(standardUrl: String, settings: Map<String, Any?>): Map<String, String?> {
        val doc = Jsoup.parse(getText(standardUrl, settings))
        val version = doc.selectFirst("div.version")?.text()?.trim()
        val nameEl = doc.selectFirst("#detail-app-name")
        val appName = nameEl?.text()?.trim()
        val author = doc.selectFirst("#author-link")?.text()?.trim()
        val iconLabels = mapOf("icon-40-package" to "package name", "icon-40-date" to "date", "icon-40-type" to "file type")
        val info = HashMap<String, String>()
        for (row in doc.select("#technical-information tr")) {
            var label: String? = row.selectFirst("th")?.text()?.trim()?.lowercase()
            if (label !in iconLabels.values) {
                val src = row.selectFirst("td img")?.attr("src")
                label = iconLabels[src?.substringAfter('#', "")]
            }
            if (label == null) continue
            val value = row.select("td").lastOrNull()?.text()?.trim()
            if (!value.isNullOrEmpty()) info[label] = value
        }
        val btnFile = doc.selectFirst("#detail-download-button")?.takeIf { it.hasAttr("data-file-id") }?.attr("data-file-id")
        val nameFile = nameEl?.takeIf { it.hasAttr("data-file-id") }?.attr("data-file-id")
        return mapOf(
            "version" to version, "appId" to info["package name"], "name" to appName, "author" to author,
            "dateStr" to info["date"], "fileId" to (btnFile ?: nameFile), "extension" to info["file type"]?.lowercase(),
        )
    }

    private fun parseDate(s: String?): Long? {
        if (s == null) return null
        for (f in listOf("MMM dd, yyyy", "MMMM dd, yyyy")) {
            val r = runCatching {
                SimpleDateFormat(f, Locale.US).apply { isLenient = false; timeZone = TimeZone.getDefault() }.parse(s)?.time
            }.getOrNull()
            if (r != null) return r
        }
        return null
    }

    private fun session(settings: Map<String, Any?>, force: Boolean = false) {
        val now = System.currentTimeMillis() / 1000
        if (!force && token != null && now < expiresAt - 60) return
        val rnd = java.util.Random()
        val identifier = (0 until 8).joinToString("") { "%02x".format(rnd.nextInt(256)) }
        val ts = now.toString()
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(hmacKey.toByteArray(), "HmacSHA256")) }
        val sig = mac.doFinal(ts.toByteArray()).joinToString("") { "%02x".format(it) }
        val form = listOf("identifier" to identifier, "id_plataforma" to "13", "lang" to "en", "unixtime" to ts, "hmac" to sig)
            .joinToString("&") { "${it.first.urlEncode()}=${it.second.urlEncode()}" }
        val res = sourceRequest("https://$apiHost$authPath?identifier=$identifier", settings, method = "POST", body = form).requireOk()
        val t = runCatching { JSONObject(res.body).getString("token") }.getOrNull()
        if (t == null || t.split('.').size != 3) throw ObtainiumError(Loc.t("Uptodown returned an invalid authentication response"))
        val claims = runCatching { JSONObject(String(Base64.decode(t.split('.')[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))) }.getOrNull()
        val exp = claims?.optLong("exp", 0L) ?: 0L
        if (exp == 0L) throw ObtainiumError(Loc.t("Uptodown returned an invalid authentication response"))
        token = t
        expiresAt = exp
    }

    private fun resolveDownload(appId: String, fileId: String, settings: Map<String, Any?>): String {
        for (attempt in 0 until 2) {
            session(settings, attempt > 0)
            val res = sourceRequest("https://$apiHost/eapi/apps/$appId/file/$fileId/downloadUrl", settings)
            if (res.code == 401) continue
            res.requireOk()
            val body = runCatching { JSONObject(res.body) }.getOrNull()
            if (body == null || body.optInt("success") != 1) throw ObtainiumError(Loc.t("Uptodown could not provide the download URL"))
            val url = body.optJSONObject("data")?.optString("downloadURL")?.takeIf { it.isNotEmpty() } ?: throw NoApkError()
            return url
        }
        throw ObtainiumError(Loc.t("Uptodown could not provide the download URL"))
    }
}
