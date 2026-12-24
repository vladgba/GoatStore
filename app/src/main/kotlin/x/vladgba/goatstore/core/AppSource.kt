package x.vladgba.goatstore.core

import android.os.Build
import kotlinx.coroutines.asContextElement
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
    open val supportsReleaseTitleVersionSource: Boolean = false
    /** The source itself publishes the version code. */
    open val nativeVersionCodeMatching: Boolean = false
    /** What the standard version of this source is, e.g. the release tag. */
    open val versionSourceStandardLabel: String get() = name
    /** Share identical GET requests between the apps of one update batch. */
    open val shareUpdateRequests: Boolean = false
    open val versionCapabilities: VersionCapabilities
        get() = VersionCapabilities(
            supportsReleaseTitle = supportsReleaseTitleVersionSource,
            supportsReleaseDate = showReleaseDateAsVersionToggle,
            matchingDisallowed = versionDetectionDisallowed,
            nativeCodeMatching = nativeVersionCodeMatching,
            regexAvailable = VersionKeys.REGEX !in excludeCommonSettingKeys,
        )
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

    open fun standardizeUrl(url: String): String {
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

    /** Per-source settings shown after the common version section. */
    open val itemsAfterVersion: List<FormItem> = emptyList()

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
        val fetch = { HostGate.run(host, maxConcurrentRequestsPerHost) { Http.request(url, method, h, body, followRedirects, insecure) } }
        if (!shareUpdateRequests || method != "GET" || body != null) return fetch()
        return UpdateRequestCache.get(UpdateRequestCache.Key(url, h.toSortedMap().toString(), followRedirects, insecure), fetch)
    }

    fun getText(url: String, settings: Map<String, Any?>, headers: Map<String, String> = emptyMap()): String =
        sourceRequest(url, settings, headers = headers).requireOk().body

    // ---- common settings (all sources) ----

    open val allAppSettingItems: List<FormItem>
        get() {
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
                excl(versionItems()).takeIf { it.isNotEmpty() }?.let { add(FormHeader("Version")); addAll(it) }
                addAll(itemsAfterVersion)
                excl(apk).takeIf { it.isNotEmpty() }?.let { add(FormHeader("APK selection")); addAll(it) }
                excl(update).takeIf { it.isNotEmpty() }?.let { add(FormHeader("Update options")); addAll(it) }
                excl(app).takeIf { it.isNotEmpty() }?.let { add(FormHeader("App options")); addAll(it) }
                add(FormHeader("Update health"))
                addAll(UpdateHealth.formItems())
            }
        }

    private fun versionItems(): List<FormItem> {
        val caps = versionCapabilities
        fun source(v: Map<String, Any?>) = VersionPlan.sourceOf(caps, v)
        fun regexItems(visible: (Map<String, Any?>) -> Boolean) = listOf(
            FormText(VersionKeys.REGEX, "Version regex", isRegex = true).apply { visibleWhen = visible },
            FormText("matchGroupToUse", "Match group", hint = "\$0").apply { visibleWhen = visible },
        )
        return buildList {
            if (caps.availableSources.size > 1) add(
                FormDropdown(
                    VersionKeys.SOURCE, "Version source",
                    caps.availableSources.map { it.key to if (it == VersionSource.SOURCE) Loc.t("Version from %1\$s", Loc.t(versionSourceStandardLabel)) else it.label },
                    caps.defaultSource.key,
                ).apply { omitDefault = true },
            )
            if (caps.html && caps.regexAvailable) {
                val visible = { v: Map<String, Any?> -> source(v) == VersionSource.REGEX }
                regexItems(visible).forEach { if (it.key == VersionKeys.REGEX) it.requiredWhen = visible; add(it) }
                add(FormSwitch("versionExtractWholePage", "Search the whole page").apply {
                    visibleWhen = visible
                    subtitle = { "Apply the version regex to the entire page instead of the selected APK link." }
                })
            } else if (!caps.isHtmlLike && caps.regexAvailable) {
                val base = { v: Map<String, Any?> -> source(v).let { it == VersionSource.SOURCE || it == VersionSource.RELEASE_TITLE } }
                val hasRegex = { v: Map<String, Any?> ->
                    TypedSettings(v).str(VersionKeys.REGEX).isNotBlank() || Settings.current.globalVersionExtractionRegEx.isNotBlank()
                }
                add(FormSwitch(VersionKeys.UI_ADVANCED, "Advanced extraction (optional)").apply {
                    omitDefault = true
                    visibleWhen = { base(it) && !hasRegex(it) }
                    subtitle = { "Set a Version regex to extract or trim the version." }
                })
                addAll(regexItems { base(it) && (hasRegex(it) || TypedSettings(it).bool(VersionKeys.UI_ADVANCED)) })
            }
            if (caps.isHtmlLike) add(
                FormDropdown(
                    VersionKeys.PSEUDO_METHOD, "Pseudo-version method",
                    listOfNotNull("partialAPKHash" to "Partial APK hash", ("APKLinkHash" to "APK link hash").takeIf { !caps.directApk }, "ETag" to "ETag"), "partialAPKHash",
                ).apply {
                    visibleWhen = { source(it) == VersionSource.APK || source(it) == VersionSource.PSEUDO }
                    labelWhen = { if (source(it) == VersionSource.APK) "If the APK version can't be read" else "Pseudo-version method" }
                    subtitle = { if (source(it) == VersionSource.APK) "Used when the APK's version can't be read." else "Used instead of reading the APK version." }
                },
            )
            if (!caps.matchingDisallowed) {
                add(FormSwitch(VersionKeys.UI_COMPARE, "Reconcile with installed app", value = true).apply {
                    omitDefault = true
                    visibleWhen = { VersionPlan.resolve(caps, it).matchingAvailable }
                    subtitle = { "Uses the installed app's version to recognise releases you already have and avoid false update notifications." }
                })
                add(FormDropdown(VersionKeys.UI_MATCH_CHOICE, "Reconcile using", listOf("name" to "Version name", "code" to "Version code"), "name").apply {
                    omitDefault = true
                    visibleWhen = { v -> VersionPlan.resolve(caps, v).let { it.matchingEnabled && it.canChooseVersionCode } }
                    subtitle = { v ->
                        when {
                            VersionPlan.formMatch(v) != InstalledVersionMatch.CODE -> null
                            caps.html && source(v) == VersionSource.APK -> "Reads the APK's version code instead of its version name."
                            caps.nativeCodeMatching && !caps.html -> "Tracks and compares numeric version codes instead of version names."
                            else -> "Only works if Version regex extracts the app's numeric version code."
                        }
                    }
                })
            }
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

    /** "universal" in the name only counts when the file is not built for a specific ABI (the app itself may be called Universal). */
    private fun isUniversal(name: String) =
        name.contains("universal", true) && listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86").none { abiRegex(it).matches(name) }

    /** Builds for the device's main ABI, then universal builds, then builds for its other ABIs. All of [items] when none fit. */
    fun <T> bestForDevice(items: List<T>, abis: List<String> = Build.SUPPORTED_ABIS.toList(), nativecode: (T) -> List<String>): List<T> {
        val universal = items.filter { nativecode(it).isEmpty() }
        abis.forEachIndexed { i, abi ->
            items.filter { abi in nativecode(it) }.ifEmpty { if (i == 0) universal else emptyList() }.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return items
    }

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
                val universal = apks.filter { isUniversal(it.first) && matched.none { m -> m.second == it.second } }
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

/** Shares identical requests between the apps checked in one update batch, e.g. several apps from one repository. */
object UpdateRequestCache {
    data class Key(val url: String, val headers: String, val followRedirects: Boolean, val insecure: Boolean)
    private class Batch { val calls = java.util.concurrent.ConcurrentHashMap<Key, java.util.concurrent.FutureTask<HttpResponse>>() }
    private val active = ThreadLocal<Batch?>()

    /** Coroutine context for one batch; requests made outside of it are never shared. */
    fun batch(): kotlin.coroutines.CoroutineContext = active.asContextElement(Batch())

    fun get(key: Key, fetch: () -> HttpResponse): HttpResponse {
        val calls = active.get()?.calls ?: return fetch()
        val mine = java.util.concurrent.FutureTask(fetch)
        val task = calls.putIfAbsent(key, mine) ?: mine.also { it.run() }
        try { return task.get() } catch (e: java.util.concurrent.ExecutionException) {
            calls.remove(key, task)
            throw e.cause ?: e
        }
    }
}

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
