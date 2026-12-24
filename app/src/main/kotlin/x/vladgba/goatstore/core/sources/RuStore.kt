package x.vladgba.goatstore.core.sources

import android.content.res.Resources
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class RuStore : AppSource() {
    override var hosts = listOf("rustore.ru")
    override val name = "RuStore"
    override val id = "RuStore"
    override val naiveStandardVersionDetection = true
    override val showReleaseDateAsVersionToggle = true
    override val changeLogIfAnyIsMarkDown = false
    override val inferAppIdFromUrlPath = true
    override val canSearch = true

    private data class SecureSession(val deviceId: String, val signature: String)

    companion object {
        private const val APP_INFO_URL = "https://backapi.rustore.ru/applicationData/overallInfo"
        private const val SEARCH_URL = "https://backapi.rustore.ru/applicationData/apps"
        private const val DOWNLOAD_LINK_URL = "https://backapi.rustore.ru/v3/showcase/apps/download-link"
        private const val NONCE_URL = "https://api.rustore.ru/v1/secure/nonce"
        private val hmacKey = Base64.getDecoder().decode("K+eeiCbnVFnZ71KEVal0g5siHaX6v6drh8upeLgEPoU=")
        private val apkCertSha256 = Base64.getDecoder().decode("Zh8ggo73gN4LebxZ8mowhkMWNV8w5Pkc+hSiB5GDmRQ=")
        private const val MANUFACTURER = "Google"
        private const val MODEL = "Pixel 8 Pro"
        private const val HARDWARE = "husky"
        private const val FIRMWARE = "16"
        private const val SDK = "36"
        private const val LANG = "ru"
        private const val VER_CODE = "1105002"
        private const val USER_AGENT = "RuStore/1.105.0.2 (Android $FIRMWARE; SDK $SDK; arm64-v8a; $MANUFACTURER $MODEL; $LANG)"
        @Volatile private var session: SecureSession? = null
    }

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "(www\\.)?", "/catalog/app/+[^/]+", name)

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> {
        val needsSig = url.startsWith(APP_INFO_URL) || url.startsWith(DOWNLOAD_LINK_URL)
        val s = if (needsSig) getSecureSession() else session
        return deviceHeaders(s?.deviceId ?: randomDeviceId(), if (needsSig) s?.signature else null)
    }

    private fun deviceHeaders(deviceId: String?, signature: String?): Map<String, String> = buildMap {
        if (deviceId != null) put("deviceId", deviceId)
        put("firmwareVer", FIRMWARE); put("androidSdkVer", SDK)
        put("deviceManufacturerName", MANUFACTURER); put("deviceModelName", MODEL)
        put("deviceModel", "$MANUFACTURER $MODEL"); put("firmwareLang", LANG)
        put("ruStoreVerCode", VER_CODE); put("deviceType", deviceType()); put("User-Agent", USER_AGENT)
        if (signature != null) put("X-Client-Signature", signature)
    }

    /** TV when UiModeManager reports the television mode. */
    private fun deviceType(): String {
        val ui = AppContext.ctx.getSystemService(android.content.Context.UI_MODE_SERVICE) as? android.app.UiModeManager
        return if (ui?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION) "TV" else "mobile"
    }

    /** Screen density and system locales; cached in prefs and reused when the system reports nothing (background runs). */
    private fun displayProfile(): Pair<Int, List<String>> {
        val prefs = Settings.current.prefs
        val density = Resources.getSystem().displayMetrics.densityDpi
        val l = android.os.LocaleList.getDefault()
        val locales = (0 until l.size()).map { l.get(it).toString() }
        val edit = prefs.edit()
        if (density > 0) edit.putInt("ruStore-screenDensity", density)
        if (locales.isNotEmpty()) edit.putString("ruStore-locales", locales.joinToString(";"))
        edit.apply()
        return (if (density > 0) density else prefs.getInt("ruStore-screenDensity", 420)) to
            locales.ifEmpty { prefs.getString("ruStore-locales", null)?.split(';')?.filter { it.isNotEmpty() } ?: emptyList() }
    }

    private fun decode(body: String): Any? = runCatching { JSONObject(body) }.getOrNull()

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val appId = tryInferringAppId(standardUrl, settings) ?: throw NoReleasesError()
        val info = requestWithRetry("$APP_INFO_URL/$appId", settings).requireOk()
        val details = (decode(info.body) as? JSONObject)?.optJSONObject("body")
        if (details == null || details.isNull("appId")) throw NoReleasesError()
        fun s(k: String) = if (details.isNull(k)) null else details.opt(k)?.toString()
        val version = s("versionName")
        if (version.isNullOrEmpty()) throw NoVersionError()
        val body = JSONObject().put("appId", details.opt("appId")).put("firstInstall", true)
        var urls = fetchDownloadUrls(body, settings)
        if (urls.isEmpty()) {
            val abis = JSONArray(Build.SUPPORTED_ABIS.toList())
            val (density, localeList) = displayProfile()
            val locales = JSONArray(localeList)
            val b2 = JSONObject(body.toString()).put("withoutSplits", false)
                .put("supportedAbis", abis).put("sdkVersion", Build.VERSION.SDK_INT)
                .put("screenDensity", density)
            if (locales.length() > 0) b2.put("supportedLocales", locales)
            urls = fetchDownloadUrls(b2, settings)
        }
        if (urls.isEmpty()) throw NoApkError()
        return APKDetails(
            version, apkUrlsFromDownloadUrls(urls),
            AppNames(s("companyName") ?: name, s("appName") ?: "App"),
            releaseDate = parseIsoDate(s("appVerUpdatedAt")), changeLog = s("whatsNew"),
        )
    }

    /** A lone URL is served as .apk beside its .zip container; several are joined as one split set. */
    private fun apkUrlsFromDownloadUrls(urls: List<String>): List<Pair<String, String>> {
        if (urls.size == 1) return apkUrlsFromUrls(listOf(urls.first().replace(Regex("\\.zip$"), ".apk")))
        val key = apkUrlsFromUrls(listOf(urls.first())).first().first
        return listOf(key to urls.joinToString("\n"))
    }

    private fun fetchDownloadUrls(body: JSONObject, settings: Map<String, Any?>): List<String> {
        val res = requestWithRetry(DOWNLOAD_LINK_URL, settings, followRedirects = false, body = body.toString()).requireOk()
        val details = decode(res.body) as? JSONObject ?: throw HttpError(res.code, res.finalUrl)
        val arr = details.optJSONArray("downloadUrls") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.takeIf { o -> !o.isNull("url") }?.opt("url")?.toString() }
            .filter { it.isNotEmpty() }
    }

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        val url = "$SEARCH_URL?query=${query.urlEncode()}&pageNumber=0&pageSize=20"
        val res = sourceRequest(url, querySettings).requireOk()
        val content = (decode(res.body) as? JSONObject)?.optJSONObject("body")?.optJSONArray("content")
        val out = LinkedHashMap<String, List<String>>()
        if (content != null) for (i in 0 until content.length()) {
            val app = content.optJSONObject(i) ?: continue
            val pkg = if (app.isNull("packageName")) null else app.opt("packageName")?.toString()
            val n = if (app.isNull("appName")) null else app.opt("appName")?.toString()
            if (pkg.isNullOrEmpty() || n.isNullOrEmpty()) continue
            out["https://${hosts[0]}/catalog/app/$pkg"] = listOf(n, pkg)
        }
        return out
    }

    private fun getSecureSession(): SecureSession? = session ?: generateSecureSession()

    private fun generateSecureSession(): SecureSession? = try {
        val deviceId = randomDeviceId()
        val res = Http.request(NONCE_URL, "POST", deviceHeaders(deviceId, null))
        val nonce = if (res.code != 200) null else (decode(res.body) as? JSONObject)?.optString("nonce")?.takeIf { it.isNotEmpty() }
        if (nonce == null) null else {
            // signature = base64(HMAC-SHA256(KEY, base64decode(nonce) || certSha256))
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(hmacKey, "HmacSHA256")) }
            val sig = Base64.getEncoder().encodeToString(mac.doFinal(Base64.getDecoder().decode(nonce) + apkCertSha256))
            SecureSession(deviceId, sig).also { session = it }
        }
    } catch (e: Exception) { null }

    private fun randomDeviceId(): String {
        fun hash(s: String): Int { var h = 0; for (c in s) h = 31 * h + c.code; return h }
        val m = hash(MANUFACTURER); val mo = hash(MODEL); val h = hash(HARDWARE); val d = hash(HARDWARE)
        val suffix = d + (h + (mo + m * 31) * 31) * 31
        val rnd = SecureRandom()
        val androidId = (0 until 8).joinToString("") { "%02x".format(rnd.nextInt(256)) }
        return "$androidId-$suffix"
    }

    /** Request with 419 (session rejected/missing) handling. */
    private fun requestWithRetry(url: String, settings: Map<String, Any?>, followRedirects: Boolean = true, body: String? = null): HttpResponse {
        val hdr = if (body != null) mapOf("Content-Type" to "application/json") else emptyMap()
        val method = if (body != null) "POST" else "GET"
        var r = sourceRequest(url, settings, method, body, hdr, followRedirects)
        if (r.code == 419 && generateSecureSession() != null) r = sourceRequest(url, settings, method, body, hdr, followRedirects)
        return r
    }
}
