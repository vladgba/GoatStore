package x.vladgba.goatstore.ui

import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import x.vladgba.goatstore.core.AppsRepository
import x.vladgba.goatstore.core.Logs
import x.vladgba.goatstore.core.SourceProvider
import x.vladgba.goatstore.data.AppDatabase
import x.vladgba.goatstore.network.DetectedAppSources
import x.vladgba.goatstore.network.InstalledAppDetector
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var days by remember { mutableStateOf(7) }
    var entries by remember(days) { mutableStateOf(Logs.read(System.currentTimeMillis() - days * 86_400_000L)) }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(R.string.logs_b2d3)) }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Loc.t("Back")) } })
        Row(Modifier.padding(horizontal = 8.dp)) {
            listOf(1, 7, 30, 365).forEach { d -> TextButton({ days = d }) { Text(if (d == days) "[$d d]" else "$d d") } }
            TextButton({ share(ctx, entries.joinToString("\n") { "${DateFormat.getDateTimeInstance().format(Date(it.time))} ${it.level} ${it.message}" }) }) { Text(stringResource(R.string.share_5a95)) }
            TextButton({ Logs.clear(); entries = emptyList() }) { Text(stringResource(R.string.clear_dc30)) }
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            items(entries) { e ->
                Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(e.time)) + "  " + e.level, style = MaterialTheme.typography.labelSmall,
                    color = if (e.level == "ERROR") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                Text(e.message, style = MaterialTheme.typography.bodySmall)
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
            }
        }
    }
}

/** Finds likely sources for installed apps and lets the user track them. GoatStore extension. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstalledImportScreen(repo: AppsRepository, onBack: () -> Unit, toast: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var detected by remember { mutableStateOf<List<DetectedAppSources>?>(null) }
    var choice by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val db = AppDatabase(ctx)
        val repos = db.getRepos().associate { it.name to it.baseUrl }
        detected = InstalledAppDetector.detectSources(ctx, db.getCachedStoreApps(), repos).filter { it.packageName !in repo.apps.value }
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(R.string.installed_apps_d87f)) }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Loc.t("Back")) } })
        if (detected == null || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(stringResource(R.string.pick_a_source_for_each_app_you_w_e49e), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        Button({
            busy = true
            scope.launch {
                val list = detected.orEmpty().filter { choice.containsKey(it.packageName) }
                var ok = 0; var fail = 0
                withContext(Dispatchers.IO) {
                    for (d in list) {
                        val c = d.candidates[choice[d.packageName]!!]
                        runCatching {
                            val src = SourceProvider.getSource(c.sourceUrl, c.overrideSource)
                            val settings = src.allAppSettingItems.filter { it.key.isNotEmpty() }.associate { it.key to it.defaultValue() } + ("appId" to d.packageName)
                            SourceProvider.getApp(src, c.sourceUrl, settings, sourceIsOverridden = c.overrideSource != null).copy(id = d.packageName)
                        }.onSuccess { repo.saveApps(listOf(it)); ok++ }.onFailure { fail++; Logs.error("${d.appName}: ${it.message}") }
                    }
                }
                busy = false
                toast(if (fail > 0) Loc.t("Tracked %1\$s apps, %2\$s failed (see logs)", ok, fail) else Loc.t("Tracked %1\$s apps", ok))
                onBack()
            }
        }, Modifier.padding(horizontal = 12.dp), enabled = choice.isNotEmpty() && !busy) { Text(Loc.t("Track %1\$s apps", choice.size)) }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            items(detected.orEmpty(), key = { it.packageName }) { d ->
                Column(Modifier.padding(vertical = 6.dp)) {
                    Text("${d.appName} (${d.installedVersion})", fontWeight = FontWeight.SemiBold)
                    Text(d.packageName, style = MaterialTheme.typography.labelSmall)
                    d.candidates.forEachIndexed { i, c ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(choice[d.packageName] == i, { choice = if (choice[d.packageName] == i) choice - d.packageName else choice + (d.packageName to i) })
                            Text("${c.label}: ${c.sourceUrl}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
