package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.Loc
import android.os.Build
import org.w3c.dom.Element
import org.w3c.dom.Node
import x.vladgba.goatstore.core.*
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory

private class OdsRejected(message: String) : ObtainiumError(message)

class SamsungGalaxyStore : AppSource() {
    override var hosts = listOf("galaxystore.samsung.com", "apps.samsung.com", "apps.samsung.cn", "galaxyappstore.com", "apps.galaxyappstore.com")
    override val name = "Samsung Galaxy Store"
    override val id = "SamsungGalaxyStore"
    override val nativeVersionCodeMatching = true
    override val inferAppIdFromUrlPath = false
    override val showReleaseDateAsVersionToggle = true
    override val changeLogIfAnyIsMarkDown = false
    override val canSearch = true

    override val searchProfiles = listOf(
        SearchProfile("SamsungGalaxyStore/global", name, mapOf("deviceId" to "SM-S948B", "csc" to "DBT"), mapOf("deviceId" to "SM-S948B", "csc" to "DBT")),
        SearchProfile("SamsungGalaxyStore/china", "Samsung Galaxy Store (CN)", mapOf("deviceId" to "SM-S9480", "csc" to "CHC"), mapOf("deviceId" to "SM-S9480", "csc" to "CHC")),
    )

    override val appSettingItems: List<FormItem> = listOf(
        FormHeader("Device options"),
        FormText("deviceId", "Device model", hint = "SM-S948B"),
        FormText("csc", "CSC code", hint = "DBT"),
        FormSwitch("shizukuPretendToBeGalaxyStore", "Shizuku: set Galaxy Store as the installation source"),
    )

    private val chinaEndpoint = "https://cn-ms.galaxyappstore.com/ods.as"
    private val globalEndpoint = "https://us-odc.samsungapps.com/ods.as"
    private val globalHub = "https://hub-odc.samsungapps.com/ods.as"
    private val globalCountries = mapOf("us-odc.samsungapps.com" to "USA", "il-odc.samsungapps.com" to "ISR")
    private val criticalFields = setOf(
        "GUID", "appId", "productID", "productId", "productName", "sellerName", "version", "versionName", "versionCode",
        "realContentsSize", "contentsSize", "contentSize", "downLoadURI", "downloadURI", "needToLogin", "installableYN",
        "linkProductYn", "countryURL", "countryCode", "MCC", "lastUpdateDate", "updateDescription", "returnCode", "errorCode", "errorString",
    )
    private val unexpected get() = ObtainiumError(Loc.t("Unexpected response from the store API"))
    private val pkgRe = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    private fun isChina(d: Map<String, String>) = d["csc"] == "CHC" && d["mcc"] == "460"

    private fun newIdentity(): String {
        val r = SecureRandom()
        return (0 until 8).joinToString("") { "%02x".format(r.nextInt(256)) }
    }

    private fun storeDate(v: String?): Long? {
        val m = Regex("^(\\d{4});(\\d{2});(\\d{2});$").find(v ?: "") ?: return null
        val (y, mo, d) = m.destructured.toList().map { it.toInt() }
        if (y <= 0) return null
        val c = GregorianCalendar().apply { isLenient = false; clear(); set(y, mo - 1, d) }
        return runCatching { c.timeInMillis }.getOrNull()
    }

    private fun storeNames(f: Map<String, String>, pkg: String, fallback: AppNames? = null): AppNames {
        val author = f["sellerName"]?.trim() ?: ""
        val product = f["productName"]?.trim() ?: ""
        return AppNames(
            if (author.isNotEmpty()) author else fallback?.author ?: name,
            if (fallback != null && fallback.name != pkg) fallback.name else if (product.isNotEmpty()) product else pkg,
        )
    }

    // ---- XML ----

    private fun children(e: Element, tag: String? = null): List<Element> {
        val out = mutableListOf<Element>()
        var n: Node? = e.firstChild
        while (n != null) {
            if (n is Element && (tag == null || (n.localName ?: n.nodeName) == tag)) out += n
            n = n.nextSibling
        }
        return out
    }

