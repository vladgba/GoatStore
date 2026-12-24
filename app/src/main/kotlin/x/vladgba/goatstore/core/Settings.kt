package x.vladgba.goatstore.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

enum class InstallerMode(val label: String) {
    SYSTEM("System installer"),
    DHIZUKU("Dhizuku (silent)"),
    SHIZUKU("Shizuku (silent)"),
    ROOT("Root (silent)"),
    EXTERNAL("External installer app"),
}

enum class GroupByMode(val label: String) { NONE("None"), CATEGORY("Category"), SOURCE("Source") }
enum class ThemeMode(val label: String) { SYSTEM("Follow system"), LIGHT("Light"), DARK("Dark") }
enum class SortColumn(val label: String) { ADDED("Date added"), NAME_AUTHOR("Name, then author"), AUTHOR_NAME("Author, then name"), RELEASE_DATE("Release date") }
enum class BgGuardMode(val label: String) { NOTHING("No restriction"), CHECKS_ONLY("Only checks"), CHECKS_AND_UPDATES("Checks and updates") }
enum class AppListDensity(val label: String) { STANDARD("Standard"), COMPACT("Compact"), DENSE("Dense") }
enum class ColourSchemeMode(val label: String) { STANDARD("Standard"), VIBRANT("Vibrant"), EXPRESSIVE("Expressive"), MATERIAL_YOU("Material You"), MONOCHROME("Monochrome") }
enum class AppFont(val key: String, val label: String) { MONTSERRAT("montserrat", "Montserrat"), DETECTED_SYSTEM("detectedSystem", "Detected system font"), DEFAULT("flutterDefault", "Android default") }
enum class VerificationShareMode(val key: String, val label: String) { VERIFIED_APPS("verifiedApps", "Verified Apps (if available)"), ANY_APP("anyApp", "Any app (via share sheet)"), NONE("none", "None") }
enum class ActionBannerMode(val label: String) { ALL("All"), UPDATES_ONLY("Updates only"), NONE("None") }

/**
 * Global settings, port of Obtainium's SettingsProvider. Keys match Obtainium
 * so settings can be exported and imported between both apps.
 */
class Settings private constructor(ctx: Context) {
    val prefs: SharedPreferences = ctx.getSharedPreferences("goatstore_settings", Context.MODE_PRIVATE)

    private fun b(k: String, d: Boolean) = prefs.getBoolean(k, d)
    private fun s(k: String, d: String) = prefs.getString(k, d) ?: d
    private fun i(k: String, d: Int) = prefs.getInt(k, d)
    private fun putB(k: String, v: Boolean) = prefs.edit().putBoolean(k, v).apply()
    private fun putS(k: String, v: String) = prefs.edit().putString(k, v).apply()
    private fun putI(k: String, v: Int) = prefs.edit().putInt(k, v).apply()
    private inline fun <reified E : Enum<E>> e(k: String, d: E): E =
        runCatching { enumValueOf<E>(s(k, d.name)) }.getOrDefault(d)

    var installerMode: InstallerMode
        get() = e("installerMode", InstallerMode.SYSTEM)
        set(v) = putS("installerMode", v.name)
    var externalInstallerPackage by str("externalInstallerPackage", "")
    var shizukuPretendToBeGooglePlay by bool("shizukuPretendToBeGooglePlay", false)
    var theme: ThemeMode
        get() = e("theme", ThemeMode.SYSTEM)
        set(v) = putS("theme", v.name)
    var useBlackTheme by bool("useBlackTheme", false)
    var appFont: AppFont
        get() = AppFont.entries.firstOrNull { it.key == s("appFont", "") } ?: if (b("useSystemFont", false)) AppFont.DETECTED_SYSTEM else AppFont.MONTSERRAT
        set(v) = putS("appFont", v.key)
    var highlightTouchTargets by bool("highlightTouchTargets", false)
    var alwaysUsePhoneLayout by bool("alwaysUsePhoneLayout", false)
    var verificationShareMode: VerificationShareMode
        get() = VerificationShareMode.entries.firstOrNull { it.key == s("verificationShareMode", "") }
            ?: if (b("beforeNewInstallsShareToAppVerifier", true)) VerificationShareMode.VERIFIED_APPS else VerificationShareMode.NONE
        set(v) = putS("verificationShareMode", v.key)

