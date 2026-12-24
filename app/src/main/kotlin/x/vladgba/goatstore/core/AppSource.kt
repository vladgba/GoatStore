package x.vladgba.goatstore.core

import android.os.Build
import java.net.URI

/**
 * Base class of every app source. Port of Obtainium's AppSource. All network
 * methods are blocking; callers run them on Dispatchers.IO.
 */
abstract class AppSource {
    open var hosts: List<String> = emptyList()
    var hostChanged = false
    var hostIdenticalDespiteAnyChange = false
    open val name: String get() = javaClass.simpleName
    open val id: String get() = javaClass.simpleName
    open val enforceTrackOnly: Boolean = false
    open val changeLogIfAnyIsMarkDown: Boolean = true
    open val appIdInferIsOptional: Boolean = false
    open val inferAppIdFromUrlPath: Boolean = false
    open val allowSubDomains: Boolean = false
    open val naiveStandardVersionDetection: Boolean = false
    open val allowOverride: Boolean = true
    open val neverAutoSelect: Boolean = false
    open val showReleaseDateAsVersionToggle: Boolean = false
    open val versionDetectionDisallowed: Boolean = false
    open val suppressStandardVersionExtraction: Boolean = false
    open val excludeCommonSettingKeys: List<String> = emptyList()
    open val allowIncludeZips: Boolean = false
    open val canSearch: Boolean = false
    open val changeLogPageIsStandardUrl: Boolean = false
    /** Infer app id even for track-only apps. */
    open val inferAppIdEvenWhenTrackOnly: Boolean = false
    /** Hosts trusted for APK downloads (redirect targets allowed even when insecure). */
    open val trustedApkHosts: List<String> = emptyList()
    /** Allow https to http redirects for this source's requests and downloads. */
    open val allowInsecureRedirects: Boolean = false
    /** Limit concurrent requests per host (0 = unlimited). */
    open val maxConcurrentRequestsPerHost: Int = 0
    /** Named search profiles; each sets query and app settings. */
    open val searchProfiles: List<SearchProfile> = emptyList()
    /** Switch keys that exclude each other (turning one on turns the others off). */
    open val mutuallyExclusiveSwitches: List<Set<String>> = listOf(setOf("shizukuPretendToBeGooglePlay", "shizukuPretendToBeGalaxyStore"))

    /** Optional batch pre-pass before update checks (e.g. APKMirror batched API). */
    open fun prefetchUpdateInfo(apps: List<App>) {}

    fun matchesHost(host: String): Boolean {
        val prefix = if (allowSubDomains) "([^\\.]+\\.)*" else "(www\\.)?"
        return Regex("^$prefix${sourceRegex(hosts)}$", RegexOption.IGNORE_CASE).matches(host)
    }

    fun standardizeUrl(url: String): String {
        val u = preStandardizeUrl(url)
        return if (!hostChanged) sourceSpecificStandardizeUrl(u, false) else u
    }

    /** Throws InvalidUrlError when url does not belong to this source. */
    abstract fun sourceSpecificStandardizeUrl(url: String, forSelection: Boolean): String

    abstract fun getLatestApkDetails(standardUrl: String, settings: Map<String, Any?>): APKDetails

    open fun getLatestApkDetailsWithContext(standardUrl: String, settings: Map<String, Any?>, currentApp: App?): APKDetails =
        getLatestApkDetails(standardUrl, settings)

    open fun requestHeaders(settings: Map<String, Any?>, url: String, forApkDownload: Boolean = false): Map<String, String> = emptyMap()

    /** Resolve an asset URL right before download (e.g. APKPure, intermediate pages). */
    open fun assetUrlPrefetchModifier(assetUrl: String, standardUrl: String, settings: Map<String, Any?>): String = assetUrl

    open fun postProcessApp(app: App): App = app

    open fun changeLogPageFromStandardUrl(standardUrl: String): String? = if (changeLogPageIsStandardUrl) standardUrl else null

    open fun tryInferringAppId(standardUrl: String, settings: Map<String, Any?>): String? =
        if (inferAppIdFromUrlPath) URI(standardUrl).path.split('/').lastOrNull { it.isNotEmpty() } else null

    open val sourceNote: String? = null

    /** Per-source per-app settings. */
    open val appSettingItems: List<FormItem> = emptyList()

    /** Per-source global settings (tokens etc). Stored via Settings.getSettingString. */
    open val sourceConfigItems: List<FormItem> = emptyList()

    open val searchQueryItems: List<FormItem> = emptyList()

    /** Returns url to (name, description...) */
    open fun search(query: String, querySettings: Map<String, Any?> = emptyMap()): Map<String, List<String>> =
        throw ObtainiumError(Loc.t("%1\$s does not support search", name))

    // ---- request helpers ----