    private fun xmlRoot(body: String, rootName: String): Element {
        try {
            if (body.isEmpty() || body.length > 2_000_000 || body.contains("<!DOCTYPE", true)) throw IllegalArgumentException()
            val f = DocumentBuilderFactory.newInstance()
            val doc = f.newDocumentBuilder().parse(body.byteInputStream(Charsets.UTF_8))
            val root = doc.documentElement
            if ((root.localName ?: root.nodeName) != rootName) throw IllegalArgumentException()
            return root
        } catch (e: Exception) { throw unexpected }
    }

    private fun odsResponse(body: String, requestId: String?): Element {
        val root = xmlRoot(body, "SamsungProtocol")
        val responses = children(root, "response")
        if (responses.size != 1) throw unexpected
        val p = responses[0]
        if (p.getAttribute("id") != (requestId ?: "")) throw unexpected
        val errors = children(p, "errorInfo")
        if (errors.size != 1) throw unexpected
        val strings = children(errors[0], "errorString")
        if (strings.size != 1 || children(strings[0]).isNotEmpty()) throw unexpected
        return p
    }

    private fun odsStatus(p: Element): Map<String, String> {
        val err = children(children(p, "errorInfo")[0], "errorString")[0]
        return mapOf("returnCode" to p.getAttribute("returnCode"), "errorCode" to err.getAttribute("errorCode"), "errorString" to (err.textContent ?: "").trim())
    }

    private fun xmlValues(values: List<Element>, fields: MutableMap<String, String>): Map<String, String> {
        for (n in values) {
            if (children(n).isNotEmpty()) throw unexpected
            val key = n.getAttribute("name").ifEmpty { n.localName ?: n.nodeName }
            if (fields.containsKey(key)) throw unexpected
            fields[key] = if (key == "updateDescription") n.textContent ?: "" else (n.textContent ?: "").trim()
        }
        return fields
    }

    private fun checkList(list: Element) {
        if (children(list).any { (it.localName ?: it.nodeName) != "value" && it.getAttribute("name").ifEmpty { it.localName ?: it.nodeName } in criticalFields }) throw unexpected
    }

    private fun xmlFields(body: String, rootName: String, requestId: String? = null): Map<String, String> {
        val fields = LinkedHashMap<String, String>()
        val values: List<Element>
        if (rootName == "SamsungProtocol") {
            val p = odsResponse(body, requestId)
            fields.putAll(odsStatus(p))
            val lists = children(p, "list")
            if (lists.size > 1) throw unexpected
            if (lists.isNotEmpty()) checkList(lists[0])
            values = if (lists.isEmpty()) emptyList() else children(lists[0], "value")
        } else values = children(xmlRoot(body, rootName))
        return xmlValues(values, fields)
    }

    private fun downloadUri(raw: String, forLinkedProduct: Boolean = false): String {
        val u = runCatching { URI(raw) }.getOrNull()
        val host = u?.host ?: ""
        val ok = u != null && u.scheme == "https" && u.userInfo == null && (u.port == -1 || u.port == 443) && u.fragment == null &&
            !Regex("[\\s\\\\]").containsMatchIn(raw) && (u.path ?: "").split('/').any { it.isNotEmpty() } &&
            (listOf("samsungapps.com", "galaxyappstore.com").any { host == it || host.endsWith(".$it") } || (forLinkedProduct && host == "auto-dd.myapp.com"))
        if (!ok) throw NoApkError()
        return raw
    }