    /** Runs once: people who used the old AppVerifier keep sharing with it, now through the share sheet. */
    fun migrateLegacyVerifier(legacyVerifierInstalled: () -> Boolean) {
        if (b("legacyVerifierCheckDone", false)) return
        if (welcomeShown && "verificationShareMode" !in prefs && verificationShareMode != VerificationShareMode.NONE && legacyVerifierInstalled()) {
            verificationShareMode = VerificationShareMode.ANY_APP
        }
        putB("legacyVerifierCheckDone", true)
    }
    var removeDialogRemoveEntryDefault by bool("removeDialogRemoveEntryDefault", true)
    var removeDialogUninstallDefault by bool("removeDialogUninstallDefault", false)
    var useAndroidCertStore by bool("useAndroidCertStore", true)
    var googleVerificationWarningShown by bool("googleVerificationWarningShown", false)
    var dclWarningShown by bool("dclWarningShown", false)
    var forcedLocale by str("forcedLocale", "")
    /** Stored as the enum index like Obtainium; falls back to the legacy useMaterialYou toggle. */
    var colourSchemeMode: ColourSchemeMode
        get() = if (prefs.contains("colourSchemeMode")) ColourSchemeMode.entries.getOrElse(runCatching { prefs.getInt("colourSchemeMode", 0) }.getOrDefault(0)) { ColourSchemeMode.STANDARD }
        else if (useMaterialYou) ColourSchemeMode.MATERIAL_YOU else ColourSchemeMode.STANDARD
        set(v) { putI("colourSchemeMode", v.ordinal); useMaterialYou = v == ColourSchemeMode.MATERIAL_YOU }
    var useMaterialYou by bool("useMaterialYou", true)
    var themeColor by int("themeColor", 0xFF6438B5.toInt())
    var appListDensity: AppListDensity
        get() = e("appListDensity", AppListDensity.STANDARD)
        set(v) = putS("appListDensity", v.name)
    var actionBannerMode: ActionBannerMode
        get() = e("actionBannerMode", ActionBannerMode.ALL)
        set(v) = putS("actionBannerMode", v.name)
    var updateIntervalMinutes by int("updateInterval", 360)
    var enableBackgroundUpdates by bool("enableBackgroundUpdates", true)
    var bgUpdatesOnWiFiOnly: BgGuardMode
        get() = e("bgGuardOnWiFi", BgGuardMode.NOTHING)
        set(v) = putS("bgGuardOnWiFi", v.name)
    var bgUpdatesWhileChargingOnly: BgGuardMode
        get() = e("bgGuardWhileCharging", BgGuardMode.NOTHING)
        set(v) = putS("bgGuardWhileCharging", v.name)
    var checkOnStart by bool("checkOnStart", false)
    var checkUpdateOnDetailPage by bool("checkUpdateOnDetailPage", true)
    var sortColumn: SortColumn
        get() = e("sortColumn", SortColumn.NAME_AUTHOR)
        set(v) = putS("sortColumn", v.name)
    var sortAscending by bool("sortAscending", true)
    var groupBy: GroupByMode
        get() = e("groupBy", GroupByMode.NONE)
        set(v) = putS("groupBy", v.name)
    var collapseGroupsOnStartup by bool("collapseGroupsOnStartup", false)
    var pinUpdates by bool("pinUpdates", true)
    var buryNonInstalled by bool("buryNonInstalled", false)
    var showAppWebpage by bool("showAppWebpage", false)
    var hideTrackOnlyWarning by bool("hideTrackOnlyWarning", false)
    var hideAPKOriginWarning by bool("hideAPKOriginWarning", false)
    var hideDowngrades by bool("hideDowngrades", true)
    var showAppDowngradeError by bool("showAppDowngradeError", true)
    var includePrereleasesByDefault by bool("includePrereleasesByDefault", false)
    var removeOnExternalUninstall by bool("removeOnExternalUninstall", false)
    var checkSystemDisabledApps by bool("checkSystemDisabledApps", true)
    var onlyCheckInstalledOrTrackOnlyApps by bool("onlyCheckInstalledOrTrackOnlyApps", false)
    var parallelDownloads by bool("parallelDownloads", false)
    var skipBulkUpdateConfirmation by bool("skipBulkUpdateConfirmation", false)
    var allowAddingAppsWithoutCheck by bool("allowAddingAppsWithoutCheck", false)
    var disableSwipeActions by bool("disableSwipeActions", false)
    var useRefreshButton by bool("useRefreshButton", false)
    var tactileFeedbackEnabled by bool("tactileFeedbackEnabled", true)
    var enableCertificatePinning by bool("enableCertificatePinning", false)
    var verifySigningCertHashes by bool("verifySigningCertHashes", true)
    var exportSettings by bool("exportSettings", true)
    var exportInstalledOnly by bool("exportInstalledOnly", false)
    var autoExportOnChanges by bool("autoExportOnChanges", false)
    var autoExportFileName by str("autoExportFileName", "goatstore-export.json")
    var exportDirUri by str("exportDirUri", "")
    var globalApkFilterRegEx by str("globalApkFilterRegEx", "")
    var globalVersionExtractionRegEx by str("globalVersionExtractionRegEx", "")
    var globalMatchGroupToUse by str("globalMatchGroupToUse", "")
    var minimumUpdateAgeDays by int("minimumUpdateAgeDays", 0)
    var updateHealthStaleReleaseDays by int("updateHealthStaleReleaseDays", 0)
    var updateHealthStaleVersionDays by int("updateHealthStaleVersionDays", 0)
    var updateHealthFailedChecksCount by int("updateHealthFailedChecksCount", 0)
    var updateHealthFilteredReleasesCount by int("updateHealthFilteredReleasesCount", 0)
    var updateHealthArchivedEnabled by bool("updateHealthArchivedEnabled", true)
    var updateHealthMissingCertHashEnabled by bool("updateHealthMissingCertHashEnabled", false)
    var updateHealthMultipleApksEnabled by bool("updateHealthMultipleApksEnabled", false)
    var updateHealthHideNonInstalled by bool("updateHealthHideNonInstalled", false)
    var showUpdateHealthIndicator by bool("showUpdateHealthIndicator", true)
    var welcomeShown by bool("welcomeShown", false)
    var searchDeselected by str("searchDeselected", "")

