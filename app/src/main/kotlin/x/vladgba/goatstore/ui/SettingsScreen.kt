package x.vladgba.goatstore.ui

import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import x.vladgba.goatstore.core.ActionBannerMode
import x.vladgba.goatstore.core.AppFont
import x.vladgba.goatstore.core.AppListDensity
import x.vladgba.goatstore.core.BgGuardMode
import x.vladgba.goatstore.core.ColourSchemeMode
import x.vladgba.goatstore.core.FormSwitch
import x.vladgba.goatstore.core.InstallerMode
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.core.SourceProvider
import x.vladgba.goatstore.core.ThemeMode
import x.vladgba.goatstore.core.VerificationShareMode
import x.vladgba.goatstore.data.AppDatabase
import x.vladgba.goatstore.installer.SilentInstaller
import x.vladgba.goatstore.model.FDroidRepo
import x.vladgba.goatstore.worker.UpdateCheckWorker

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(onThemeChanged: () -> Unit, onOpenLogs: () -> Unit, toast: (String) -> Unit, onOpenPins: () -> Unit = {}, onOpenHealth: () -> Unit = {}) {
    val ctx = LocalContext.current
    val s = Settings.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    fun bump() { tick++ }
    val db = remember { AppDatabase(ctx) }
    var repos by remember { mutableStateOf(db.getRepos()) }
    var addRepo by remember { mutableStateOf(false) }
    var editCategories by remember { mutableStateOf(false) }

    @Composable fun section(t: String) { HorizontalDivider(Modifier.padding(top = 12.dp)); Text(tr(t), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 6.dp)) }
    @Composable fun sw(label: String, get: Boolean, sub: String? = null, set: (Boolean) -> Unit) { key(tick) { SwitchRow(label, get, sub) { set(it); bump() } } }
    @Composable fun text(label: String, get: String, hint: String? = null, password: Boolean = false, set: (String) -> Unit) {
        var v by remember { mutableStateOf(get) }
        OutlinedTextField(v, { v = it; set(it) }, label = { Text(label) }, placeholder = hint?.let { { Text(it) } }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = if (password) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.settings_f4f7), style = MaterialTheme.typography.titleLarge)

        section("Installation")
        key(tick) {
            DropdownField("Install method", InstallerMode.entries.map { it.name to it.label }, s.installerMode.name) { m ->
                val mode = InstallerMode.valueOf(m)
                scope.launch {
                    if (SilentInstaller.checkPermission(ctx, mode)) { s.installerMode = mode; bump() }
                    else toast(Loc.t("%1\$s is not available or permission was denied", mode.label))
                }
            }
        }
        if (s.installerMode == InstallerMode.EXTERNAL) text(Loc.t("External installer package (empty for chooser)"), s.externalInstallerPackage) { s.externalInstallerPackage = it.trim() }
        sw("Shizuku: pretend to be Google Play", s.shizukuPretendToBeGooglePlay) { s.shizukuPretendToBeGooglePlay = it }
        sw("Verify signing certificate matches the installed app", s.verifySigningCertHashes) { s.verifySigningCertHashes = it }
        sw("Show error when an update would be a downgrade", s.showAppDowngradeError) { s.showAppDowngradeError = it }
        sw("Download and install in parallel", s.parallelDownloads) { s.parallelDownloads = it }
        key(tick) {
            DropdownField("Share apps for verification with", VerificationShareMode.entries.map { it.key to it.label }, s.verificationShareMode.key) { k ->
                s.verificationShareMode = VerificationShareMode.entries.first { it.key == k }; bump()
            }
        }
        sw("Skip confirmation for bulk updates", s.skipBulkUpdateConfirmation) { s.skipBulkUpdateConfirmation = it }

        section("Updates")
        key(tick) {
            val intervals = listOf(0, 15, 30, 60, 120, 180, 360, 720, 1440, 2880, 10080)
            DropdownField("Background update check interval", intervals.map { it.toString() to if (it == 0) "Never (manual only)" else if (it < 60) Loc.plural("minute", it) else if (it < 1440) Loc.plural("hour", it / 60) else Loc.plural("day", it / 1440) }, s.updateIntervalMinutes.toString()) {
                s.updateIntervalMinutes = it.toInt(); UpdateCheckWorker.schedule(ctx, true); bump()
            }
        }
        sw("Install updates in the background", s.enableBackgroundUpdates, "The system installer can only do this for apps that GoatStore installed, on Android 12 or newer. Apps in use are updated later.") { s.enableBackgroundUpdates = it }
        key(tick) {
            DropdownField("When not on Wi-Fi, block", BgGuardMode.entries.map { it.name to it.label }, s.bgUpdatesOnWiFiOnly.name) { s.bgUpdatesOnWiFiOnly = BgGuardMode.valueOf(it); bump() }
            DropdownField("When not charging, block", BgGuardMode.entries.map { it.name to it.label }, s.bgUpdatesWhileChargingOnly.name) { s.bgUpdatesWhileChargingOnly = BgGuardMode.valueOf(it); bump() }
        }
        sw("Check apps disabled by the system", s.checkSystemDisabledApps) { s.checkSystemDisabledApps = it }
        sw("Check for updates on app start", s.checkOnStart) { s.checkOnStart = it }
        sw("Check for updates when opening an app page", s.checkUpdateOnDetailPage) { s.checkUpdateOnDetailPage = it }
        sw("Only check installed and track-only apps", s.onlyCheckInstalledOrTrackOnlyApps) { s.onlyCheckInstalledOrTrackOnlyApps = it }
        sw("Hide downgrades (treat older remote versions as no update)", s.hideDowngrades) { s.hideDowngrades = it }
        sw("Include prereleases by default for new apps", s.includePrereleasesByDefault) { s.includePrereleasesByDefault = it }
        sw("Remove apps that were uninstalled outside GoatStore", s.removeOnExternalUninstall) { s.removeOnExternalUninstall = it }
        sw("Allow adding apps when the check fails", s.allowAddingAppsWithoutCheck) { s.allowAddingAppsWithoutCheck = it }
        key(tick) {
            DropdownField("Minimum release age before updating", listOf(0, 1, 2, 3, 5, 7, 14, 30).map { it.toString() to if (it == 0) "None" else Loc.plural("day", it) }, s.minimumUpdateAgeDays.toString()) { s.minimumUpdateAgeDays = it.toInt(); bump() }
        }
        val cats = s.categories.keys.sorted()
        if (cats.isNotEmpty()) {
            Text(stringResource(R.string.categories_excluded_from_update_ddb9), style = MaterialTheme.typography.labelLarge)
            key(tick) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    cats.forEach { c -> FilterChip(c in s.categoriesExcludedFromChecks, { s.categoriesExcludedFromChecks = if (c in s.categoriesExcludedFromChecks) s.categoriesExcludedFromChecks - c else s.categoriesExcludedFromChecks + c; bump() }, { Text(c) }) }
                }
            }
        }

        section("Global filters")
        text(Loc.t("Global APK filter regular expression"), s.globalApkFilterRegEx) { s.globalApkFilterRegEx = it }
        text(Loc.t("Global version extraction regular expression"), s.globalVersionExtractionRegEx) { s.globalVersionExtractionRegEx = it }
        text(Loc.t("Global match group to use"), s.globalMatchGroupToUse, "\$0") { s.globalMatchGroupToUse = it }

        section("Update health")
        sw("Show update health indicator", s.showUpdateHealthIndicator) { s.showUpdateHealthIndicator = it }
        key(tick) {
            val days = listOf(0, 30, 60, 90, 180, 365, 730).map { it.toString() to if (it == 0) "Off" else Loc.plural("day", it) }
            val counts = listOf(0, 1, 2, 3, 5, 8, 10, 15, 20).map { it.toString() to if (it == 0) "Off" else "$it" }
            DropdownField("Warn when latest release is older than", days, s.updateHealthStaleReleaseDays.toString()) { s.updateHealthStaleReleaseDays = it.toInt(); bump() }
            DropdownField("Warn when version unchanged for", days, s.updateHealthStaleVersionDays.toString()) { s.updateHealthStaleVersionDays = it.toInt(); bump() }
            DropdownField("Warn after consecutive failed checks", counts, s.updateHealthFailedChecksCount.toString()) { s.updateHealthFailedChecksCount = it.toInt(); bump() }
            DropdownField("Warn when newer releases are filtered out", counts, s.updateHealthFilteredReleasesCount.toString()) { s.updateHealthFilteredReleasesCount = it.toInt(); bump() }
        }
        sw("Warn when the repository is archived", s.updateHealthArchivedEnabled) { s.updateHealthArchivedEnabled = it }
        sw("Flag apps without an expected signing certificate hash", s.updateHealthMissingCertHashEnabled) { s.updateHealthMissingCertHashEnabled = it }
        sw("Flag apps whose filters leave more than one APK", s.updateHealthMultipleApksEnabled) { s.updateHealthMultipleApksEnabled = it }
        OutlinedButton(onOpenHealth) { Text(stringResource(R.string.open_update_health_page_1fb6)) }

        section("Security")
        sw("Enable certificate pinning", s.enableCertificatePinning, "Pinned hosts only accept the certificates you trust") { s.enableCertificatePinning = it }
        sw("Use the Android certificate store", s.useAndroidCertStore, "Always on in effect: this native app has no bundled roots, so Android's store (including certificates you add or disable) is the only one used. Obtainium only switches between it and Flutter's fallback client.") { s.useAndroidCertStore = it }
        OutlinedButton(onOpenPins) { Text(stringResource(R.string.manage_pinned_certificates_6fa2)) }

        section("Appearance")
        key(tick) {
            DropdownField("Language", listOf("" to "System default") + supportedLocaleTags.map { it to localeDisplayName(it) }, s.forcedLocale) { s.forcedLocale = it; bump(); applyForcedLocale(ctx, it) }
        }
        key(tick) {
            DropdownField("Theme", ThemeMode.entries.map { it.name to it.label }, s.theme.name) { s.theme = ThemeMode.valueOf(it); bump(); onThemeChanged() }
            DropdownField("App list density", AppListDensity.entries.map { it.name to it.label }, s.appListDensity.name) { s.appListDensity = AppListDensity.valueOf(it); bump() }
            DropdownField("Update banner", ActionBannerMode.entries.map { it.name to it.label }, s.actionBannerMode.name) { s.actionBannerMode = ActionBannerMode.valueOf(it); bump() }
        }
        sw("Pure black dark theme", s.useBlackTheme) { s.useBlackTheme = it; onThemeChanged() }
        key(tick) {
            DropdownField("Colour scheme", ColourSchemeMode.entries.map { it.name to it.label }, s.colourSchemeMode.name) { s.colourSchemeMode = ColourSchemeMode.valueOf(it); bump(); onThemeChanged() }
        }
        key(tick) {
            DropdownField("App font", AppFont.entries.map { it.key to it.label }, s.appFont.key) { k -> s.appFont = AppFont.entries.first { it.key == k }; bump(); onThemeChanged() }
        }
        sw("Highlight touch targets", s.highlightTouchTargets) { s.highlightTouchTargets = it }
        sw("Always use the phone layout", s.alwaysUsePhoneLayout) { s.alwaysUsePhoneLayout = it; onThemeChanged() }
        sw("Disable swipe actions on app rows", s.disableSwipeActions) { s.disableSwipeActions = it }
        sw("Tactile feedback", s.tactileFeedbackEnabled) { s.tactileFeedbackEnabled = it }
        if (s.colourSchemeMode != ColourSchemeMode.MONOCHROME) key(tick) {
            val colors = listOf(0xFF6438B5, 0xFF1565C0, 0xFF2E7D32, 0xFFC62828, 0xFFEF6C00, 0xFF00838F, 0xFFAD1457).map { it.toInt() }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                colors.forEach { c ->
                    FilterChip(s.themeColor == c, { s.themeColor = c; bump(); onThemeChanged() }, { Text("  ") },
                        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(containerColor = androidx.compose.ui.graphics.Color(c), selectedContainerColor = androidx.compose.ui.graphics.Color(c)))
                }
            }
        }
        sw("Pin apps with updates to the top", s.pinUpdates) { s.pinUpdates = it }
        sw("Move not-installed apps to the bottom", s.buryNonInstalled) { s.buryNonInstalled = it }
        sw("Collapse groups on startup", s.collapseGroupsOnStartup) { s.collapseGroupsOnStartup = it }
        sw("When removing an app, \"Remove from GoatStore\" starts on", s.removeDialogRemoveEntryDefault) { s.removeDialogRemoveEntryDefault = it }
        sw("When removing an app, \"Uninstall from device\" starts on", s.removeDialogUninstallDefault) { s.removeDialogUninstallDefault = it }
        sw("Hide the track-only warning", s.hideTrackOnlyWarning) { s.hideTrackOnlyWarning = it }
        OutlinedButton({ editCategories = true }) { Text(stringResource(R.string.edit_categories_e3ea)) }

        section("Source settings")
        SourceProvider.sources.filter { it.sourceConfigItems.isNotEmpty() }.forEach { src ->
            Text(src.name, fontWeight = FontWeight.SemiBold)
            src.sourceConfigItems.forEach { item ->
                if (item is FormSwitch) sw(item.label, s.getSettingBool(item.key)) { s.setSettingBool(item.key, it) }
                else text(item.label, s.getSettingString(item.key), password = (item as? x.vladgba.goatstore.core.FormText)?.password == true) { s.setSettingString(item.key, it.trim()) }
            }
        }

        section("F-Droid catalog repositories (Discover tab)")
        repos.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(r.name); Text(r.baseUrl, style = MaterialTheme.typography.bodySmall) }
                Switch(r.enabled, { en -> repos = repos.map { if (it.id == r.id) it.copy(enabled = en) else it }; db.saveRepos(repos) })
                IconButton({ repos = repos - r; db.saveRepos(repos) }) { Icon(Icons.Default.Delete, Loc.t("Delete repo")) }
            }
        }
        OutlinedButton({ addRepo = true }) { Text(stringResource(R.string.add_repository_cceb)) }

        section("Diagnostics")
        OutlinedButton(onOpenLogs) { Text(stringResource(R.string.view_logs_5850)) }
        Spacer(Modifier.height(60.dp))
    }

    if (addRepo) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addRepo = false },
            title = { Text(stringResource(R.string.add_f_droid_repository_e58e)) },
            text = { Column { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name_49ee)) }); OutlinedTextField(url, { url = it }, label = { Text(stringResource(R.string.url_e6b3)) }) } },
            confirmButton = {
                TextButton({
                    if (name.isNotBlank() && url.isNotBlank()) { repos = repos + FDroidRepo("custom_${System.currentTimeMillis()}", name.trim(), url.trim().trimEnd('/'), true); db.saveRepos(repos) }
                    addRepo = false
                }) { Text(stringResource(R.string.add_ec21)) }
            },
        )
    }
    if (editCategories) CategoryPickerDialog(emptySet(), { editCategories = false }) { editCategories = false; bump() }
}

@Composable
private fun key(k: Any, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }
