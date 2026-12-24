package x.vladgba.goatstore.core

import x.vladgba.goatstore.core.sources.batchASources
import x.vladgba.goatstore.core.sources.batchBSources
import x.vladgba.goatstore.core.sources.batchCSources
import x.vladgba.goatstore.core.sources.batchDSources
import x.vladgba.goatstore.core.sources.coreSources
import x.vladgba.goatstore.core.sources.fallbackSources
import x.vladgba.goatstore.core.sources.massUrlSourcesList
import java.net.URI
import java.security.MessageDigest

/**
 * Resolves URLs to sources and builds App objects. Port of Obtainium's SourceProvider.
 * Order matters: host-matched sources first, then hostless ones in order, and
 * the HTML catch-all last (fallbackSources).
 */
object SourceProvider {
    private val factories: List<() -> AppSource> by lazy {
        coreSources + batchASources + batchBSources + batchCSources + batchDSources + fallbackSources
    }
    val sources: List<AppSource> by lazy { factories.map { it() } }
    private val byId: Map<String, () -> AppSource> by lazy { factories.associateBy { it().id } }
    val massUrlSources: List<MassAppUrlSource> get() = massUrlSourcesList

    fun sourceById(id: String): AppSource? = byId[id]?.invoke()

    fun getSource(rawUrl: String, overrideSource: String? = null): AppSource {
        val url = AppSource.preStandardizeUrl(rawUrl)
        val host = URI(url).host ?: throw UnsupportedUrlError(url)
        if (overrideSource != null) {
            val src = byId[overrideSource]?.invoke() ?: throw UnsupportedUrlError(url)
            val orig = src.hosts
            src.hosts = listOf(host)
            src.hostChanged = true
            if (host in orig) src.hostIdenticalDespiteAnyChange = true
            return src
        }
        sources.filter { it.hosts.isNotEmpty() }.firstOrNull { it.matchesHost(host) }?.let { return it }
        for (s in sources.filter { it.hosts.isEmpty() && !it.neverAutoSelect }) {
            try {
                s.sourceSpecificStandardizeUrl(url, true)
                return s
            } catch (_: ObtainiumError) {
            }
        }
        throw UnsupportedUrlError(url)
    }

    fun generateTempId(standardUrl: String, settings: Map<String, Any?>): String {
        val md = MessageDigest.getInstance("SHA-256").digest((standardUrl + settings.toString()).toByteArray())
        return md.joinToString("") { "%02x".format(it) }.take(12)
    }

    fun buildPlaceholderApp(source: AppSource, url: String, settings: Map<String, Any?>, overridden: Boolean): App {
        val std = source.standardizeUrl(url)
        @Suppress("NAME_SHADOWING") val settings = VersionPlan.normalize(settings, source.versionCapabilities)
        return source.postProcessApp(
            App(
                id = settings["appId"]?.toString()?.takeIf { it.isNotBlank() } ?: generateTempId(std, settings),
                url = std, author = source.name, name = std, latestVersion = "Unknown",
                apkUrls = listOf("placeholder" to "placeholder"),
                additionalSettings = settings,
                overrideSource = if (overridden) source.id else null,
            ),
        )
    }

    private fun resolveAppId(
        source: AppSource, current: App?, settings: Map<String, Any?>, trackOnly: Boolean,
        std: String, inferIfOptional: Boolean, inferred: String?,
    ): String {
        current?.id?.let { return it }
        settings["appId"]?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
        if (!inferred.isNullOrBlank()) return inferred
        if ((!trackOnly || source.inferAppIdEvenWhenTrackOnly) && (!source.appIdInferIsOptional || inferIfOptional)) {
            runCatching { source.tryInferringAppId(std, settings) }.getOrNull()?.let { return it }
        }
        return generateTempId(std, settings)
    }

    fun effectiveMinAgeDays(settings: Map<String, Any?>): Int =
        TypedSettings(settings).str("minimumUpdateAgeDays").toIntOrNull() ?: Settings.current.minimumUpdateAgeDays

    fun isReleaseTooYoung(releaseDate: Long?, days: Int): Boolean =
        days > 0 && releaseDate != null && System.currentTimeMillis() - releaseDate < days * 86_400_000L