    var categories: Map<String, Int>
        get() = runCatching { jsonToMap(JSONObject(s("categories", "{}"))).mapValues { (it.value as Number).toInt() } }.getOrDefault(emptyMap())
        set(v) = putS("categories", mapToJson(v).toString())
    var categoriesExcludedFromChecks: Set<String>
        get() = prefs.getStringSet("categoriesExcludedFromChecks", emptySet()) ?: emptySet()
        set(v) = prefs.edit().putStringSet("categoriesExcludedFromChecks", v).apply()

    /** Source-level config values (GitHub token, GitLab token, etc). */
    fun getSettingString(key: String): String = s("src_$key", "")
    fun setSettingString(key: String, v: String) = putS("src_$key", v)
    fun getSettingBool(key: String): Boolean = b("src_$key", false)
    fun setSettingBool(key: String, v: Boolean) = putB("src_$key", v)

    fun exportAll(): JSONObject = JSONObject().apply {
        prefs.all.forEach { (k, v) ->
            if (k.contains("token", true) || k.contains("password", true) || k == "exportDirUri") return@forEach
            when (v) {
                is Set<*> -> put(k, org.json.JSONArray(v.toList()))
                else -> put(k, v)
            }
        }
    }

    fun importAll(o: JSONObject) {
        val ed = prefs.edit()
        o.keys().forEach { k ->
            when (val v = o.get(k)) {
                is Boolean -> ed.putBoolean(k, v)
                is Int -> ed.putInt(k, v)
                is Long -> ed.putLong(k, v)
                is Number -> ed.putInt(k, v.toInt())
                is String -> ed.putString(k, v)
                is org.json.JSONArray -> ed.putStringSet(k, List(v.length()) { v.optString(it) }.toSet())
            }
        }
        ed.apply()
    }

    private fun bool(k: String, d: Boolean) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = b(k, d)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) = putB(k, value)
    }
    private fun str(k: String, d: String) = object : kotlin.properties.ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = s(k, d)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String) = putS(k, value)
    }
    private fun int(k: String, d: Int) = object : kotlin.properties.ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = runCatching { i(k, d) }.getOrDefault(d)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Int) = putI(k, value)
    }

    companion object {
        @Volatile private var inst: Settings? = null
        fun get(ctx: Context): Settings = inst ?: synchronized(this) {
            inst ?: Settings(ctx.applicationContext).also { inst = it }
        }
        /** Available after Application.onCreate. */
        lateinit var current: Settings
    }
}

