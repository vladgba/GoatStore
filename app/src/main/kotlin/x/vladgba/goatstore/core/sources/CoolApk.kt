package x.vladgba.goatstore.core.sources

import org.json.JSONObject
import x.vladgba.goatstore.core.*
import at.favre.lib.crypto.bcrypt.BCrypt
import at.favre.lib.crypto.bcrypt.Radix64Encoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Random

/**
 * CoolApk app source. Client version and device fingerprint are locked to a specific CoolApk
 * client release. Token generation adapted from https://github.com/XiaoMengXinX/FuckCoolapkTokenV2
 * and https://github.com/Coolapk-UWP/Coolapk-UWP (as in Obtainium).
 */
class CoolApk : AppSource() {
    override var hosts = listOf("coolapk.com")
    override val name = "CoolApk"
    override val id = "CoolApk"
    override val allowSubDomains = true
    override val naiveStandardVersionDetection = true
    override val allowOverride = false
    override val inferAppIdFromUrlPath = true

    private val apiBaseUrl = "https://api2.coolapk.com"

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "(www\\.)?", "/apk/[^/]+", name)

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val appId = tryInferringAppId(standardUrl, settings) ?: throw NoReleasesError()
        val body = getText("$apiBaseUrl/v6/apk/detail?id=$appId", settings)
        val json = runCatching { JSONObject(body) }.getOrNull() ?: throw NoReleasesError()
        if (json.optInt("status") == -2 || json.isNull("data") || json.optJSONObject("data") == null) throw NoReleasesError()
        val d = json.getJSONObject("data")
        fun str(k: String): String? = if (d.isNull(k)) null else d.opt(k)?.toString()
        val version = str("apkversionname") ?: ""
        val appName = str("title") ?: "App"
        if (version.isEmpty()) throw NoVersionError()
        val author = str("developername") ?: "CoolApk"
        val changelog = str("changelog") ?: ""
        val releaseDate = str("lastupdate")?.toLongOrNull()?.let { it * 1000 }
        val aid = str("id") ?: ""
        if (aid.isEmpty()) throw NoReleasesError()
        val apkUrl = latestApkUrl(appId, aid, settings)
        if (apkUrl.isEmpty()) throw NoApkError()
        return APKDetails(version, listOf("${appId}_$version.apk" to apkUrl), AppNames(author, appName), releaseDate = releaseDate, changeLog = changelog)
    }

    private fun latestApkUrl(appId: String, aid: String, settings: Map<String, Any?>): String {
        val res = sourceRequest("$apiBaseUrl/v6/apk/download?pn=$appId&aid=$aid", settings, followRedirects = false)
        return if (res.code in 300..399) res.header("location") ?: "" else ""
    }

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> {
        val (deviceCode, token) = token()
        return mapOf(
            "User-Agent" to "Dalvik/2.1.0 (Linux; U; Android 9; MI 8 SE MIUI/9.5.9) (#Build; Xiaomi; MI 8 SE; PKQ1.181121.001; 9) +CoolMarket/12.4.2-2208241-universal",
            "X-App-Id" to "com.coolapk.market",
            "X-Requested-With" to "XMLHttpRequest",
            "X-Sdk-Int" to "30",
            "X-App-Mode" to "universal",
            "X-App-Channel" to "coolapk",
            "X-Sdk-Locale" to "zh-CN",
            "X-App-Version" to "12.4.2",
            "X-Api-Supported" to "2208241",
            "X-App-Code" to "2208241",
            "X-Api-Version" to "12",
            "X-App-Device" to deviceCode,
            "X-Dark-Mode" to "0",
            "X-App-Token" to token,
        )
    }

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.ISO_8859_1)).joinToString("") { "%02x".format(it) }
    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.ISO_8859_1))

    private fun token(): Pair<String, String> {
        val rand = Random()
        fun hex(n: Int) = (0 until n).joinToString("") { "%02x".format(rand.nextInt(256)) }
        val aid = hex(16).uppercase()
        val mac = (0 until 6).joinToString(":") { "%02x".format(rand.nextInt(256)) }
        val deviceCode = b64("$aid; ; ; $mac; Google; Google; Pixel 5a; SQ1D.220105.007")
        val ts = (System.currentTimeMillis() / 1000).toString()
        val b64Ts = b64(ts)
        val md5Ts = md5(ts)
        val md5Dev = md5(deviceCode)
        val token = "token://com.coolapk.market/dcf01e569c1e3db93a3d0fcf191a622c?$md5Ts\$$md5Dev&com.coolapk.market"
        val md5B64Token = md5(b64(token))
        val md5Token = md5(token)
        val salt = "\$2a\$10\$${b64Ts.substring(0, 14)}/${md5Token.substring(0, 6)}u"
        val saltBytes = Radix64Encoder.Default().decode(salt.substring(7).toByteArray(Charsets.US_ASCII))
        val hashed = String(BCrypt.with(BCrypt.Version.VERSION_2A).hash(10, saltBytes, md5B64Token.toByteArray(Charsets.UTF_8)), Charsets.US_ASCII)
        val re = "\$2y" + hashed.substring(3)
        return deviceCode to "v2" + b64(re)
    }
}
