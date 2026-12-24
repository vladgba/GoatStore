package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.Loc
import org.json.JSONObject
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLEncoder
import java.security.SecureRandom

class HuaweiAppGallery : AppSource() {
    override var hosts = listOf("appgallery.huawei.com", "appgallery.cloud.huawei.com", "appgallery.huawei.ru")
    override val name = "Huawei AppGallery"
    override val id = "HuaweiAppGallery"
    override val trustedApkHosts = listOf("dbankcloud.com", "dbankcloud.ru")
    override val canSearch = true

    private data class Session(val host: String, val sign: String, val deviceId: String, val createdAt: Long) {
        val isUsable get() = System.currentTimeMillis() - createdAt <= 24L * 3600 * 1000
        fun toBlob() = "$host|$sign|$deviceId|$createdAt"
        companion object {
            fun tryParse(blob: String?): Session? {
                val p = blob?.split('|') ?: return null
                val t = if (p.size == 4) p[3].toLongOrNull() else null
                if (p.size != 4 || p[0].isEmpty() || p[1].isEmpty() || p[2].isEmpty() || t == null) return null
                return Session(p[0], p[1], p[2], t)
            }
        }
    }

    companion object {
        private const val SESSION_KEY = "huaweiAppGallery-session"
        private const val API_PATH = "/hwmarket/api/clientApi"
        private const val USER_AGENT = "HiSpace##16.5.1.301##google##Pixel 8 Pro"
        private const val CLIENT_VERSION = "16.5.1"
        private const val CLIENT_VERSION_CODE = "160501301"
        private const val HOST_CN = "store-drcn.hispace.dbankcloud.com"
        private const val HOST_ASIA = "store-dra.hispace.dbankcloud.com"
        private const val HOST_EU = "store-dre.hispace.dbankcloud.com"
        private const val HOST_RU = "store-drru.hispace.dbankcloud.ru"
        private val dr2Zones = ("AE AF AG AI AM AO AQ AR AS AW AZ BB BD BF BH BI BJ BL BM BN BO BR BS BT BV BW BY BZ CC CD CF CG CI CK CL CM CO CR CU CV CX DJ DM DO DZ EC EG EH ER ET FJ FK FM GA GD GE GF GH GM GN GP GQ GS GT GU GW GY HK HM HN HT ID IN IO IQ JM JO JP KE KG KH KI KM KN KP KR KW KY KZ LA LB LC LK LR LS LY MA MG MH ML MM MN MO MP MQ MR MS MU MV MW MX MY MZ NA NC NE NF NG NI NP NR NU OM PA PE PF PG PH PK PN PR PS PW PY QA RE RW SA SB SC SD SG SH SL SN SO SR SS ST SV SY SZ TC TD TF TG TH TJ TK TL TM TN TO TT TV TW TZ UG UY UZ VE VG VI VN VU WF WS YE YT ZA ZM ZW").split(' ').toSet()
        @Volatile private var session: Session? = null
    }

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean) =
        regexMatches(url, hosts, "(www\\.)?", "(/#)?/(app|appdl)/[^/]+", name)

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> {
        if (runCatching { URI(url).path }.getOrNull() != API_PATH) return emptyMap()
        return mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json", "Content-Type" to "application/x-www-form-urlencoded")
    }

    override fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? = try {
        packageName(fetchAppDetail(standardUrl.split('/').last(), settings)?.opt("package"))
    } catch (e: RateLimitError) { throw e } catch (e: Exception) { null }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val cId = standardUrl.split('/').last()
        val info = fetchAppDetail(cId, settings)
            ?: throw ObtainiumError(Loc.t("Huawei AppGallery API did not return app details. Try again later."))
        val version = info.opt("versionName").toString()
        val pkg = packageName(info.opt("package"))
        fun s(k: String) = if (info.isNull(k)) null else info.opt(k)?.toString()
        val dev = s("developer")
        return APKDetails(
            version, listOf("${pkg ?: cId}.apk" to info.opt("url").toString()),
            AppNames(if (!dev.isNullOrEmpty()) dev else name, s("name") ?: pkg ?: "App"),
            releaseDate = parseIsoDate(s("releaseDate")), appId = pkg,
        )
    }

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        var lastError: String? = null
        for (attempt in 0 until 2) {
            val s = ensureSession(querySettings, attempt > 0)
            val resp = clientApiPost(s.host, commonParams(s.deviceId) + mapOf(
                "method" to "client.getTabDetail", "sign" to s.sign, "uri" to "searchApp|$query",
                "maxResults" to "25", "reqPageNum" to "1", "isSupportPage" to "1"), querySettings)
            if (resp.opt("rtnCode")?.toString() == "0") {
                val results = LinkedHashMap<String, List<String>>()
                val layout = resp.optJSONArray("layoutData") ?: return results
                for (i in 0 until layout.length()) {
                    val list = layout.optJSONObject(i)?.optJSONArray("dataList") ?: continue
                    for (j in 0 until list.length()) {
                        val item = list.optJSONObject(j) ?: continue
                        val app = item.optJSONObject("appInfo") ?: item
                        val appId = (if (app.has("appid")) app.opt("appid") else app.opt("appId"))?.toString()
                        val appName = app.opt("name")?.toString()
                        if (appId.isNullOrEmpty() || appName.isNullOrEmpty()) continue
                        val pkg = if (app.isNull("package")) null else app.opt("package")?.toString()
                        results["https://${hosts[0]}/app/$appId"] = listOfNotNull(appName, pkg?.takeIf { it.isNotEmpty() })
                    }
                }
                return results
            }
            lastError = "rtnCode=${resp.opt("rtnCode")} rtnDesc=${resp.opt("rtnDesc")}"
        }
        throw ObtainiumError(Loc.t("%1\$s search failed: %2\$s", name, lastError))
    }

    private fun hostForZone(zone: String?) = when {
        zone == "CN" -> HOST_CN
        zone == "RU" -> HOST_RU
        zone != null && zone in dr2Zones -> HOST_ASIA
        else -> HOST_EU
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("%20", "+")

    private fun clientApiPost(host: String, params: Map<String, String>, settings: Map<String, Any?>): JSONObject {
        val body = params.keys.sorted().joinToString("&") { "${enc(it)}=${enc(params[it]!!)}" }
        val res = sourceRequest("https://$host$API_PATH", settings, method = "POST", body = body).requireOk()
        return runCatching { JSONObject(res.body) }.getOrNull() ?: throw ObtainiumError(Loc.t("Unexpected response from the store API"))
    }

    private fun commonParams(deviceId: String) = mapOf(
        "ver" to "1.1", "locale" to "en_US", "serviceType" to "0", "ts" to System.currentTimeMillis().toString(),
        "net" to "1", "brand" to "google", "manufacturer" to "Google", "subBrand" to "0",
        "deviceId" to deviceId, "deviceIdType" to "9",
    )

    private fun front2(host: String, needServiceZone: Int, deviceId: String, settings: Map<String, Any?>) =
        clientApiPost(host, commonParams(deviceId) + mapOf(
            "method" to "client.front2", "version" to CLIENT_VERSION, "versionCode" to CLIENT_VERSION_CODE,
            "packageName" to "com.huawei.appmarket", "zone" to "1", "phoneType" to "Pixel 8 Pro",
            "firmwareVersion" to "16", "isFirstLaunch" to "1", "oobe" to "0", "needServiceZone" to "$needServiceZone"), settings)

    @Synchronized
    private fun ensureSession(settings: Map<String, Any?>, forceRefresh: Boolean = false): Session {
        if (!forceRefresh) {
            val cached = session ?: Session.tryParse(runCatching { Settings.current.getSettingString(SESSION_KEY) }.getOrNull())
            if (cached != null && cached.isUsable) { session = cached; return cached }
        }
        val rnd = SecureRandom()
        val deviceId = (0 until 64).joinToString("") { rnd.nextInt(16).toString(16) }
        val probe = front2(HOST_EU, 1, deviceId, settings)
        val host = hostForZone(if (probe.isNull("serviceZone")) null else probe.opt("serviceZone")?.toString())
        var sign = if (probe.isNull("sign")) null else probe.opt("sign")?.toString()
        if (forceRefresh || sign.isNullOrEmpty()) {
            val r = front2(host, 0, deviceId, settings)
            sign = if (r.isNull("sign")) null else r.opt("sign")?.toString()
        }
        if (sign.isNullOrEmpty()) throw ObtainiumError(Loc.t("Store handshake returned no signature (%1\$s)", host))
        val s = Session(host, sign, deviceId, System.currentTimeMillis())
        session = s
        runCatching { Settings.current.setSettingString(SESSION_KEY, s.toBlob()) }
        return s
    }

    private fun fetchAppDetail(cId: String, settings: Map<String, Any?>): JSONObject? = try {
        var result: JSONObject? = null
        var done = false
        for (attempt in 0 until 2) {
            val s = ensureSession(settings, attempt > 0)
            val resp = clientApiPost(s.host, commonParams(s.deviceId) + mapOf(
                "method" to "client.appDetailById", "sign" to s.sign, "id" to cId), settings)
            if (resp.opt("rtnCode")?.toString() == "0") {
                val info = resp.optJSONArray("detailInfo")?.optJSONObject(0)
                if (info != null && !info.optString("versionName").isNullOrEmpty() && !info.optString("url").isNullOrEmpty()) result = info
                done = true
                break
            }
        }
        if (done) result else null
    } catch (e: RateLimitError) { throw e } catch (e: Exception) { null }

    private fun packageName(v: Any?): String? {
        val p = (v as? String)?.trim() ?: return null
        return p.takeIf { Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$").matches(it) }
    }
}