    /** Merges per-app settings with source config values (per-app overrides global when non-empty). */
    fun mergedSettings(settings: Map<String, Any?>): Map<String, Any?> {
        val s = Settings.current
        val out = settings.toMutableMap()
        for (item in sourceConfigItems) {
            val perApp = settings[item.key]
            val hasPerApp = perApp is String && perApp.isNotEmpty() || perApp is Boolean
            if (hostChanged && !hostIdenticalDespiteAnyChange) {
                out[item.key] = perApp ?: if (item is FormSwitch) false else ""
            } else if (!hasPerApp) {
                out[item.key] = if (item is FormSwitch) s.getSettingBool(item.key) else s.getSettingString(item.key)
            }
        }
        return out
    }

    fun sourceRequest(
        url: String,
        settings: Map<String, Any?>,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        followRedirects: Boolean = true,
    ): HttpResponse {
        val merged = mergedSettings(settings)
        val h = requestHeaders(merged, url) + headers
        val insecure = TypedSettings(settings).bool("allowInsecure") || allowInsecureRedirects
        val host = runCatching { URI(url).host }.getOrNull() ?: ""
        return HostGate.run(host, maxConcurrentRequestsPerHost) { Http.request(url, method, h, body, followRedirects, insecure) }
    }

    fun getText(url: String, settings: Map<String, Any?>, headers: Map<String, String> = emptyMap()): String =
        sourceRequest(url, settings, headers = headers).requireOk().body

    // ---- common settings (all sources) ----

    open val allAppSettingItems: List<FormItem>
        get() {
            val version = mutableListOf<FormItem>(
                FormText("versionExtractionRegEx", "Trim version string with regular expression", isRegex = true),
                FormText("matchGroupToUse", "Match group to use for trimmed version", hint = "\$0"),
                FormSwitch("versionDetection", "Reconcile version string with version detected from OS", value = !versionDetectionDisallowed, disabled = versionDetectionDisallowed),
                FormSwitch("useVersionCodeAsOSVersion", "Use app versionCode as OS-detected version", value = false, disabled = versionDetectionDisallowed),
            )
            if (showReleaseDateAsVersionToggle) version.add(3, FormSwitch("releaseDateAsVersion", "Use release date as version (pseudo-version)"))
            val apk = mutableListOf<FormItem>(
                FormText("apkFilterRegEx", "Filter APKs by regular expression", isRegex = true),
                FormSwitch("invertAPKFilter", "Invert APK filter"),
                FormSwitch("autoApkFilterByArch", "Attempt to filter APKs by CPU architecture if possible", value = true),
            )
            if (allowIncludeZips) {
                apk += FormSwitch("includeZips", "Include ZIP files")
                apk += FormText("zippedApkFilterRegEx", "Filter APKs inside ZIP", isRegex = true)
            }
            val ageOpts = listOf("" to "Use global default") + listOf(0, 1, 2, 3, 5, 7, 14, 30).map { it.toString() to if (it == 0) "None" else Loc.plural("day", it) }
            val update = listOf(
                FormDropdown("minimumUpdateAgeDays", "Minimum release age before updating", ageOpts, ""),
                FormSwitch("exemptFromBackgroundUpdates", "Exempt from background updates (if enabled)"),
                FormSwitch("skipUpdateNotifications", "Do not notify about updates"),
                FormSwitch("refreshBeforeDownload", "Refresh app details before download"),
                FormSwitch("detectionDateAsReleaseDate", "Use detection date as release date"),
            )
            val app = listOf(
                FormSwitch("trackOnly", "Track only (notify, do not install)"),
                FormText("appName", "App name override"),
                FormText("appAuthor", "Author override"),
                FormDropdown("installerMode", "Install method", listOf("" to "Use global default") + InstallerMode.entries.map { it.name to it.label }, ""),
                FormSwitch("shizukuPretendToBeGooglePlay", "Shizuku: set Google Play as the installation source"),
                FormSwitch("allowInsecure", "Allow insecure HTTP and invalid certificates"),
                FormText("allowedSigningCertHashes", "Allowed signing certificate SHA-256 hashes (comma separated)", hint = "AA:BB:CC:..."),
                FormText("about", "About (notes)", multiline = true),
            )
            fun excl(l: List<FormItem>) = l.filter { it.key !in excludeCommonSettingKeys }
            return buildList {
                addAll(appSettingItems)
                excl(version).takeIf { it.isNotEmpty() }?.let { add(FormHeader("Version detection")); addAll(it) }
                excl(apk).takeIf { it.isNotEmpty() }?.let { add(FormHeader("APK selection")); addAll(it) }
                excl(update).takeIf { it.isNotEmpty() }?.let { add(FormHeader("Update options")); addAll(it) }
                excl(app).takeIf { it.isNotEmpty() }?.let { add(FormHeader("App options")); addAll(it) }
                add(FormHeader("Update health"))
                addAll(UpdateHealth.formItems())
            }
        }