    /** Fetches the latest details and builds the App. Blocking. */
    fun getApp(
        source: AppSource,
        url: String,
        rawSettings: Map<String, Any?>,
        currentApp: App? = null,
        trackOnlyOverride: Boolean = false,
        sourceIsOverridden: Boolean = false,
        inferAppIdIfOptional: Boolean = false,
    ): App {
        val settings = VersionPlan.normalize(rawSettings, source.versionCapabilities).toMutableMap()
        if (trackOnlyOverride || source.enforceTrackOnly) settings["trackOnly"] = true
        val ts = TypedSettings(settings)
        val trackOnly = ts.bool("trackOnly")
        val std = source.standardizeUrl(url)
        var apk = source.getLatestApkDetailsWithContext(std, settings, currentApp)
        val gs = Settings.current
        apk.settingsUpdates.forEach { (k, v) -> if (v == null) settings.remove(k) else settings[k] = v }

        if ((currentApp == null || currentApp.hasPlaceholderApks) && !trackOnly) {
            val d = effectiveMinAgeDays(settings)
            if (isReleaseTooYoung(apk.releaseDate, d)) throw MinUpdateAgeError(d)
        }
        if (VersionPlan.sourceOf(source.versionCapabilities, settings) == VersionSource.RELEASE_DATE) {
            apk = apk.copy(version = ((apk.releaseDate ?: throw NoReleaseDateError()) * 1000).toString())
        } else if (!source.suppressStandardVersionExtraction) {
            val re = ts.str("versionExtractionRegEx")
            val extracted = if (re.isNotEmpty() || "versionExtractionRegEx" in source.excludeCommonSettingKeys) {
                VersionService.extractVersion(re, ts.str("matchGroupToUse"), apk.version)
            } else {
                runCatching { VersionService.extractVersion(gs.globalVersionExtractionRegEx, gs.globalMatchGroupToUse, apk.version) }.getOrNull()
            }
            if (extracted != null) apk = apk.copy(version = extracted)
        }
        if (ts.bool("detectionDateAsReleaseDate")) {
            val changed = currentApp == null || currentApp.latestVersion != apk.version
            apk = apk.copy(releaseDate = if (changed) System.currentTimeMillis() else currentApp?.releaseDate)
        }
        apk = apk.copy(apkUrls = ApkFilter.filter(apk.apkUrls, ts.strOrNull("apkFilterRegEx") ?: gs.globalApkFilterRegEx, ts.bool("invertAPKFilter")))
        if (apk.apkUrls.isEmpty() && !trackOnly) throw NoApkError()
        val archFilter = ts.bool("autoApkFilterByArch")
        if (archFilter) {
            apk = apk.copy(apkUrls = ApkFilter.filterByArch(apk.apkUrls))
            if (apk.apkUrls.isEmpty() && !trackOnly) throw NoApkError()
        }
        var preferred = currentApp?.preferredApkIndex?.takeIf { it in apk.apkUrls.indices }
            ?: (if (apk.apkUrls.isNotEmpty()) apk.apkUrls.size - 1 else 0)
        if (archFilter) preferred = ApkFilter.preferredIndexForArch(apk.apkUrls, preferred)
        val name = currentApp?.name?.trim().orEmpty().ifEmpty { apk.names.name }
        val versionChanged = currentApp == null || currentApp.latestVersion != apk.version
        return source.postProcessApp(
            App(
                id = resolveAppId(source, currentApp, settings, trackOnly, std, inferAppIdIfOptional, apk.appId),
                url = std,
                author = apk.names.author,
                name = name,
                installedVersion = currentApp?.installedVersion,
                latestVersion = apk.version,
                apkUrls = apk.apkUrls,
                preferredApkIndex = preferred,
                additionalSettings = settings,
                lastUpdateCheck = System.currentTimeMillis(),
                pinned = currentApp?.pinned ?: false,
                disabled = currentApp?.disabled ?: false,
                categories = currentApp?.categories ?: emptyList(),
                releaseDate = apk.releaseDate,
                changeLog = apk.changeLog,
                releaseUrl = apk.releaseUrl,
                overrideSource = if (sourceIsOverridden) source.id else currentApp?.overrideSource,
                allowIdChange = currentApp?.allowIdChange ?: (trackOnly || (source.appIdInferIsOptional && inferAppIdIfOptional)),
                otherAssetUrls = apk.allAssetUrls.filter { a -> apk.apkUrls.none { it.first == a.first } },
                apkSizeBytes = apk.apkSizeBytes,
                latestVersionChangedAt = if (versionChanged) System.currentTimeMillis() else currentApp?.latestVersionChangedAt,
                consecutiveFailedChecks = 0,
                isArchived = apk.isArchived,
                newerReleasesFilteredOut = apk.newerReleasesFilteredOut,
                updateHealthEnabled = currentApp?.updateHealthEnabled ?: true,
                updateHealthDismissedVersion = currentApp?.updateHealthDismissedVersion,
                skippedVersion = if (versionChanged) null else currentApp?.skippedVersion,
                iconUrl = apk.iconUrl ?: currentApp?.iconUrl,
                addedAt = currentApp?.addedAt ?: System.currentTimeMillis(),
            ),
        )
    }

    fun getAppForExisting(app: App): App {
        val src = getSource(app.url, app.overrideSource)
        return getApp(src, app.url, app.additionalSettings, currentApp = app)
    }

    /** Adds many URLs with default settings; returns apps and errors per URL. */
    fun getAppsByUrlNaive(urls: List<String>, already: Set<String> = emptySet()): Pair<List<App>, Map<String, Throwable>> {
        val apps = mutableListOf<App>()
        val errors = linkedMapOf<String, Throwable>()
        for (u in urls) {
            try {
                if (u in already) throw ObtainiumError(Loc.t("App already added (%1\$s)", u))
                val src = getSource(u)
                apps += getApp(src, u, src.allAppSettingItems.defaultValues())
            } catch (t: Throwable) {
                errors[u] = t
            }
        }
        return apps to errors
    }
}