enum class UpdateHealthReason(val label: String) {
    STALE_RELEASE("Latest release is old"),
    STALE_VERSION("Version has not changed for a long time"),
    FAILED_CHECKS("Update checks keep failing"),
    ARCHIVED("Source repository is archived"),
    FILTERED_RELEASES("Newer releases are being filtered out"),
    MISSING_CERT_HASH("No expected signing certificate hash is set"),
    MULTIPLE_APKS("More than one APK is left after the filters, so background updates may pick the wrong one"),
}

object UpdateHealth {
    private fun threshold(override: Any?, global: Int): Int? {
        if (override is String && override.isNotEmpty()) {
            if (override == "off") return null
            override.toIntOrNull()?.let { return if (it < 1) null else it }
        }
        return if (global < 1) null else global
    }

    fun reasons(app: App, s: Settings, now: Long = System.currentTimeMillis()): List<UpdateHealthReason> {
        if (app.disabled || app.hasPendingRepoRename || !app.updateHealthEnabled ||
            (app.updateHealthDismissedVersion != null && app.updateHealthDismissedVersion == app.latestVersion)
        ) return emptyList()
        val a = app.additionalSettings
        val day = 86_400_000L
        val out = mutableListOf<UpdateHealthReason>()
        threshold(a["updateHealthStaleRelease"], s.updateHealthStaleReleaseDays)?.let { d ->
            if (app.releaseDate != null && (now - app.releaseDate) / day >= d) out += UpdateHealthReason.STALE_RELEASE
        }
        threshold(a["updateHealthStaleVersion"], s.updateHealthStaleVersionDays)?.let { d ->
            if (app.latestVersionChangedAt != null && (now - app.latestVersionChangedAt) / day >= d) out += UpdateHealthReason.STALE_VERSION
        }
        threshold(a["updateHealthFailedChecks"], s.updateHealthFailedChecksCount)?.let { c ->
            if (app.consecutiveFailedChecks >= c) out += UpdateHealthReason.FAILED_CHECKS
        }
        fun enabled(key: String, global: Boolean) = when (a[key]) { "off" -> false; "on" -> true; else -> global }
        if (enabled("updateHealthArchived", s.updateHealthArchivedEnabled) && app.isArchived == true) out += UpdateHealthReason.ARCHIVED
        threshold(a["updateHealthFilteredReleases"], s.updateHealthFilteredReleasesCount)?.let { c ->
            if ((app.newerReleasesFilteredOut ?: -1) >= c) out += UpdateHealthReason.FILTERED_RELEASES
        }
        if (!app.trackOnly) {
            if (enabled("updateHealthMissingCertHash", s.updateHealthMissingCertHashEnabled) && app.settings.str("allowedSigningCertHashes").isBlank()) out += UpdateHealthReason.MISSING_CERT_HASH
            if (enabled("updateHealthMultipleApks", s.updateHealthMultipleApksEnabled) && app.apkUrls.count { it.second != "placeholder" } > 1) out += UpdateHealthReason.MULTIPLE_APKS
        }
        return out
    }

    /** Not-installed apps can be left out of the Update health page. */
    fun isHidden(app: App, s: Settings) = s.updateHealthHideNonInstalled && app.installedVersion == null

    fun formItems(): List<FormItem> {
        val onOff = listOf("" to "Use global default", "on" to "On", "off" to "Off")
        val days = listOf("" to "Use global default", "off" to "Off") + listOf(30, 60, 90, 180, 365, 730).map { it.toString() to Loc.plural("day", it) }
        val counts = listOf("" to "Use global default", "off" to "Off") + listOf(1, 2, 3, 5, 8, 10, 15, 20).map { it.toString() to "$it" }
        return listOf(
            FormDropdown("updateHealthStaleRelease", "Warn when the latest release is older than", days, ""),
            FormDropdown("updateHealthStaleVersion", "Warn when the version has not changed for", days, ""),
            FormDropdown("updateHealthFailedChecks", "Warn after consecutive failed checks", counts, ""),
            FormDropdown("updateHealthArchived", "Warn when the repository is archived", onOff, ""),
            FormDropdown("updateHealthFilteredReleases", "Warn when newer releases are filtered out", counts, ""),
            FormDropdown("updateHealthMissingCertHash", "Update health - no expected certificate hash", onOff, ""),
            FormDropdown("updateHealthMultipleApks", "Update health - more than one APK", onOff, ""),
        )
    }
}