    companion object {
        val apkContainerExtensions = listOf(".apk", ".xapk", ".apkm", ".apks")

        fun isApkOrContainer(name: String, includeZips: Boolean = false): Boolean {
            val l = name.lowercase().substringBefore('?')
            return apkContainerExtensions.any { l.endsWith(it) } || (includeZips && l.endsWith(".zip"))
        }

        fun sourceRegex(hosts: List<String>) = "(" + hosts.joinToString("|") { it.replace(".", "\\.") } + ")"

        fun preStandardizeUrl(raw: String): String {
            var url = raw.trim()
            val dot = url.indexOf('.')
            if (!(dot >= 0 && dot != url.length - 1) && !url.contains('[')) throw UnsupportedUrlError(url)
            if (!url.lowercase().startsWith("http://") && !url.lowercase().startsWith("https://")) url = "https://$url"
            val uri = runCatching { URI(url) }.getOrNull()
            val trailing = ((uri?.path?.endsWith("/") == true) || (uri?.path.isNullOrEmpty() && url.endsWith("/"))) && uri?.query.isNullOrEmpty()
            var split = url.length
            url.indexOf('?').takeIf { it >= 0 && it < split }?.let { split = it }
            url.indexOf('#').takeIf { it >= 0 && it < split }?.let { split = it }
            val main = url.substring(0, split).split('/').filter { it.isNotEmpty() }.joinToString("/").replaceFirst(":/", "://")
            return main + (if (trailing) "/" else "") + url.substring(split)
        }

        fun apkUrlsFromUrls(urls: List<String>): List<Pair<String, String>> = urls.map { u ->
            val segs = u.split('/').filter { it.isNotBlank() }
            val apkSeg = segs.lastOrNull { isApkOrContainer(it) }
            (apkSeg ?: segs.last()).substringBefore('?') to u
        }

        fun regexMatches(
            url: String,
            hosts: List<String>,
            subdomainPrefix: String,
            path: String,
            name: String,
        ): String {
            val re = Regex("^https?://$subdomainPrefix${sourceRegex(hosts)}$path", RegexOption.IGNORE_CASE)
            return re.find(url)?.value ?: throw InvalidUrlError(name)
        }
    }
}

object ApkFilter {
    private val abiAliases = mapOf(
        "arm64-v8a" to listOf("aarch64", "arm64"),
        "armeabi-v7a" to listOf("armv7", "armeabi"),
        "x86_64" to listOf("x64"),
    )

    private fun abiRegex(abi: String) =
        Regex(".*(?:${(listOf(abi) + (abiAliases[abi] ?: emptyList())).joinToString("|")}).*", RegexOption.IGNORE_CASE)

    fun filter(apks: List<Pair<String, String>>, regex: String?, invert: Boolean): List<Pair<String, String>> {
        if (regex.isNullOrEmpty()) return apks
        val re = Regex(regex)
        return apks.filter { re.containsMatchIn(it.first) != invert }
    }

    fun filterByArch(apks: List<Pair<String, String>>, abis: List<String> = Build.SUPPORTED_ABIS.toList()): List<Pair<String, String>> {
        if (apks.size <= 1) return apks
        for (abi in abis) {
            val re = abiRegex(abi)
            val matched = apks.filter { re.matches(it.first) }
            if (matched.isNotEmpty() && matched.size < apks.size) {
                val universal = apks.filter { it.first.lowercase().contains("universal") && matched.none { m -> m.second == it.second } }
                return universal + matched
            }
        }
        return apks
    }

    fun preferredIndexForArch(apks: List<Pair<String, String>>, preferred: Int, abis: List<String> = Build.SUPPORTED_ABIS.toList()): Int {
        if (preferred !in apks.indices) return preferred
        val key = apks[preferred].first
        if (abis.any { abiRegex(it).matches(key) }) return preferred
        if (!key.lowercase().contains("universal")) return preferred
        for (abi in abis) {
            val i = apks.indexOfFirst { abiRegex(abi).matches(it.first) }
            if (i >= 0) return i
        }
        return preferred
    }
}

data class SearchProfile(val id: String, val name: String, val querySettings: Map<String, Any?> = emptyMap(), val appSettings: Map<String, Any?> = emptyMap())

/** Per-host concurrency limiter, port of Obtainium's HostRequestGate. */
object HostGate {
    private val sems = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.Semaphore>()
    fun <T> run(host: String, max: Int, block: () -> T): T {
        if (max <= 0 || host.isEmpty()) return block()
        val s = sems.getOrPut(host) { java.util.concurrent.Semaphore(max) }
        s.acquire()
        try { return block() } finally { s.release() }
    }
}

/** Mass URL import sources, e.g. GitHub starred repos. */
interface MassAppUrlSource {
    val name: String
    val requiredArgs: List<String>
    fun getUrlsWithDescriptions(args: List<String>): Map<String, List<String>>
}
