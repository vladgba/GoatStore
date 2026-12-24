package x.vladgba.goatstore.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import x.vladgba.goatstore.installer.RootShell
import x.vladgba.goatstore.installer.SilentInstaller
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

data class InstalledInfo(val versionName: String?, val versionCode: Long, val certHashes: Set<String>, val enabled: Boolean)

/** Port of Obtainium's AppsProvider: storage, install status, checks, downloads and installs. */
class AppsRepository private constructor(private val ctx: Context) {
    private val dir = File(ctx.filesDir, "app_data").apply { mkdirs() }
    private val settings = Settings.get(ctx)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _apps = MutableStateFlow<Map<String, App>>(emptyMap())
    val apps: StateFlow<Map<String, App>> = _apps.asStateFlow()

    /** Download progress per app id, 0..100, or -1 for indeterminate. */
    private val _progress = MutableStateFlow<Map<String, Int>>(emptyMap())
    val progress: StateFlow<Map<String, Int>> = _progress.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    init { loadApps() }

    fun loadApps() {
        val out = linkedMapOf<String, App>()
        dir.listFiles { f -> f.name.endsWith(".json") }?.forEach { f ->
            runCatching { App.fromJson(JSONObject(f.readText())) }
                .onSuccess { out[it.id] = it }
                .onFailure { Logs.error("Failed to load ${f.name}: ${it.message}") }
        }
        migrateLegacy(out)
        _apps.value = out.mapValues { (_, a) -> reconcile(a) ?: a }
        out.values.forEach { a -> _apps.value[a.id]?.takeIf { it != a }?.let { writeApp(it) } }
    }

