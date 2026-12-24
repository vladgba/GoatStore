package x.vladgba.goatstore.ui

import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import x.vladgba.goatstore.core.AppSource
import x.vladgba.goatstore.core.AppsRepository
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.core.SourceProvider
import x.vladgba.goatstore.core.defaultValues
import x.vladgba.goatstore.core.validateForm

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AddAppScreen(repo: AppsRepository, initialUrl: String?, onAdded: (String) -> Unit, toast: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val s = Settings.current
    var url by remember { mutableStateOf(initialUrl ?: "") }
    var override by remember { mutableStateOf("") }
    var source by remember { mutableStateOf<AppSource?>(null) }
    var values by remember { mutableStateOf<Map<String, Any?>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Triple<String, String, String>>>(emptyList()) }
    var deselected by remember { mutableStateOf(s.searchDeselected.split(',').filter { it.isNotEmpty() }.toSet()) }
    var searchBusy by remember { mutableStateOf(false) }
    var searchSettingsFor by remember { mutableStateOf<AppSource?>(null) }
    var searchSettings by remember { mutableStateOf<Map<String, Map<String, Any?>>>(emptyMap()) }
    var addWithoutCheck by remember { mutableStateOf(false) }
    var pendingError by remember { mutableStateOf<String?>(null) }
    val searchable = remember { SourceProvider.sources.filter { it.canSearch } }

    LaunchedEffect(initialUrl) { if (!initialUrl.isNullOrBlank()) url = initialUrl }
    LaunchedEffect(url, override) {
        val src = runCatching { SourceProvider.getSource(url, override.ifEmpty { null }) }.getOrNull()
        if (src?.id != source?.id || src?.hostChanged != source?.hostChanged) {
            source = src
            values = src?.allAppSettingItems?.defaultValues()?.toMutableMap()?.apply {
                if (s.includePrereleasesByDefault && containsKey("includePrereleases")) this["includePrereleases"] = true
                Regex("[?&]appId=([^&]+)").find(url)?.groupValues?.get(1)?.let { if (containsKey("appIdOrName")) this["appIdOrName"] = it }
            } ?: emptyMap()
        }
    }

    fun add(skipCheck: Boolean) {
        val src = source ?: return toast(Loc.t("No source matches this URL"))
        validateForm(src.allAppSettingItems, values)?.let { return toast(it) }
        busy = true
        scope.launch {
            try {
                val app = withContext(Dispatchers.IO) {
                    if (skipCheck) SourceProvider.buildPlaceholderApp(src, url, values, override.isNotEmpty())
                    else SourceProvider.getApp(src, url, values, sourceIsOverridden = override.isNotEmpty(), inferAppIdIfOptional = true)
                }
                if (repo.apps.value.containsKey(app.id)) { toast(Loc.t("App already added (%1\$s)", app.id)); busy = false; return@launch }
                if (repo.apps.value.values.any { it.url == app.url && it.additionalSettings == app.additionalSettings }) { toast(Loc.t("This URL is already tracked")); busy = false; return@launch }
                repo.saveApps(listOf(app))
                toast(Loc.t("Added %1\$s", app.finalName))
                url = ""; override = ""
                onAdded(app.id)
            } catch (t: Throwable) {
                if (s.allowAddingAppsWithoutCheck && !skipCheck) pendingError = t.message ?: t.javaClass.simpleName
                else toast(t.message ?: Loc.t("Could not add app"))
            }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.add_app_4c1e), style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(url, { url = it.trim() }, label = { Text(stringResource(R.string.app_source_url_1e93)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        val overrideOpts = listOf("" to "Auto-detect") + SourceProvider.sources.filter { it.allowOverride }.map { it.id to it.name }
        DropdownField("Override source", overrideOpts, override) { override = it }
        Text(source?.let { Loc.t("Source: %1\$s", it.name) } ?: if (url.isNotBlank()) Loc.t("No source matches this URL") else Loc.t("Supported: %1\$s", SourceProvider.sources.joinToString(", ") { it.name }), style = MaterialTheme.typography.bodySmall)
        source?.sourceNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ add(false) }, enabled = !busy && source != null) { Text(stringResource(R.string.add_ec21)) }
            if (s.allowAddingAppsWithoutCheck) OutlinedButton({ add(true) }, enabled = !busy && source != null) { Text(stringResource(R.string.add_without_checking_e59f)) }
        }
        source?.let { src ->
            if (src.hostChanged && src.sourceConfigItems.isNotEmpty()) GeneratedForm(src.sourceConfigItems, values, { k, v -> values = values + (k to v) })
            GeneratedForm(src.allAppSettingItems, values, { k, v -> values = values + (k to v) })
        }

        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.search_sources_3220), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            searchable.forEach { src ->
                FilterChip(src.id !in deselected, {
                    deselected = if (src.id in deselected) deselected - src.id else deselected + src.id
                    s.searchDeselected = deselected.joinToString(",")
                    if (src.searchQueryItems.isNotEmpty() && src.id !in deselected) searchSettingsFor = src
                }, { Text(src.name) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.search_query_716b)) }, singleLine = true, modifier = Modifier.weight(1f))
            TextButton({
                searchBusy = true
                scope.launch {
                    val srcs = searchable.filter { it.id !in deselected }
                    val all = withContext(Dispatchers.IO) {
                        srcs.map { src ->
                            async {
                                val base = searchSettings[src.id] ?: src.searchQueryItems.defaultValues()
                                val profiles = src.searchProfiles.ifEmpty { listOf(x.vladgba.goatstore.core.SearchProfile(src.id, src.name)) }
                                profiles.flatMap { p ->
                                    runCatching { src.search(query, base + p.querySettings) }
                                        .onFailure { e -> withContext(Dispatchers.Main) { toast("${p.name}: ${e.message}") } }
                                        .getOrDefault(emptyMap()).map { (u, d) -> Triple(u, "${d.getOrNull(0) ?: u} (${p.name})", d.getOrNull(1) ?: "") }
                                }
                            }
                        }.awaitAll().flatten()
                    }
                    results = all
                    searchBusy = false
                    if (all.isEmpty()) toast(Loc.t("No results"))
                }
            }, enabled = query.isNotBlank() && !searchBusy) { Text(stringResource(R.string.search_1334)) }
        }
        if (searchBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        results.forEach { (u, title, desc) ->
            Column(Modifier.fillMaxWidth().clickable { url = u; results = emptyList() }.padding(vertical = 6.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                if (desc.isNotBlank()) Text(desc, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                Text(u, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.height(60.dp))
    }

    searchSettingsFor?.let { src ->
        var v by remember(src.id) { mutableStateOf(searchSettings[src.id] ?: src.searchQueryItems.defaultValues()) }
        AlertDialog(
            onDismissRequest = { searchSettingsFor = null },
            title = { Text(Loc.t("%1\$s search options", src.name)) },
            text = { GeneratedForm(src.searchQueryItems, v, { k, x -> v = v + (k to x) }) },
            confirmButton = { TextButton({ searchSettings = searchSettings + (src.id to v); searchSettingsFor = null }) { Text(stringResource(R.string.ok_e0aa)) } },
        )
    }
    pendingError?.let { err ->
        AlertDialog(
            onDismissRequest = { pendingError = null },
            title = { Text(stringResource(R.string.could_not_check_the_app_b71e)) },
            text = { Text(Loc.t("%1\$s\n\nAdd it anyway? It will be filled in on the next successful check.", err)) },
            confirmButton = { TextButton({ pendingError = null; add(true) }) { Text(stringResource(R.string.add_anyway_6aeb)) } },
            dismissButton = { TextButton({ pendingError = null }) { Text(stringResource(R.string.cancel_ea47)) } },
        )
    }
    if (addWithoutCheck) addWithoutCheck = false
}

@Composable
fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange); Text(label)
    }
}
