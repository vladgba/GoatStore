package x.vladgba.goatstore.ui

import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.R
import androidx.compose.ui.res.stringResource
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import x.vladgba.goatstore.core.AppsRepository
import x.vladgba.goatstore.core.Http
import x.vladgba.goatstore.core.MassAppUrlSource
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.core.SourceProvider
import x.vladgba.goatstore.core.extractLinks
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ImportExportScreen(repo: AppsRepository, onImportInstalled: () -> Unit, toast: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = Settings.current
    var busy by remember { mutableStateOf(false) }
    var urlListDialog by remember { mutableStateOf(false) }
    var massSource by remember { mutableStateOf<MassAppUrlSource?>(null) }
    var pickList by remember { mutableStateOf<Map<String, List<String>>?>(null) }
    var exportDir by remember { mutableStateOf(s.exportDirUri) }
    var autoExport by remember { mutableStateOf(s.autoExportOnChanges) }
    var exportSettings by remember { mutableStateOf(s.exportSettings) }
    var installedOnly by remember { mutableStateOf(s.exportInstalledOnly) }
    var htmlDialog by remember { mutableStateOf(false) }

    fun importUrls(urls: List<String>) {
        busy = true
        scope.launch {
            val (apps, errors) = withContext(Dispatchers.IO) { SourceProvider.getAppsByUrlNaive(urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct(), repo.apps.value.values.map { it.url }.toSet()) }
            repo.saveApps(apps)
            busy = false
            toast(if (errors.isNotEmpty()) Loc.t("Imported %1\$s apps, %2\$s failed: %3\$s", apps.size, errors.size, errors.entries.first().let { "${it.key}: ${it.value.message}" }) else Loc.t("Imported %1\$s apps", apps.size))
        }
    }

    val importJson = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching {
            val text = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().readText()
            repo.importJson(text)
        }.onSuccess { (n, st) -> toast(if (st) Loc.t("Imported %1\$s apps and settings", n) else Loc.t("Imported %1\$s apps", n)) }.onFailure { toast(Loc.t("Import failed: %1\$s", it.message)) }
    }
    val importUrlFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.openInputStream(uri)!!.bufferedReader().readLines() }.onSuccess { importUrls(it) }.onFailure { toast(it.message ?: Loc.t("Read failed")) }
    }
    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(repo.exportJson().toString(2).toByteArray()) } }
            .onSuccess { toast(Loc.t("Exported %1\$s apps", repo.apps.value.size)) }.onFailure { toast(Loc.t("Export failed: %1\$s", it.message)) }
    }
    val pickDir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        s.exportDirUri = uri.toString(); exportDir = uri.toString()
        scope.launch(Dispatchers.IO) { runCatching { repo.autoExport() } }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.import_and_export_f854), style = MaterialTheme.typography.titleLarge)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(stringResource(R.string.exports_use_obtainium_s_format_s_2481), style = MaterialTheme.typography.bodySmall)
        Button({ exportFile.launch("goatstore-export-${SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date())}.json") }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.export_to_file_3ecd)) }
        Button({ importJson.launch(arrayOf("application/json", "text/plain", "*/*")) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.import_goatstore_or_obtainium_ex_30f0)) }
        SwitchRow("Include settings in exports", exportSettings, Loc.t("Tokens and passwords are never exported")) { exportSettings = it; s.exportSettings = it }
        SwitchRow("Export installed apps only", installedOnly) { installedOnly = it; s.exportInstalledOnly = it }
        OutlinedButton({ pickDir.launch(null) }, Modifier.fillMaxWidth()) { Text(if (exportDir.isEmpty()) Loc.t("Pick auto-export folder") else Loc.t("Change auto-export folder")) }
        if (exportDir.isNotEmpty()) {
            Text(Uri.decode(exportDir), style = MaterialTheme.typography.bodySmall)
            SwitchRow("Auto-export on changes", autoExport) { autoExport = it; s.autoExportOnChanges = it }
            OutlinedButton({ scope.launch(Dispatchers.IO) { runCatching { repo.autoExport() }.onSuccess { withContext(Dispatchers.Main) { toast(Loc.t("Exported")) } } } }) { Text(stringResource(R.string.export_to_folder_now_5173)) }
        }
        HorizontalDivider()
        Text(stringResource(R.string.import_apps_f4fe), style = MaterialTheme.typography.titleMedium)
        OutlinedButton({ urlListDialog = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.import_from_url_list_paste_d2e2)) }
        OutlinedButton({ importUrlFile.launch(arrayOf("text/*", "*/*")) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.import_from_url_list_file_3b2d)) }
        OutlinedButton({ htmlDialog = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.import_links_found_on_a_web_page_1abc)) }
        SourceProvider.massUrlSources.forEach { m -> OutlinedButton({ massSource = m }, Modifier.fillMaxWidth()) { Text(Loc.t("Import %1\$s", m.name)) } }
        OutlinedButton(onImportInstalled, Modifier.fillMaxWidth()) { Text(stringResource(R.string.detect_sources_of_installed_apps_feeb)) }
        Spacer(Modifier.height(60.dp))
    }

    if (urlListDialog) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { urlListDialog = false },
            title = { Text(stringResource(R.string.import_url_list_e705)) },
            text = { OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.one_url_per_line_a828)) }, minLines = 5, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton({ urlListDialog = false; importUrls(text.lines()) }) { Text(stringResource(R.string.import_72d6)) } },
            dismissButton = { TextButton({ urlListDialog = false }) { Text(stringResource(R.string.cancel_ea47)) } },
        )
    }
    if (htmlDialog) {
        var page by remember { mutableStateOf("") }
        var filter by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { htmlDialog = false },
            title = { Text(stringResource(R.string.import_links_from_a_page_1f45)) },
            text = {
                Column {
                    OutlinedTextField(page, { page = it }, label = { Text(stringResource(R.string.page_url_a016)) }, singleLine = true)
                    OutlinedTextField(filter, { filter = it }, label = { Text(stringResource(R.string.link_filter_regular_expression_o_1f61)) }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton({
                    htmlDialog = false; busy = true
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                val res = Http.get(x.vladgba.goatstore.core.AppSource.preStandardizeUrl(page)).requireOk()
                                val re = filter.takeIf { it.isNotBlank() }?.let { Regex(it) }
                                extractLinks(res.body, res.finalUrl).filter { (u, _) -> (re == null || re.containsMatchIn(u)) && runCatching { SourceProvider.getSource(u) }.getOrNull()?.let { it.hosts.isNotEmpty() } == true }
                                    .associate { it.first to listOf(it.second.ifEmpty { it.first }, "") }
                            }
                        }.onSuccess { pickList = it }.onFailure { toast(it.message ?: Loc.t("Failed")) }
                        busy = false
                    }
                }) { Text(stringResource(R.string.find_4cfa)) }
            },
        )
    }
    massSource?.let { m ->
        var args by remember(m) { mutableStateOf(m.requiredArgs.map { "" }) }
        AlertDialog(
            onDismissRequest = { massSource = null },
            title = { Text(m.name) },
            text = {
                Column { m.requiredArgs.forEachIndexed { i, a -> OutlinedTextField(args[i], { v -> args = args.toMutableList().also { it[i] = v } }, label = { Text(a) }, singleLine = true) } }
            },
            confirmButton = {
                TextButton({
                    massSource = null; busy = true
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { m.getUrlsWithDescriptions(args) } }.onSuccess { pickList = it }.onFailure { toast(it.message ?: Loc.t("Failed")) }
                        busy = false
                    }
                }) { Text(stringResource(R.string.fetch_4ea7)) }
            },
        )
    }
    pickList?.let { map ->
        var chosen by remember(map) { mutableStateOf(map.keys.filter { k -> repo.apps.value.values.none { it.url == k } }.toSet()) }
        AlertDialog(
            onDismissRequest = { pickList = null },
            title = { Text(Loc.t("Select apps to import (%1\$s)", chosen.size)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TextButton({ chosen = if (chosen.size == map.size) emptySet() else map.keys }) { Text(stringResource(R.string.select_or_deselect_all_9005)) }
                    map.forEach { (u, d) -> CheckRow("${d.getOrNull(0) ?: u}\n${d.getOrNull(1).orEmpty()}".trim(), u in chosen) { chosen = if (it) chosen + u else chosen - u } }
                }
            },
            confirmButton = { TextButton({ pickList = null; importUrls(chosen.toList()) }) { Text(stringResource(R.string.import_72d6)) } },
            dismissButton = { TextButton({ pickList = null }) { Text(stringResource(R.string.cancel_ea47)) } },
        )
    }
}