    override fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean): Map<String, String> {
        val u = runCatching { URI(url) }.getOrNull() ?: return emptyMap()
        if (!forApkDownload && u.path == "/ods.as" &&
            (u.host in listOf("cn-ms.galaxyappstore.com", "hub-odc.samsungapps.com") || u.host in globalCountries.keys))
            return mapOf("Content-Type" to "text/plain; charset=UTF-8", "Accept" to "image/webp")
        return emptyMap()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun odsEnvelope(method: String, requestId: String, params: Map<String, String>, device: Map<String, String>, identity: String): String {
        // Samsung's session/transaction IDs use China standard time.
        val now = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { add(Calendar.HOUR_OF_DAY, 8) }
        val lang = if (isChina(device)) "zh_CN" else "en_US"
        fun pad(v: Int) = v.toString().padStart(2, '0')
        val day = now.get(Calendar.DAY_OF_MONTH)
        val hour = "${now.get(Calendar.YEAR)}${pad(now.get(Calendar.MONTH) + 1)}${pad(day)}${pad(now.get(Calendar.HOUR_OF_DAY))}"
        val digest = MessageDigest.getInstance("SHA-256").digest("$identity${hour}GalaxyApps".toByteArray()).joinToString("") { "%02x".format(it) }
        val transaction = "$day${digest.substring(0, 7)}"
        val attrs = linkedMapOf(
            "networkType" to "0", "version2" to "0", "lang" to lang, "openApiVersion" to device["sdkVer"]!!,
            "deviceModel" to device["deviceId"]!!, "deviceMakerName" to "samsung", "deviceMakerType" to "0",
            "mcc" to device["mcc"]!!, "mnc" to device["mnc"]!!, "csc" to device["csc"]!!, "odcVersion" to "4.6.11.4",
            "storeFilter" to "themeDeviceModel=${device["deviceId"]}_TM", "supportFeature" to "", "version" to "7.9",
            "filter" to "1", "odcType" to "01", "storeMode" to "0", "cacheVersion" to "1",
            "systemId" to System.currentTimeMillis().toString(), "sessionId" to "$transaction$hour${pad(now.get(Calendar.MINUTE))}",
            "logId" to identity, "deviceFeature" to "locale=$lang||abi32=armeabi-v7a:armeabi||abi64=arm64-v8a",
            "userMode" to "0", "asaaMode" to "0",
        )
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            append("<SamsungProtocol ").append(attrs.entries.joinToString(" ") { "${it.key}=\"${esc(it.value)}\"" }).append('>')
            append("<request name=\"${esc(method)}\" id=\"${esc(requestId)}\" numParam=\"${params.size}\" transactionId=\"${esc(transaction)}\">")
            params.forEach { (k, v) -> append("<param name=\"${esc(k)}\">${esc(v)}</param>") }
            append("</request></SamsungProtocol>")
        }
    }

    private fun odsHttpRequest(method: String, requestId: String, params: Map<String, String>, device: Map<String, String>, identity: String, settings: Map<String, Any?>, endpoint: String): HttpResponse {
        val r = sourceRequest("$endpoint?reqId=$requestId&ot=01&ct=B", settings, method = "POST",
            body = odsEnvelope(method, requestId, params, device, identity), followRedirects = false)
        if (r.code != 200 && (r.code < 400 || r.code > 599)) throw unexpected
        if (r.code != 200) {
            val e = HttpError(r.code, r.finalUrl)
            throw OdsRejected(e.message ?: Loc.t("HTTP %1\$s", r.code))
        }
        return r
    }

    private fun odsRequest(method: String, requestId: String, params: Map<String, String>, device: Map<String, String>, identity: String, settings: Map<String, Any?>, endpoint: String = chinaEndpoint): Map<String, String> {
        val r = odsHttpRequest(method, requestId, params, device, identity, settings, endpoint)
        val fields = xmlFields(r.body, "SamsungProtocol", requestId)
        validateOdsStatus(fields)
        return fields
    }

    private fun validateOdsStatus(f: Map<String, String>) {
        if (!Regex("^-?\\d{1,19}$").matches(f["errorCode"] ?: "") || !Regex("^\\d{1,19}$").matches(f["returnCode"] ?: "")) throw unexpected
        if (f["errorCode"] != "0") throw OdsRejected(Loc.t("Samsung Galaxy Store API rejected the request"))
        if (f["returnCode"] != "0") throw unexpected
        if ((f["errorString"] ?: "").lowercase() !in listOf("", "success")) throw unexpected
    }

    private fun discoverEndpoint(device: Map<String, String>, identity: String, settings: Map<String, Any?>): String {
        val china = isChina(device)
        val fallback = if (china) chinaEndpoint else globalEndpoint
        return try {
            val f = odsRequest("countrySearchEx", "2300", mapOf("accountCountry" to "", "accountMcc" to "", "latestCountryCode" to device["mcc"]!!, "whoAmI" to "odc"),
                device, identity, settings, if (china) chinaEndpoint else globalHub)
            val raw = f["countryURL"] ?: ""
            val u = runCatching { URI(raw) }.getOrNull()
            val country = if (china) "CHN" else globalCountries[u?.host]
            val defPort = if (u?.scheme == "http") 80 else 443
            if (u == null || u.scheme !in listOf("http", "https") || (china && u.host != "cn-ms.galaxyappstore.com") || country == null ||
                u.userInfo != null || (if (u.port == -1) defPort else u.port) != defPort || u.path != "/ods.as" || u.query != null || u.fragment != null ||
                Regex("[\\s\\\\]").containsMatchIn(raw) || f["countryCode"] != country || f["MCC"] != device["mcc"]) fallback
            else "https://${u.host}/ods.as"
        } catch (e: RateLimitError) { throw e } catch (e: Exception) { fallback }
    }

    private fun withStoreDetails(result: APKDetails, pkg: String, productId: String, version: String, versionCode: Int, size: Long,
                                 device: Map<String, String>, identity: String, settings: Map<String, Any?>, endpoint: String): APKDetails {
        fun matches(f: Map<String, String>) = f["GUID"] == pkg && f["productID"] == productId && f["version"] == version &&
            f["versionCode"]?.toIntOrNull() == versionCode && f["realContentsSize"]?.toLongOrNull() == size
        val params = mapOf("GUID" to pkg, "productID" to productId, "imei" to identity, "extuk" to identity, "stduk" to identity)
        val mainParams = params + mapOf("productImgWidth" to "135", "productImgHeight" to "135", "lkAppIncludedYN" to "Y", "predeployed" to "0", "triggeredFrom" to "detail")
        var res = result
        try {
            val main = odsRequest("guidProductDetailExMain", "2290", mainParams, device, identity, settings, endpoint)
            if (!matches(main)) return res
            res = res.copy(names = storeNames(main, pkg, res.names))
            val ov = odsRequest("guidProductDetailExOverview", "2291",
                params + mapOf("imgWidth" to "1080", "imgHeight" to "1920", "runestoneYn" to "N", "userAge" to ""), device, identity, settings, endpoint)
            if (ov["version"] != version || ov["realContentsSize"]?.toLongOrNull() != size ||
                (ov.containsKey("GUID") && ov["GUID"] != pkg) || (ov.containsKey("productID") && ov["productID"] != productId) ||
                (ov.containsKey("versionCode") && ov["versionCode"]?.toIntOrNull() != versionCode)) return res
            val after = odsRequest("guidProductDetailExMain", "2290", mainParams, device, identity, settings, endpoint)
            if (!matches(after)) return res
            return res.copy(releaseDate = storeDate(ov["lastUpdateDate"]), changeLog = ov["updateDescription"]?.takeIf { it.trim().isNotEmpty() })
        } catch (e: Exception) {
            // Optional store details cannot invalidate an already authorized APK.
            return res
        }
    }

    private fun getOdsDetails(pkg: String, device: Map<String, String>, settings: Map<String, Any?>): APKDetails {
        val identity = newIdentity()
        val endpoint = discoverEndpoint(device, identity, settings)
        val ids = mapOf("imei" to identity, "extuk" to identity, "stduk" to identity)
        val md = odsRequest("getDownloadInfo", "2298", mapOf("mode" to "directDownload", "guid" to pkg, "productID" to "") + ids + mapOf(
            "predeployed" to "0", "unifiedPaymentYN" to "Y", "lkAppIncludedYN" to "Y", "betaTestYN" to "N", "minorYN" to "N", "stateCode" to ""),
            device, identity, settings, endpoint)
        val productId = md["productID"] ?: ""
        val version = md["version"] ?: ""
        val versionCode = md["versionCode"]?.toIntOrNull() ?: 0
        val metaSize = md["realContentsSize"]?.toLongOrNull()
        if (md["GUID"] != pkg || !Regex("^\\d{1,30}$").matches(productId) || version.isEmpty() || versionCode <= 0 ||
            (md.containsKey("realContentsSize") && (metaSize == null || metaSize <= 0)) ||
            (md.containsKey("linkProductYn") && md["linkProductYn"] !in listOf("0", "1")) ||
            md["needToLogin"] !in listOf("0", "1") || md["installableYN"] !in listOf("Y", "N")) throw unexpected
        if (md["needToLogin"] == "1") throw ObtainiumError(Loc.t("Samsung Galaxy Store requires login to download this app"))
        if (md["installableYN"] != "Y") throw NoApkError()
        val linked = md["linkProductYn"] == "1"
        if (linked && (!isChina(device) || metaSize == null)) throw NoApkError()
        fun mirrorGrant() = odsRequest("downloadInfoForTencent", "2801", mapOf("GUID" to pkg, "stduk" to identity, "extuk" to identity,
            "tencentSource" to "general", "lastInterfaceName" to "searchProductListEx2Notc"), device, identity, settings, endpoint)
        val authParams = mapOf("GUID" to pkg, "productID" to productId) + ids + mapOf("autoUpdateYN" to "N", "predeployed" to "0", "resumeYN" to "N")
        var usedRestore = false
        var usedMirror = false
        val grant: Map<String, String>
        if (linked) { usedMirror = true; grant = mirrorGrant() }
        else grant = try {
            // versionCode here describes an installed version; omitting it requests a full package.
            odsRequest("downloadEx2", "2311", authParams + mapOf("dowloadType" to "new", "deepLinkSource" to "N"), device, identity, settings, endpoint)
        } catch (e: OdsRejected) {
            usedRestore = true
            try {
                odsRequest("downloadForRestore", "2316", authParams + mapOf("downloadType" to "new", "triggeredFrom" to "DETAIL_PAGE", "deepLinkSource" to ""), device, identity, settings, endpoint)
            } catch (e2: OdsRejected) {
                if (!isChina(device) || metaSize == null) throw e2
                usedMirror = true
                mirrorGrant()
            }
        }
        val size = grant["contentsSize"]?.toLongOrNull() ?: 0L
        if (((!linked || grant.containsKey("productID")) && grant["productID"] != productId) ||
            (((usedMirror && !linked) || grant.containsKey("GUID")) && grant["GUID"] != pkg) ||
            ((!usedRestore || usedMirror || grant.containsKey("version")) && grant["version"] != version) ||
            ((!usedRestore || usedMirror || grant.containsKey("versionCode")) && grant["versionCode"]?.toIntOrNull() != versionCode) ||
            size <= 0 || (metaSize != null && size != metaSize)) throw unexpected
        val apkUrl = downloadUri(grant["downLoadURI"] ?: "", linked)
        return withStoreDetails(
            APKDetails(if (VersionPlan.usesVersionCode(settings)) versionCode.toString() else version,
                listOf("$pkg.apk" to apkUrl), storeNames(md, pkg)),
            pkg, productId, version, versionCode, size, device, identity, settings, endpoint)
    }

    private fun appIdOf(url: String): String? {
        val u = runCatching { URI(url) }.getOrNull() ?: return null
        u.rawQuery?.split('&')?.firstOrNull { it.startsWith("appId=") }?.let { return java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        return u.path.split('/').lastOrNull { it.isNotEmpty() }
    }

    override fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String {
        val host = runCatching { URI(url).host }.getOrNull() ?: throw InvalidUrlError(name)
        if (host !in hosts && host !in hosts.map { "www.$it" }) throw InvalidUrlError(name)
        val appId = appIdOf(url)
        if (appId.isNullOrEmpty()) throw InvalidUrlError(name)
        return "https://apps.galaxyappstore.com/detail/$appId"
    }

    override fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? = appIdOf(standardUrl)

    private fun deviceSettings(s: Map<String, Any?>): Map<String, String> {
        val t = TypedSettings(s)
        val deviceId = t.strOrNull("deviceId") ?: "SM-S948B"
        val csc = t.strOrNull("csc") ?: "DBT"
        val china = csc.trim().uppercase() == "CHC"
        val mcc = t.str("mcc").trim()
        val mnc = t.str("mnc").trim()
        return mapOf(
            "deviceId" to deviceId, "csc" to if (china) "CHC" else csc, "sdkVer" to Build.VERSION.SDK_INT.toString(),
            "mcc" to mcc.ifEmpty { if (china) "460" else "425" }, "mnc" to mnc.ifEmpty { if (china) "00" else "01" },
        )
    }

    override fun search(query: String, querySettings: Map<String, Any?>): Map<String, List<String>> {
        if (query.isBlank()) return emptyMap()
        val device = deviceSettings(querySettings)
        val identity = newIdentity()
        val endpoint = discoverEndpoint(device, identity, querySettings)
        val r = odsHttpRequest("searchProductListEx2Notc", "2040", mapOf(
            "keyword" to query.trim(), "imgWidth" to "135", "imgHeight" to "135", "alignOrder" to "bestMatch", "startNum" to "1", "endNum" to "20",
            "contentType" to "all", "storeContentType" to "Apps", "status" to "0", "qlDomainCode" to "sa", "qlDeviceType" to "phone",
            "qlInputMethod" to "", "imei" to identity, "stduk" to identity, "extuk" to identity, "runestoneYn" to "N"),
            device, identity, querySettings, endpoint)
        val p = odsResponse(r.body, "2040")
        validateOdsStatus(odsStatus(p))
        val out = LinkedHashMap<String, List<String>>()
        for (list in children(p, "list")) {
            checkList(list)
            val f = xmlValues(children(list, "value"), LinkedHashMap())
            val pkg = f["GUID"] ?: ""
            if (!pkgRe.matches(pkg) || f["playStoreProductYN"]?.uppercase() == "Y" || f["installable"]?.uppercase() == "N" || f["installableYN"]?.uppercase() == "N") continue
            val n = storeNames(f, pkg)
            out.putIfAbsent("https://apps.galaxyappstore.com/detail/$pkg", listOf(n.name, n.author))
        }
        return out
    }

    override fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails {
        val pkg = appIdOf(standardUrl) ?: throw InvalidUrlError(name)
        val device = deviceSettings(settings)
        return try {
            getStubDetails(pkg, device, settings)
        } catch (e: RateLimitError) { throw e } catch (e: Exception) {
            getOdsDetails(pkg, device, settings)
        }
    }

    private fun getStubDetails(pkg: String, device: Map<String, String>, settings: Map<String, Any?>): APKDetails {
        val q = (mapOf("appId" to pkg) + device + mapOf("systemId" to "1608665720954", "abiType" to "64", "extuk" to "0191d6627f38685f"))
            .entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val res = sourceRequest("https://vas.samsungapps.com/stub/stubDownload.as?$q", settings).requireOk()
        val f = xmlFields(res.body, "result")
        if (f["resultCode"] != "1") throw ObtainiumError(Loc.t("Samsung Galaxy Store API rejected the request"))
        val productId = f["productId"] ?: ""
        val version = f["versionName"] ?: ""
        val versionCode = f["versionCode"]?.toIntOrNull() ?: 0
        val size = f["contentSize"]?.toLongOrNull() ?: 0L
        if (f["appId"] != pkg || !Regex("^\\d{1,30}$").matches(productId) || version.isEmpty() || versionCode <= 0 || size <= 0) throw unexpected
        val apkUrl = downloadUri(f["downloadURI"] ?: "")
        val result = APKDetails(if (VersionPlan.usesVersionCode(settings)) versionCode.toString() else version,
            listOf("$pkg.apk" to apkUrl), storeNames(f, pkg))
        val identity = newIdentity()
        val endpoint = try { discoverEndpoint(device, identity, settings) } catch (e: RateLimitError) { return result }
        return withStoreDetails(result, pkg, productId, version, versionCode, size, device, identity, settings, endpoint)
    }
}
