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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import x.vladgba.goatstore.core.AppsRepository
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.core.SourceProvider
import x.vladgba.goatstore.core.UpdateHealth
import x.vladgba.goatstore.core.validateForm
import x.vladgba.goatstore.installer.ExternalInstaller
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AppDetailScreen(repo: AppsRepository, id: String, onBack: () -> Unit, toast: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val apps by repo.apps.collectAsState()
    val progress by repo.progress.collectAsState()
    val app = apps[id] ?: run { LaunchedEffect(Unit) { onBack() }; return }
    val s = Settings.current
    val source = remember(app.url, app.overrideSource) { runCatching { SourceProvider.getSource(app.url, app.overrideSource) }.getOrNull() }
    var editSettings by remember { mutableStateOf(false) }
    var pickApk by remember { mutableStateOf(false) }
    var categorize by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val updateable = repo.isUpdateable(app)
    val installedInfo = remember(app.installedVersion) { repo.installedInfo(app.id) }

    LaunchedEffect(id) {
        if (s.checkUpdateOnDetailPage && (System.currentTimeMillis() - (app.lastUpdateCheck ?: 0)) > 5 * 60_000) runCatching { repo.checkUpdate(id) }
    }

    fun install(index: Int? = null) {
        busy = true
        scope.launch {
            runCatching { repo.downloadAndInstall(id, index) }
                .onSuccess { toast("${it.finalName} installed") }
                .onFailure { toast(it.message ?: Loc.t("Install failed")) }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(app.finalName) },
            navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Loc.t("Back")) } },
        )
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app, Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(app.finalName, style = MaterialTheme.typography.titleLarge)
                    Text("by ${app.finalAuthor}", style = MaterialTheme.typography.bodyMedium)
                    Text(app.id, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(Loc.t("Latest: %1\$s", app.latestVersion), fontWeight = FontWeight.SemiBold)
            Text(Loc.t("Installed: %1\$s", app.installedVersion ?: Loc.t("Not installed")) + (installedInfo?.let { Loc.t(" (device reports %1\$s, code %2\$s)", it.versionName, it.versionCode) } ?: ""))
            app.releaseDate?.let { Text(Loc.t("Released: %1\$s", DateFormat.getDateTimeInstance().format(Date(it)))) }
            app.lastUpdateCheck?.let { Text(Loc.t("Last checked: %1\$s", DateFormat.getDateTimeInstance().format(Date(it))), style = MaterialTheme.typography.bodySmall) }
            app.apkSizeBytes?.takeIf { it > 0 }?.let { Text(Loc.t("Download size: %1\$s", formatBytes(it)), style = MaterialTheme.typography.bodySmall) }
            Text(Loc.t("Source: %1\$s%2\$s", source?.name ?: "?", if (app.overrideSource != null) Loc.t(" (override)") else ""), style = MaterialTheme.typography.bodySmall)
            TextButton({ openSiteUrl(ctx, app.url) }) { Text(app.url) }
            app.lastError?.let { Text(Loc.t("Last error: %1\$s", it), color = MaterialTheme.colorScheme.error) }
            if (app.trackOnly && !s.hideTrackOnlyWarning) Text(stringResource(R.string.track_only_goatstore_will_notify_e7e3), style = MaterialTheme.typography.bodySmall)
            source?.sourceNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
            val health = UpdateHealth.reasons(app, s)
            if (health.isNotEmpty()) Card {
                Column(Modifier.padding(12.dp)) {
                    Text(stringResource(R.string.update_health_f0f3), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    health.forEach { Text("• ${it.label}") }
                    Row {
                        TextButton({ repo.saveApps(listOf(app.copy(updateHealthDismissedVersion = app.latestVersion))) }) { Text(stringResource(R.string.dismiss_for_this_version_5fc8)) }
                        TextButton({ repo.saveApps(listOf(app.copy(updateHealthEnabled = false))) }) { Text(stringResource(R.string.ignore_for_this_app_c51f)) }
                    }
                }
            }
            if (app.categories.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                app.categories.forEach { AssistChip({ categorize = true }, { Text(it) }) }
            }
            progress[id]?.let { p ->
                Text(if (p < 0) "Downloading..." else Loc.t("Downloading %1\$s%%", p))
                LinearProgressIndicator(progress = { if (p < 0) 0f else p / 100f }, Modifier.fillMaxWidth())
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!app.trackOnly) Button({ install() }, enabled = !busy && progress[id] == null && app.apkUrls.isNotEmpty()) {
                    Text(when { app.installedVersion == null -> "Install"; updateable -> "Update"; else -> Loc.t("Reinstall") })
                }
                if (app.trackOnly || app.isVersionPseudo || updateable) OutlinedButton({ repo.markUpdated(listOf(id), true) }) { Text(stringResource(R.string.mark_updated_66e1)) }
                if (app.installedVersion != null && installedInfo == null) OutlinedButton({ repo.markUpdated(listOf(id), false) }) { Text(stringResource(R.string.mark_not_installed_d2f5)) }
                OutlinedButton({ scope.launch { runCatching { repo.checkUpdate(id) }.onSuccess { toast(Loc.t("Checked")) }.onFailure { toast(it.message ?: Loc.t("Check failed")) } } }) { Text(stringResource(R.string.check_now_2c87)) }
                if (installedInfo != null) {
                    OutlinedButton({ if (!repo.launch(id)) toast(Loc.t("App has no launcher")) }) { Text(stringResource(R.string.open_c3bf)) }
                    OutlinedButton({ repo.uninstall(id) }) { Text(stringResource(R.string.uninstall_a27d)) }
                }
                if (app.apkUrls.size > 1) OutlinedButton({ pickApk = true }) { Text(stringResource(R.string.choose_apk_d7e0)) }
                OutlinedButton({ editSettings = true }) { Text(stringResource(R.string.settings_f4f7)) }
                OutlinedButton({ categorize = true }) { Text(stringResource(R.string.categories_af1b)) }
                OutlinedButton({ repo.saveApps(listOf(app.copy(pinned = !app.pinned))) }) { Text(if (app.pinned) Loc.t("Unpin") else Loc.t("Pin")) }
                OutlinedButton({ repo.saveApps(listOf(app.copy(disabled = !app.disabled))) }) { Text(if (app.disabled) Loc.t("Enable checks") else Loc.t("Disable checks")) }
                OutlinedButton({ share(ctx, app.url) }) { Text(stringResource(R.string.share_url_93cd)) }
                OutlinedButton({ share(ctx, "obtainium://app/" + java.net.URLEncoder.encode(org.json.JSONObject().put("id", app.id).put("url", app.url).put("author", app.author).put("name", app.name).put("additionalSettings", x.vladgba.goatstore.core.mapToJson(app.additionalSettings).toString()).put("overrideSource", app.overrideSource ?: org.json.JSONObject.NULL).toString(), "UTF-8")) }) { Text(stringResource(R.string.share_config_3638)) }
                if (!app.trackOnly) OutlinedButton({
                    scope.launch {
                        runCatching { repo.downloadApk(id) }.onSuccess { ExternalInstaller.share(ctx, it) }.onFailure { toast(it.message ?: Loc.t("Download failed")) }
                    }
                }) { Text(stringResource(R.string.download_and_share_apk_f494)) }
                (app.releaseUrl ?: source?.changeLogPageFromStandardUrl(app.url))?.let { u -> OutlinedButton({ openSiteUrl(ctx, u) }) { Text(stringResource(R.string.release_page_8000)) } }
                OutlinedButton({ confirmRemove = true }) { Text(stringResource(R.string.remove_1063)) }
            }
            app.settings.strOrNull("about")?.let {
                HorizontalDivider(); Text(stringResource(R.string.about_8f7f), fontWeight = FontWeight.Bold); Text(it)
            }
            app.changeLog?.let { cl ->
                HorizontalDivider()
                Text(stringResource(R.string.changes_c112), fontWeight = FontWeight.Bold)
                if (cl.startsWith("http")) TextButton({ openSiteUrl(ctx, cl) }) { Text(cl) } else RichDescriptionText(cl)
            }
            if (app.otherAssetUrls.isNotEmpty()) {
                HorizontalDivider()
                Text(stringResource(R.string.other_release_assets_bf9a), fontWeight = FontWeight.Bold)
                app.otherAssetUrls.forEach { (n, u) -> TextButton({ openSiteUrl(ctx, u) }) { Text(n) } }
            }
            Spacer(Modifier.height(40.dp))
        }
    }

    if (pickApk) AlertDialog(
        onDismissRequest = { pickApk = false },
        title = { Text(stringResource(R.string.choose_the_apk_6a97)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                app.apkUrls.forEachIndexed { i, (n, _) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(i == app.preferredApkIndex, { repo.saveApps(listOf(app.copy(preferredApkIndex = i))) })
                        Text(n, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton({ pickApk = false; if (!app.trackOnly) install(app.preferredApkIndex) }) { Text(if (app.trackOnly) Loc.t("Close") else Loc.t("Install selected")) } },
        dismissButton = { TextButton({ pickApk = false }) { Text(stringResource(R.string.close_d3d2)) } },
    )
    if (categorize) CategoryPickerDialog(app.categories.toSet(), { categorize = false }) { repo.saveApps(listOf(app.copy(categories = it.toList()))); categorize = false }
    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text(Loc.t("Remove %1\$s?", app.finalName)) },
        text = { Text(stringResource(R.string.the_app_will_no_longer_be_tracke_b089)) },
        confirmButton = { TextButton({ confirmRemove = false; repo.removeApps(listOf(id)); onBack() }) { Text(stringResource(R.string.remove_1063)) } },
        dismissButton = { TextButton({ confirmRemove = false }) { Text(stringResource(R.string.cancel_ea47)) } },
    )
    if (editSettings && source != null) {
        var values by remember { mutableStateOf(source.allAppSettingItems.let { items -> items.filter { it.key.isNotEmpty() }.associate { it.key to it.defaultValue() } } + app.additionalSettings) }
        var url by remember { mutableStateOf(app.url) }
        AlertDialog(
            onDismissRequest = { editSettings = false },
            title = { Text(stringResource(R.string.additional_options_e128)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    androidx.compose.material3.OutlinedTextField(url, { url = it }, label = { Text(stringResource(R.string.source_url_1943)) }, modifier = Modifier.fillMaxWidth())
                    if (source.sourceConfigItems.isNotEmpty() && source.hostChanged) GeneratedForm(source.sourceConfigItems, values, { k, v -> values = values + (k to v) })
                    GeneratedForm(source.allAppSettingItems, values, { k, v -> values = values + (k to v) })
                }
            },
            confirmButton = {
                TextButton({
                    val err = validateForm(source.allAppSettingItems, values)
                    if (err != null) { toast(err); return@TextButton }
                    val changedUrl = url.trim() != app.url
                    repo.saveApps(listOf(app.copy(additionalSettings = values, url = url.trim())))
                    editSettings = false
                    scope.launch { runCatching { repo.checkUpdate(id) }.onFailure { toast(it.message ?: Loc.t("Check failed")) } }
                    if (changedUrl) toast(Loc.t("URL changed"))
                }) { Text(stringResource(R.string.save_c9cc)) }
            },
            dismissButton = { TextButton({ editSettings = false }) { Text(stringResource(R.string.cancel_ea47)) } },
        )
    }
}
