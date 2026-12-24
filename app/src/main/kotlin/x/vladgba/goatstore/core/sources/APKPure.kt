package x.vladgba.goatstore.core.sources

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.core.*

class APKPure : AppSource() {
    override var hosts = listOf("apkpure.net", "apkpure.com")
    override val name = "APKPure"
    override val id = "APKPure"
    override val allowSubDomains = true
    override val naiveStandardVersionDetection = true
    override val showReleaseDateAsVersionToggle = true
    override val inferAppIdFromUrlPath = true

    private val apiBaseUrl = "https://tapi.pureapk.com/v3/get_app_his_version?package_name"

    override val appSettingItems: List<FormItem> = listOf(
        FormHeader("Release selection"),
        FormSwitch("fallbackToOlderReleases", "Fall back to older releases", value = true),
        FormSwitch("stayOneVersionBehind", "Stay one version behind the latest", value = false),
        FormSwitch("useFirstApkOfVersion", "Use only the first APK of the version", value = true),
    )

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        var u = url
        val re = Regex("^https?://m\\.${sourceRegex(hosts)}(/+[^/]{2})?/+[^/]+/+[^/]+", RegexOption.IGNORE_CASE)
        if (re.containsMatchIn(u)) {
            val uri = java.net.URI(u)
            u = "https://${uri.host.substring(2)}${uri.path}"
        }
        val reA = Regex("^https?://(www\\.)?${sourceRegex(hosts)}(/+[^/]{2})?/+[^/]+/+[^/]+", RegexOption.IGNORE_CASE)
        return reA.find(u)?.value ?: throw InvalidUrlError(name)
    }

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> =
        if (forApkDownload) emptyMap() else mapOf(
            "Ual-Access-Businessid" to "projecta",
            "Ual-Access-ProjectA" to """{"device_info":{"os_ver":"${Build.VERSION.SDK_INT}"}}""",
        )

    private fun details(variants: List<JSONObject>, archs: List<String>, s: TypedSettings): APKDetails {
        fun str(o: JSONObject, k: String): String? = if (o.isNull(k)) null else o.opt(k)?.toString()
        var apks = variants.mapNotNull { e ->
            val appId = str(e, "package_name") ?: return@mapNotNull null
            val code = str(e, "version_code") ?: return@mapNotNull null
            val rawArch = e.optJSONArray("native_code")
            var architectures = (0 until (rawArch?.length() ?: 0)).map { rawArch!!.get(it).toString() }
            val archString = architectures.joinToString(",")
            if ("universal" in architectures || "unlimited" in architectures) architectures = emptyList()
            if (s.bool("autoApkFilterByArch") && architectures.isNotEmpty() && architectures.none { it in archs }) return@mapNotNull null
            val asset = e.optJSONObject("asset")
            val type = asset?.let { str(it, "type") } ?: return@mapNotNull null
            val dl = asset.let { str(it, "url") } ?: return@mapNotNull null
            val suffix = if (archString.isNotEmpty()) "-$archString" else ""
            "$appId-$code$suffix.${type.lowercase()}" to dl
        }
        val seen = HashSet<String>()
        apks = apks.filter { seen.add(it.first) }
        if (apks.isEmpty()) throw NoApkError()
        val v = variants.first()
        val version = str(v, "version_name")
        if (version.isNullOrEmpty()) throw NoVersionError()
        val author = str(v, "developer") ?: name
        val appName = str(v, "title") ?: "App"
        val releaseDate = str(v, "update_date")?.let { parseIsoDate(it.replace(' ', 'T').let { d -> if (d.length > 10 && !d.endsWith("Z") && !Regex(".*[+-]\\d\\d:?\\d\\d$").matches(d)) d + "Z" else d }) }
        val changeLog = str(v, "whatsnew")?.takeIf { it.isNotEmpty() }
        if (s.bool("useFirstApkOfVersion", true)) apks = listOf(apks.first())
        return APKDetails(version, apks, AppNames(author, appName), releaseDate = releaseDate, changeLog = changeLog)
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val s = TypedSettings(settings)
        val appId = tryInferringAppId(standardUrl, settings) ?: throw NoReleasesError()
        val archs = runCatching { Build.SUPPORTED_ABIS.toList() }.getOrDefault(emptyList())
        val body = getText("$apiBaseUrl=$appId&hl=en", settings)
        val list: JSONArray = try { JSONObject(body).getJSONArray("version_list") } catch (e: Exception) { throw NoReleasesError() }
        val grouped = LinkedHashMap<String, MutableList<JSONObject>>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            grouped.getOrPut(if (o.isNull("version_name")) "" else o.optString("version_name")) { mutableListOf() }.add(o)
        }
        val versions = grouped.values.toList()
        if (versions.isEmpty()) throw NoReleasesError()
        val minAge = SourceProvider.effectiveMinAgeDays(settings)
        val fallback = s.bool("fallbackToOlderReleases")
        fun date(v: List<JSONObject>): Long? = v.first().optString("update_date").takeIf { it.isNotEmpty() && !v.first().isNull("update_date") }
            ?.let { parseIsoDate(it.replace(' ', 'T').let { d -> if (d.length > 10 && !d.endsWith("Z") && !Regex(".*[+-]\\d\\d:?\\d\\d$").matches(d)) d + "Z" else d }) }
        var tooYoung: List<JSONObject>? = null
        for (i in versions.indices) {
            val v = versions[i]
            try {
                if (i == 0 && s.bool("stayOneVersionBehind")) {
                    if (!fallback && versions.size < 2) throw NoReleasesError()
                    continue
                }
                if (SourceProvider.isReleaseTooYoung(date(v), minAge)) {
                    if (tooYoung == null) tooYoung = v
                    continue
                }
                return details(v, archs, s)
            } catch (e: Exception) {
                if (!fallback || i == versions.size - 1) throw e
            }
        }
        if (tooYoung != null) return details(tooYoung, archs, s)
        throw NoApkError()
    }
}