    /** Migrates GoatStore 1.x tracked apps stored in SharedPreferences. */
    private fun migrateLegacy(out: MutableMap<String, App>) {
        val prefs = ctx.getSharedPreferences("goatstore_prefs", Context.MODE_PRIVATE)
        val json = prefs.getString("tracked_apps", null) ?: return
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("sourceUrl")
                val pkg = o.optString("packageName")
                val src = runCatching { SourceProvider.getSource(url) }.getOrNull() ?: continue
                val s = src.allAppSettingItems.defaultValues().toMutableMap()
                o.optString("apkRegex").takeIf { it.isNotBlank() }?.let { s["apkFilterRegEx"] = it }
                if (src is x.vladgba.goatstore.core.sources.FDroidRepo) s["appIdOrName"] = pkg
                val id = pkg.ifBlank { SourceProvider.generateTempId(url, s) }
                if (id in out) continue
                val app = App(
                    id = id, url = runCatching { src.standardizeUrl(url) }.getOrDefault(url), author = src.name,
                    name = o.optString("name"), latestVersion = o.optString("latestVersion").ifEmpty { "Unknown" },
                    apkUrls = o.optString("latestApkUrl").takeIf { it.isNotBlank() }?.let { listOf(it.substringAfterLast('/') to it) } ?: emptyList(),
                    additionalSettings = s, iconUrl = o.optString("iconUrl").ifEmpty { null },
                    changeLog = o.optString("releaseNotes").ifEmpty { null },
                )
                out[id] = app
                writeApp(app)
            }
            prefs.edit().remove("tracked_apps").apply()
        }
    }

    private fun writeApp(app: App) {
        require(Regex("^[A-Za-z0-9._-]+$").matches(app.id)) { "Unsafe app id: ${app.id}" }
        val f = File(dir, "${app.id}.json")
        val tmp = File(dir, "${app.id}.json.${System.nanoTime()}.tmp")
        tmp.writeText(app.toJson().toString())
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    fun saveApps(list: List<App>, onlyIfExists: Boolean = false) {
        val cur = _apps.value.toMutableMap()
        for (a in list) {
            if (onlyIfExists && a.id !in cur) continue
            val r = reconcile(a) ?: a
            writeApp(r)
            cur[r.id] = r
        }
        _apps.value = cur
        if (settings.autoExportOnChanges) scope.launch { runCatching { autoExport() } }
    }

    fun removeApps(ids: Collection<String>) {
        val cur = _apps.value.toMutableMap()
        ids.forEach { File(dir, "$it.json").delete(); cur.remove(it) }
        _apps.value = cur
        if (settings.autoExportOnChanges) scope.launch { runCatching { autoExport() } }
    }

    /** Changing an app id (temp id replaced by real package name). */
    private fun replaceId(old: App, newId: String): App {
        File(dir, "${old.id}.json").delete()
        _apps.update { it - old.id }
        return old.copy(id = newId)
    }

    // ---------- install status ----------

    fun installedInfo(pkg: String): InstalledInfo? = runCatching {
        val pm = ctx.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val pi: PackageInfo = if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageInfo(pkg, flags)
        val enabled = pi.applicationInfo?.enabled ?: true
        InstalledInfo(pi.versionName, if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong(), certHashes(pi), enabled)
    }.getOrNull()

    private fun certHashes(pi: PackageInfo?): Set<String> {
        if (pi == null) return emptySet()
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = pi.signingInfo ?: return emptySet()
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else @Suppress("DEPRECATION") pi.signatures
        return sigs?.map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(":") { "%02X".format(it) } }?.toSet() ?: emptySet()
    }

    private fun realInstalledVersion(app: App, info: InstalledInfo?): String? {
        if (info == null) return null
        return if (VersionPlan.usesVersionCode(app.additionalSettings)) info.versionCode.toString() else info.versionName?.trim()
    }

    private fun sourceOf(app: App): AppSource? = runCatching { SourceProvider.getSource(app.url, app.overrideSource) }.getOrNull()

    fun isVersionDetectionPossible(app: App, info: InstalledInfo? = installedInfo(app.id)): Boolean {
        val src = sourceOf(app) ?: return false
        val plan = VersionPlan.resolve(src.versionCapabilities, app.additionalSettings)
        if (!plan.matchingAvailable) return false
        // A pseudo-version can't be compared. Before the first check with the new settings it is not known yet.
        val pseudo = app.additionalSettings[VersionKeys.LATEST_IS_PSEUDO]?.let { app.settings.bool(VersionKeys.LATEST_IS_PSEUDO) }
        if (src.versionCapabilities.html && plan.source != VersionSource.REGEX && pseudo == true) return false
        return VersionService.versionDetectionPossible(
            app.trackOnly, false, src.versionDetectionDisallowed,
            realInstalledVersion(app, info), app.installedVersion, app.latestVersion,
            app.settings.bool("naiveStandardVersionDetection") || src.naiveStandardVersionDetection,
        )
    }

    /** Reconciles stored installedVersion with the real one. Returns changed app or null. */
    fun reconcile(input: App, info: InstalledInfo? = if (input.isTempId) null else installedInfo(input.id)): App? {
        var app = input
        var modded = false
        val src = sourceOf(app)
        val detection = src != null && VersionPlan.resolve(src.versionCapabilities, app.additionalSettings).matchingEnabled
        val naive = app.settings.bool("naiveStandardVersionDetection") || (src?.naiveStandardVersionDetection ?: false)
        val real = realInstalledVersion(app, info)
        if (info == null && app.installedVersion != null && !app.trackOnly) {
            app = app.copy(installedVersion = null); modded = true
        } else if (real != null && app.installedVersion == null) {
            app = app.copy(installedVersion = real); modded = true
        }
        val corrected = VersionService.reconcileTrackedVersion(app.installedVersion, real, app.latestVersion, detection, naive)
        if (corrected != null && corrected != app.installedVersion) { app = app.copy(installedVersion = corrected); modded = true }
        if (info != null && detection && !isVersionDetectionPossible(app, info)) {
            app = app.copy(additionalSettings = VersionPlan.withNotice(VersionPlan.withMatch(app.additionalSettings, InstalledVersionMatch.OFF), VersionKeys.DETECTION, "versionFormatMismatch"))
            modded = true
            Logs.info("Could not reconcile version formats for ${app.id}")
        }
        return if (modded) app else null
    }

    fun refreshInstallStatus() {
        val changed = _apps.value.values.mapNotNull { reconcile(it) }
        if (changed.isNotEmpty()) saveApps(changed)
        if (settings.removeOnExternalUninstall) {
            val gone = _apps.value.values.filter { !it.trackOnly && !it.isTempId && it.installedVersion == null && installedInfo(it.id) == null && it.lastUpdateCheck != null && it.settings.bool("wasInstalled") }
            if (gone.isNotEmpty()) removeApps(gone.map { it.id })
        }
    }

    fun onPackageChanged(pkg: String) {
        _apps.value[pkg]?.let { a -> reconcile(a)?.let { saveApps(listOf(it)) } }
    }

    fun canSkipLatest(app: App) = VersionService.canSkip(app, settings.hideDowngrades)

    fun toggleSkipLatest(app: App) = saveApps(listOf(app.copy(skippedVersion = if (app.isLatestSkipped) null else app.latestVersion)))

    /** Saves edited per-app settings and refreshes the app, keeping the installed version consistent with the new version source. */
    suspend fun applyEditedSettings(id: String, url: String, values: Map<String, Any?>) {
        val app = _apps.value[id] ?: return
        val src = SourceProvider.getSource(url, app.overrideSource)
        val caps = src.versionCapabilities
        val new = VersionPlan.normalizeEdited(app.additionalSettings + values, caps)
        val oldDate = VersionPlan.sourceOf(caps, app.additionalSettings) == VersionSource.RELEASE_DATE
        val newDate = VersionPlan.sourceOf(caps, new) == VersionSource.RELEASE_DATE
        var edited = app.copy(additionalSettings = new, url = url)
        if (newDate && !oldDate && app.releaseDate != null) {
            val v = (app.releaseDate * 1000).toString()
            edited = edited.copy(latestVersion = v, installedVersion = if (app.installedVersion == app.latestVersion) v else app.installedVersion)
        } else if (oldDate && !newDate) edited = edited.copy(installedVersion = installedInfo(id)?.versionName ?: app.installedVersion)
        // Start from the version on the device: an old pseudo-version can't be compared and would turn matching off again.
        if (VersionPlan.matchOf(app.additionalSettings) == InstalledVersionMatch.OFF && VersionPlan.resolve(caps, new).matchingEnabled) {
            realInstalledVersion(edited, installedInfo(id))?.let { edited = edited.copy(installedVersion = it) }
        }
        saveApps(listOf(edited))
        checkUpdate(id)
    }

    /** Answers a notice about a version setting that was turned off automatically. */
    suspend fun answerVersionNotice(id: String, setting: String, retry: Boolean) {
        val app = _apps.value[id] ?: return
        val caps = (sourceOf(app) ?: return).versionCapabilities
        var s = VersionPlan.withoutNotice(app.additionalSettings, setting)
        if (setting == VersionKeys.EXTRACT_FROM_APK) {
            s = VersionPlan.withSource(s, if (retry) VersionSource.APK else VersionSource.PSEUDO, caps)
            if (!retry) s = VersionPlan.withoutNotice(s, VersionKeys.DETECTION)
        }
        saveApps(listOf(app.copy(additionalSettings = s)))
        if (retry) checkUpdate(id)
    }

    fun isUpdateable(app: App) = VersionService.isUpdateable(app, settings.hideDowngrades)

    // ---------- update checks ----------

    suspend fun checkUpdate(id: String): App? = withContext(Dispatchers.IO) {
        val app = _apps.value[id] ?: return@withContext null
        try {
            var fresh = SourceProvider.getAppForExisting(app)
            if (fresh.id != app.id) fresh = fresh.copy(id = app.id)
            val minAge = SourceProvider.effectiveMinAgeDays(fresh.additionalSettings)
            if (fresh.latestVersion != app.latestVersion && SourceProvider.isReleaseTooYoung(fresh.releaseDate, minAge)) {
                Logs.info("${app.finalName}: ${fresh.latestVersion} is younger than $minAge days, deferring")
                fresh = app.copy(lastUpdateCheck = System.currentTimeMillis(), lastError = null)
            } else fresh = fresh.copy(lastError = null)
            saveApps(listOf(fresh))
            _apps.value[id]
        } catch (t: Throwable) {
            val counts = t !is RateLimitError && t !is MinUpdateAgeError && t !is java.net.SocketException &&
                t !is java.net.UnknownHostException && t !is java.net.SocketTimeoutException && t !is javax.net.ssl.SSLHandshakeException
            saveApps(listOf(app.copy(lastUpdateCheck = System.currentTimeMillis(), lastError = t.message ?: t.javaClass.simpleName, consecutiveFailedChecks = app.consecutiveFailedChecks + if (counts) 1 else 0)))
            Logs.error("Check failed for ${app.finalName}: ${t.message}")
            throw t
        }
    }

    /** Returns map of id to error for failed checks. */
    suspend fun checkUpdates(ids: Collection<String>? = null, background: Boolean = false): Map<String, Throwable> = withContext(Dispatchers.IO) {
        _checking.value = true
        val errors = java.util.concurrent.ConcurrentHashMap<String, Throwable>()
        try {
            val excluded = settings.categoriesExcludedFromChecks
            val targets = (ids?.mapNotNull { _apps.value[it] } ?: _apps.value.values.toList()).filter { a ->
                !a.disabled && (ids != null || settings.checkSystemDisabledApps || installedInfo(a.id)?.enabled != false) && (ids != null || a.categories.none { it in excluded }) &&
                    (!settings.onlyCheckInstalledOrTrackOnlyApps || a.installedVersion != null || a.trackOnly) &&
                    (!background || !(a.settings.bool("exemptFromBackgroundUpdates") && false))
            }
            targets.groupBy { a -> runCatching { SourceProvider.getSource(a.url, a.overrideSource) }.getOrNull() }
                .forEach { (src, l) -> if (src != null) runCatching { src.prefetchUpdateInfo(l) } }
            val sem = Semaphore(4)
            withContext(UpdateRequestCache.batch()) {
                targets.map { a ->
                    async { sem.withPermit { runCatching { checkUpdate(a.id) }.onFailure { errors[a.id] = it } } }
                }.awaitAll()
            }
        } finally { _checking.value = false }
        errors
    }

    // ---------- download & install ----------

    private fun setProgress(id: String, p: Int?) = _progress.update { if (p == null) it - id else it + (id to p) }

    suspend fun downloadApk(id: String, apkIndex: Int? = null): File = withContext(Dispatchers.IO) {
        var app = _apps.value[id] ?: error("Unknown app $id")
        if (app.settings.bool("refreshBeforeDownload") || app.hasPlaceholderApks) app = checkUpdate(id) ?: app
        val apk = (apkIndex?.let { app.apkUrls.getOrNull(it) } ?: app.preferredApk) ?: throw NoApkError()
        val src = SourceProvider.getSource(app.url, app.overrideSource)
        val url = src.assetUrlPrefetchModifier(apk.second, app.url, src.mergedSettings(app.additionalSettings))
        val headers = src.requestHeaders(src.mergedSettings(app.additionalSettings), url, forApkDownload = true)
        val cacheDir = File(ctx.cacheDir, "downloads").apply { mkdirs() }
        val safeName = apk.first.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifEmpty { "app.apk" }
        val out = File(cacheDir, "${app.id}-${app.latestVersion.hashCode()}-$safeName")
        setProgress(id, -1)
        try {
            val trusted = src.trustedApkHosts.any { runCatching { java.net.URI(url).host.endsWith(it) }.getOrDefault(false) }
            Http.download(url, out, headers, app.settings.bool("allowInsecure") || src.allowInsecureRedirects || trusted) { done, total ->
                setProgress(id, if (total > 0) ((done * 100) / total).toInt() else -1)
            }
            Logs.info("Downloaded ${app.finalName} ${app.latestVersion}")
            out
        } catch (t: Throwable) {
            out.delete(); throw t
        } finally { setProgress(id, null) }
    }

    private fun archivePackageInfo(file: File): PackageInfo? {
        val pm = ctx.packageManager
        val target = if (file.name.lowercase().endsWith(".apk")) file else runCatching {
            ZipFile(file).use { z ->
                val e = z.entries().asSequence().filter { it.name.endsWith(".apk") }
                    .sortedWith(compareBy({ !it.name.contains("base", true) }, { -it.size })).firstOrNull() ?: return null
                File(ctx.cacheDir, "probe-${System.nanoTime()}.apk").also { o -> z.getInputStream(e).use { i -> o.outputStream().use { i.copyTo(it) } } }
            }
        }.getOrNull() ?: return null
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val pi = if (Build.VERSION.SDK_INT >= 33) pm.getPackageArchiveInfo(target.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageArchiveInfo(target.path, flags)
        if (target != file) target.delete()
        return pi
    }

    /** Downloads (if needed) and installs. Returns final app state. */
    suspend fun downloadAndInstall(id: String, apkIndex: Int? = null, background: Boolean = false): App = withContext(Dispatchers.IO) {
        var app = _apps.value[id] ?: error("Unknown app $id")
        if (app.trackOnly) error("${app.finalName} is track-only")
        if (background && SilentInstaller.isInUse(ctx, installMode(app), app.id)) throw UpdateHeldError(app.finalName)
        val file = downloadApk(id, apkIndex)
        app = _apps.value[id] ?: app
        try {
            val pi = archivePackageInfo(file)
            if (pi != null) {
                if (pi.packageName != app.id) {
                    if (app.isTempId || app.allowIdChange) {
                        app = replaceId(app, pi.packageName).copy(allowIdChange = false)
                    } else throw IdChangedError(pi.packageName)
                }
                val installed = installedInfo(app.id)
                val newCode = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
                if (installed != null && newCode < installed.versionCode && settings.showAppDowngradeError) throw DowngradeError()
                val allowed = app.settings.str("allowedSigningCertHashes").split(',', ' ', '\n').map { it.trim().uppercase().replace(":", "") }.filter { it.isNotEmpty() }.toSet()
                val newHashes = certHashes(pi).map { it.replace(":", "") }.toSet()
                if (allowed.isNotEmpty() && newHashes.isNotEmpty() && newHashes.none { it in allowed }) {
                    throw ObtainiumError(Loc.t("Signing certificate of the downloaded APK is not in the allowed list"))
                }
                if (settings.verifySigningCertHashes && installed != null && installed.certHashes.isNotEmpty() && newHashes.isNotEmpty() &&
                    installed.certHashes.map { it.replace(":", "") }.toSet().intersect(newHashes).isEmpty()
                ) throw ObtainiumError(Loc.t("Signing certificate differs from the installed app; the update would fail"))
            }
            val mode = installMode(app)
            if (background && mode == InstallerMode.SYSTEM && Build.VERSION.SDK_INT < 31) throw ObtainiumError(Loc.t("Background install needs a silent installer"))
            if (!background && installedInfo(app.id) == null) shareForVerification(file)
            val res = SilentInstaller.installFile(
                ctx, file, mode, app.settings.str("zippedApkFilterRegEx"),
                app.settings.bool("shizukuPretendToBeGooglePlay") || settings.shizukuPretendToBeGooglePlay,
                if (app.settings.bool("shizukuPretendToBeGalaxyStore")) "com.sec.android.app.samsungapps" else null,
                backgroundUpdateOf = app.id.takeIf { background },
            )
            res.getOrThrow()
            if (mode != InstallerMode.EXTERNAL) {
                val info = installedInfo(app.id)
                app = app.copy(
                    installedVersion = if (info != null) app.latestVersion else app.installedVersion,
                    additionalSettings = app.additionalSettings + ("wasInstalled" to true),
                )
                Logs.info("Installed ${app.finalName} ${app.latestVersion}")
            }
            saveApps(listOf(app))
            app
        } finally {
            if (installMode(app) != InstallerMode.EXTERNAL) file.delete()
        }
    }

    /** Lets the user verify a freshly downloaded APK in another app before a new install; suspends until they return. */
    private suspend fun shareForVerification(file: File) {
        val mode = settings.verificationShareMode
        val pkg = when (mode) {
            VerificationShareMode.NONE -> return
            VerificationShareMode.ANY_APP -> null
            VerificationShareMode.VERIFIED_APPS ->
                listOf("org.privacyguides.verifiedapps", "org.privacyguides.verifiedapps.play").firstOrNull { installedInfo(it) != null } ?: return
        }
        runCatching {
            val shared = File(ctx.cacheDir, "shared").apply { mkdirs() }
            val target = File(shared, file.name).also { file.copyTo(it, overwrite = true) }
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", target)
            val mime = "application/vnd.android.package-archive"
            val intent = if (pkg != null) Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).setPackage(pkg)
            else Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(ctx, Loc.t("Check the app, then return to GoatStore to install it."), android.widget.Toast.LENGTH_LONG).show()
                ctx.startActivity(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            // Wait for the verifier to come to the front, then for the user to return to GoatStore.
            withTimeoutOrNull(5_000) { while (AppContext.foreground) delay(100) }
            if (!AppContext.foreground) withTimeoutOrNull(10 * 60_000L) { while (!AppContext.foreground) delay(300) }
        }.onFailure { Logs.info("Could not share to verifier: ${it.message}") }
    }

    /** Whether [app] can be updated without asking the user. The system installer only allows it for apps GoatStore installed itself. */
    fun canUpdateSilently(app: App): Boolean = when (installMode(app)) {
        InstallerMode.EXTERNAL -> false
        InstallerMode.SYSTEM -> Build.VERSION.SDK_INT >= 31 &&
            runCatching { ctx.packageManager.getInstallSourceInfo(app.id).installingPackageName }.getOrNull() == ctx.packageName
        else -> true
    }

    fun installMode(app: App) = app.settings.strOrNull("installerMode")?.let { runCatching { InstallerMode.valueOf(it.uppercase()) }.getOrNull() } ?: settings.installerMode

    suspend fun downloadAndInstallMany(ids: List<String>, background: Boolean = false): Map<String, Throwable> = coroutineScopeIO {
        val errors = java.util.concurrent.ConcurrentHashMap<String, Throwable>()
        if (settings.parallelDownloads) {
            ids.map { id -> async { runCatching { downloadAndInstall(id, background = background) }.onFailure { errors[id] = it } } }.awaitAll()
        } else ids.forEach { id -> runCatching { downloadAndInstall(id, background = background) }.onFailure { errors[id] = it; Logs.error("Install failed for $id: ${it.message}") } }
        errors
    }

    private suspend fun <T> coroutineScopeIO(block: suspend CoroutineScope.() -> T): T = withContext(Dispatchers.IO) { block() }

    fun markUpdated(ids: Collection<String>, updated: Boolean = true) {
        saveApps(ids.mapNotNull { _apps.value[it] }.map { it.copy(installedVersion = if (updated) it.latestVersion else null) })
    }

    fun uninstall(id: String) {
        if (installMode(_apps.value[id] ?: return) == InstallerMode.ROOT) { RootShell.uninstall(id); onPackageChanged(id); return }
        ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$id")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun launch(id: String): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(id) ?: return false
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true
    }

    // ---------- import / export ----------

    fun exportJson(onlyInstalled: Boolean = settings.exportInstalledOnly, includeSettings: Boolean = settings.exportSettings): JSONObject {
        val arr = JSONArray()
        _apps.value.values.filter { !onlyInstalled || it.installedVersion != null }.forEach { arr.put(it.toJson()) }
        return JSONObject().apply {
            put("apps", arr)
            if (includeSettings) put("settings", settings.exportAll())
        }
    }

    /** Imports Obtainium or GoatStore exports. Returns (imported count, settings imported). */
    fun importJson(text: String, overwriteSettings: Boolean = true): Pair<Int, Boolean> {
        val trimmed = text.trim()
        val (appsArr, settingsObj) = if (trimmed.startsWith("[")) JSONArray(trimmed) to null else {
            val o = JSONObject(trimmed)
            (o.optJSONArray("apps") ?: JSONArray()) to o.optJSONObject("settings")
        }
        val list = (0 until appsArr.length()).mapNotNull { i ->
            runCatching { App.fromJson(appsArr.getJSONObject(i)) }.onFailure { Logs.error("Import entry $i failed: ${it.message}") }.getOrNull()
        }.map { a -> _apps.value[a.id]?.let { ex -> a.copy(installedVersion = ex.installedVersion) } ?: if (a.trackOnly || a.isVersionPseudo || VersionPlan.matchOf(a.additionalSettings) == InstalledVersionMatch.OFF) a else a.copy(installedVersion = null) }
        saveApps(list)
        if (settingsObj != null && overwriteSettings) settings.importAll(settingsObj)
        return list.size to (settingsObj != null && overwriteSettings)
    }

    fun autoExport() {
        val uriStr = settings.exportDirUri.ifEmpty { return }
        val tree = DocumentFile.fromTreeUri(ctx, Uri.parse(uriStr)) ?: return
        val name = settings.autoExportFileName.ifEmpty { "goatstore-export.json" }
        val f = tree.findFile(name) ?: tree.createFile("application/json", name.removeSuffix(".json")) ?: return
        ctx.contentResolver.openOutputStream(f.uri, "wt")?.use { it.write(exportJson().toString(2).toByteArray()) }
        Logs.info("Auto-exported ${_apps.value.size} apps")
    }

    companion object {
        @Volatile private var inst: AppsRepository? = null
        fun get(ctx: Context): AppsRepository = inst ?: synchronized(this) {
            inst ?: AppsRepository(ctx.applicationContext).also { inst = it }
        }
    }
}

/** Simple persisted log, port of Obtainium's log page backend. */
object Logs {
    private var file: File? = null
    private const val MAX = 2000
    fun init(ctx: Context) { file = File(ctx.filesDir, "logs.txt") }
    @Synchronized private fun write(level: String, msg: String) {
        val f = file ?: return
        val line = "${System.currentTimeMillis()}\t$level\t${msg.replace('\n', ' ')}\n"
        f.appendText(line)
        if (f.length() > 512 * 1024) f.writeText(f.readLines().takeLast(MAX).joinToString("\n", postfix = "\n"))
    }
    fun info(m: String) = write("INFO", m)
    fun warn(m: String) = write("WARN", m)
    fun error(m: String) = write("ERROR", m)
    data class Entry(val time: Long, val level: String, val message: String)
    fun read(sinceMs: Long = 0): List<Entry> = file?.takeIf { it.exists() }?.readLines()?.mapNotNull { l ->
        val p = l.split('\t', limit = 3); if (p.size < 3) null else Entry(p[0].toLongOrNull() ?: 0, p[1], p[2])
    }?.filter { it.time >= sinceMs }?.reversed() ?: emptyList()
    fun clear() { file?.writeText("") }
}
