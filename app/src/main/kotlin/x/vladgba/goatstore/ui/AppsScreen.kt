package x.vladgba.goatstore.ui

import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.R
import androidx.compose.ui.res.stringResource
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import x.vladgba.goatstore.core.App
import x.vladgba.goatstore.core.AppListDensity
import x.vladgba.goatstore.core.AppsRepository
import x.vladgba.goatstore.core.GroupByMode
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.core.SortColumn
import x.vladgba.goatstore.core.SourceProvider
import x.vladgba.goatstore.core.UpdateHealth
import java.text.DateFormat
import java.util.Date

data class AppFilter(
    val text: String = "",
    val author: String = "",
    val id: String = "",
    val categories: Set<String> = emptySet(),
    val source: String = "",
    val updatesOnly: Boolean = false,
    val includeNonInstalled: Boolean = true,
    val includeInstalled: Boolean = true,
    val includeTrackOnly: Boolean = true,
    val includeDisabled: Boolean = true,
    val healthIssuesOnly: Boolean = false,
)

fun sourceName(app: App): String = runCatching { SourceProvider.getSource(app.url, app.overrideSource).name }.getOrDefault("?")

@OptIn(ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AppsScreen(repo: AppsRepository, onOpen: (String) -> Unit, toast: (String) -> Unit) {
    val s = Settings.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val apps by repo.apps.collectAsState()
    val progress by repo.progress.collectAsState()
    val checking by repo.checking.collectAsState()
    var filter by remember { mutableStateOf(AppFilter()) }
    var showFilter by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    var menu by remember { mutableStateOf(false) }
    var categorize by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var sortVersion by remember { mutableStateOf(0) }
    val collapsed = remember { mutableStateListOf<String>() }
    val haptic = LocalHapticFeedback.current
    var removeCandidate by remember { mutableStateOf<App?>(null) }

    val list = remember(apps, filter, sortVersion) {
        var l = apps.values.filter { a ->
            val up = repo.isUpdateable(a)
            (filter.text.isBlank() || a.finalName.contains(filter.text, true) || a.finalAuthor.contains(filter.text, true) || a.id.contains(filter.text, true)) &&
                (filter.author.isBlank() || a.finalAuthor.contains(filter.author, true)) &&
                (filter.id.isBlank() || a.id.contains(filter.id, true)) &&
                (filter.categories.isEmpty() || a.categories.any { it in filter.categories }) &&
                (filter.source.isBlank() || sourceName(a) == filter.source) &&
                (!filter.updatesOnly || up) &&
                (filter.includeNonInstalled || a.installedVersion != null) &&
                (filter.includeInstalled || a.installedVersion == null) &&
                (filter.includeTrackOnly || !a.trackOnly) &&
                (filter.includeDisabled || !a.disabled) &&
                (!filter.healthIssuesOnly || UpdateHealth.reasons(a, s).isNotEmpty())
        }
        l = when (s.sortColumn) {
            SortColumn.ADDED -> l.sortedBy { it.addedAt }
            SortColumn.NAME_AUTHOR -> l.sortedWith(compareBy({ it.finalName.lowercase() }, { it.finalAuthor.lowercase() }))
            SortColumn.AUTHOR_NAME -> l.sortedWith(compareBy({ it.finalAuthor.lowercase() }, { it.finalName.lowercase() }))
            SortColumn.RELEASE_DATE -> l.sortedBy { it.releaseDate ?: 0 }
        }
        if (!s.sortAscending) l = l.reversed()
        if (s.buryNonInstalled) l = l.sortedBy { it.installedVersion == null && !it.trackOnly }
        if (s.pinUpdates) l = l.sortedBy { !repo.isUpdateable(it) }
        l.sortedBy { !it.pinned }
    }
    val groups: List<Pair<String, List<App>>> = remember(list, s.groupBy) {
        when (s.groupBy) {
            GroupByMode.NONE -> listOf("" to list)
            GroupByMode.CATEGORY -> list.flatMap { a -> a.categories.ifEmpty { listOf("No category") }.map { it to a } }
                .groupBy({ it.first }, { it.second }).toSortedMap().toList()
            GroupByMode.SOURCE -> list.groupBy { sourceName(it) }.toSortedMap().toList()
        }
    }
    val updatesCount = apps.values.count { repo.isUpdateable(it) && !it.trackOnly }
    val selApps = selected.mapNotNull { apps[it] }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = filter.text, onValueChange = { filter = filter.copy(text = it) },
                placeholder = { Text(Loc.t("Search %1\$s apps", apps.size)) }, singleLine = true, modifier = Modifier.weight(1f),
                trailingIcon = if (filter.text.isNotEmpty()) ({ IconButton({ filter = filter.copy(text = "") }) { Icon(Icons.Default.Close, "Clear") } }) else null,
            )
            IconButton({ showFilter = true }) {
                Icon(Icons.Default.FilterList, Loc.t("Filter"), tint = if (filter != AppFilter(text = filter.text)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
            IconButton({ scope.launch { val e = repo.checkUpdates(); toast(if (e.isEmpty()) Loc.t("Checked for updates") else Loc.t("%1\$s checks failed", e.size)) } }, enabled = !checking) {
                Icon(Icons.Default.Refresh, Loc.t("Check for updates"))
            }
        }
        if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (selected.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} selected", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                IconButton({ if (selected.size == list.size) selected.clear() else { selected.clear(); selected.addAll(list.map { it.id }) } }) { Icon(Icons.Default.SelectAll, Loc.t("Select all")) }
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, Loc.t("Actions")) }
                IconButton({ selected.clear() }) { Icon(Icons.Default.Close, Loc.t("Clear selection")) }
                DropdownMenu(menu, { menu = false }) {
                    val item: @Composable (String, () -> Unit) -> Unit = { label, action -> DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; action() }) }
                    item(Loc.t("Install or update selected")) {
                        val ids = selApps.filter { !it.trackOnly && (it.installedVersion == null || repo.isUpdateable(it)) }.map { it.id }
                        scope.launch { val e = repo.downloadAndInstallMany(ids); toast(if (e.isEmpty()) Loc.t("Done") else Loc.t("%1\$s failed: %2\$s", e.size, e.values.first().message)) }
                    }
                    item(Loc.t("Check selected for updates")) { scope.launch { val e = repo.checkUpdates(selected.toList()); toast(if (e.isEmpty()) Loc.t("Checked") else "${e.size} failed") } }
                    item(Loc.t("Mark selected as updated")) { repo.markUpdated(selected.toList(), true) }
                    item(Loc.t("Mark selected as not installed")) { repo.markUpdated(selected.toList(), false) }
                    item(Loc.t("Pin or unpin selected")) { val pin = selApps.any { !it.pinned }; repo.saveApps(selApps.map { it.copy(pinned = pin) }) }
                    item(Loc.t("Enable or disable checks")) { val dis = selApps.any { !it.disabled }; repo.saveApps(selApps.map { it.copy(disabled = dis) }) }
                    item(Loc.t("Toggle update health warnings")) { val en = selApps.any { !it.updateHealthEnabled }; repo.saveApps(selApps.map { it.copy(updateHealthEnabled = en) }) }
                    item(Loc.t("Categorize selected")) { categorize = true }
                    item(Loc.t("Share app URLs")) { share(ctx, selApps.joinToString("\n") { it.url }) }
                    item(Loc.t("Share as GoatStore/Obtainium JSON")) {
                        val arr = org.json.JSONArray(); selApps.forEach { arr.put(it.toJson()) }
                        share(ctx, org.json.JSONObject().put("apps", arr).toString())
                    }
                    item(Loc.t("Share obtainium:// add links")) { share(ctx, selApps.joinToString("\n") { "obtainium://add/${it.url}" }) }
                    item(Loc.t("Open source pages")) { selApps.take(10).forEach { openSiteUrl(ctx, it.url) } }
                    item(Loc.t("Remove selected")) { confirmDelete = true }
                }
            }
        } else if (updatesCount > 0 && s.actionBannerMode != x.vladgba.goatstore.core.ActionBannerMode.NONE) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Loc.t("%1\$s updates available", updatesCount), Modifier.weight(1f))
                TextButton({
                    val ids = apps.values.filter { repo.isUpdateable(it) && !it.trackOnly }.map { it.id }
                    scope.launch { val e = repo.downloadAndInstallMany(ids); toast(if (e.isEmpty()) Loc.t("Updated %1\$s apps", ids.size) else "${e.size} failed") }
                }) { Text(stringResource(R.string.update_all_7180)) }
            }
        }
        if (apps.isEmpty()) {
            Text(stringResource(R.string.no_apps_yet_add_one_from_the_add_7f25), Modifier.padding(24.dp))
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (s.appListDensity == AppListDensity.DENSE) 2.dp else 6.dp)) {
            for ((g, gl) in groups) {
                if (g.isNotEmpty()) item(key = "g_$g") {
                    Row(Modifier.fillMaxWidth().combinedClickable(onClick = { if (g in collapsed) collapsed.remove(g) else collapsed.add(g) }).padding(horizontal = 12.dp, vertical = 6.dp)) {
                        val color = s.categories[g]?.let { Color(it) } ?: MaterialTheme.colorScheme.primary
                        Text("$g (${gl.size})", color = color, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(if (g in collapsed) "show" else "hide", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (g !in collapsed) items(gl, key = { "${g}_${it.id}" }) { a ->
                    val canInstall = !a.trackOnly && (a.installedVersion == null || repo.isUpdateable(a))
                    SwipeableRow(
                        enabled = !s.disableSwipeActions && progress[a.id] == null && selected.isEmpty(),
                        canInstall = canInstall,
                        onInstall = { scope.launch { runCatching { repo.downloadAndInstall(a.id) }.onFailure { toast("${a.finalName}: ${it.message}") } } },
                        onRemove = { removeCandidate = a },
                        haptic = haptic, tactile = s.tactileFeedbackEnabled,
                    ) { AppRow(
                        a, repo.isUpdateable(a), progress[a.id], a.id in selected, s.appListDensity,
                        healthIssue = s.showUpdateHealthIndicator && UpdateHealth.reasons(a, s).isNotEmpty(),
                        onClick = { if (selected.isNotEmpty()) { if (a.id in selected) selected.remove(a.id) else selected.add(a.id) } else onOpen(a.id) },
                        onLongClick = { if (s.tactileFeedbackEnabled) haptic.performHapticFeedback(HapticFeedbackType.LongPress); if (a.id in selected) selected.remove(a.id) else selected.add(a.id) },
                        onUpdate = { scope.launch { runCatching { repo.downloadAndInstall(a.id) }.onFailure { toast("${a.finalName}: ${it.message}") } } },
                        highlight = s.highlightTouchTargets,
                    ) }
                }
            }
            item { Spacer(Modifier.heightIn(min = 80.dp)) }
        }
    }

    if (showFilter) FilterDialog(filter, apps.values.flatMap { it.categories }.distinct().sorted(), apps.values.map { sourceName(it) }.distinct().sorted(), { showFilter = false; sortVersion++ }) { filter = it }
    if (categorize) CategoryPickerDialog(selApps.flatMap { it.categories }.toSet(), { categorize = false }) { cats ->
        repo.saveApps(selApps.map { it.copy(categories = cats.toList()) }); categorize = false
    }
    removeCandidate?.let { a ->
        AlertDialog(
            onDismissRequest = { removeCandidate = null },
            title = { Text(Loc.t("Remove %1\$s?", a.finalName)) },
            text = { Text(stringResource(R.string.it_will_no_longer_be_tracked_the_d7c9)) },
            confirmButton = { TextButton({ repo.removeApps(listOf(a.id)); removeCandidate = null }) { Text(stringResource(R.string.remove_1063)) } },
            dismissButton = { TextButton({ removeCandidate = null }) { Text(stringResource(R.string.cancel_ea47)) } },
        )
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(Loc.t("Remove %1\$s apps?", selected.size)) },
        text = { Text(stringResource(R.string.they_will_no_longer_be_tracked_i_1bc4)) },
        confirmButton = { TextButton({ repo.removeApps(selected.toList()); selected.clear(); confirmDelete = false }) { Text(stringResource(R.string.remove_1063)) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.cancel_ea47)) } },
    )
}

fun share(ctx: Context, text: String) {
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppRow(
    a: App, updateable: Boolean, progress: Int?, selected: Boolean, density: AppListDensity, healthIssue: Boolean,
    onClick: () -> Unit, onLongClick: () -> Unit, onUpdate: () -> Unit, highlight: Boolean = false,
) {
    val pad = when (density) { AppListDensity.STANDARD -> 12.dp; AppListDensity.COMPACT -> 8.dp; AppListDensity.DENSE -> 4.dp }
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp)
            .then(if (highlight) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CardDefaults.shape) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        colors = CardDefaults.cardColors(containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(pad)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (density != AppListDensity.DENSE) {
                    AppIcon(a, Modifier.size(if (density == AppListDensity.STANDARD) 44.dp else 32.dp).clip(RoundedCornerShape(10.dp)))
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (a.pinned) Icon(Icons.Default.PushPin, Loc.t("Pinned"), Modifier.size(14.dp))
                        Text(a.finalName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (healthIssue) Icon(Icons.Default.Warning, Loc.t("Update health issue"), Modifier.size(14.dp).padding(start = 2.dp), tint = MaterialTheme.colorScheme.error)
                    }
                    Text("by ${a.finalAuthor}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val status = when {
                        a.disabled -> Loc.t("Checks disabled")
                        a.hasPendingRepoRename -> Loc.t("Repository renamed")
                        a.trackOnly && updateable -> Loc.t("New version %1\$s", a.latestVersion)
                        updateable -> "${a.installedVersion} to ${a.latestVersion}"
                        a.installedVersion == null -> if (a.trackOnly) Loc.t("Tracking %1\$s", a.latestVersion) else Loc.t("Not installed (%1\$s)", a.latestVersion)
                        else -> a.installedVersion
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall, color = if (updateable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    if (density == AppListDensity.STANDARD) {
                        val date = a.releaseDate?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) }
                        val extra = listOfNotNull(date, a.categories.takeIf { it.isNotEmpty() }?.joinToString(", "), a.lastError?.let { Loc.t("Error: %1\$s", it) }).joinToString(" · ")
                        if (extra.isNotEmpty()) Text(extra, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (a.lastError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (updateable && !a.trackOnly && progress == null) TextButton(onUpdate) { Text(if (a.installedVersion == null) Loc.t("Install") else Loc.t("Update")) }
                if (a.trackOnly) Badge { Text(stringResource(R.string.track_92ea)) }
            }
            if (progress != null) LinearProgressIndicator(
                progress = { if (progress < 0) 0f else progress / 100f }, Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
    }
}

@Composable
fun AppIcon(a: App, modifier: Modifier) {
    val ctx = LocalContext.current
    val bmp = remember(a.id, a.installedVersion) {
        runCatching { ctx.packageManager.getApplicationIcon(a.id) }.getOrNull()?.let { d ->
            val b = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(b); d.setBounds(0, 0, 96, 96); d.draw(c)
            b.asImageBitmap()
        }
    }
    if (bmp != null) androidx.compose.foundation.Image(bmp, a.finalName, modifier)
    else RemoteAppIcon(a.iconUrl ?: "", a.finalName, modifier)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FilterDialog(f: AppFilter, categories: List<String>, sources: List<String>, onDismiss: () -> Unit, onChange: (AppFilter) -> Unit) {
    val s = Settings.current
    var sortCol by remember { mutableStateOf(s.sortColumn) }
    var asc by remember { mutableStateOf(s.sortAscending) }
    var group by remember { mutableStateOf(s.groupBy) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.filter_sort_and_group_9860)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(f.author, { onChange(f.copy(author = it)) }, label = { Text(stringResource(R.string.author_a517)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(f.id, { onChange(f.copy(id = it)) }, label = { Text(stringResource(R.string.app_id_81ee)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                DropdownField("Source", listOf("" to "Any") + sources.map { it to it }, f.source) { onChange(f.copy(source = it)) }
                if (categories.isNotEmpty()) {
                    Text(stringResource(R.string.categories_af1b), style = MaterialTheme.typography.labelLarge)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        categories.forEach { c -> FilterChip(c in f.categories, { onChange(f.copy(categories = if (c in f.categories) f.categories - c else f.categories + c)) }, { Text(c) }) }
                    }
                }
                SwitchRow("Updates only", f.updatesOnly) { onChange(f.copy(updatesOnly = it)) }
                SwitchRow("Show not installed", f.includeNonInstalled) { onChange(f.copy(includeNonInstalled = it)) }
                SwitchRow("Show installed", f.includeInstalled) { onChange(f.copy(includeInstalled = it)) }
                SwitchRow("Show track-only", f.includeTrackOnly) { onChange(f.copy(includeTrackOnly = it)) }
                SwitchRow("Show disabled", f.includeDisabled) { onChange(f.copy(includeDisabled = it)) }
                SwitchRow("Only apps with update health issues", f.healthIssuesOnly) { onChange(f.copy(healthIssuesOnly = it)) }
                DropdownField("Sort by", SortColumn.entries.map { it.name to it.label }, sortCol.name) { sortCol = SortColumn.valueOf(it); s.sortColumn = sortCol }
                SwitchRow("Ascending", asc) { asc = it; s.sortAscending = it }
                DropdownField("Group by", GroupByMode.entries.map { it.name to it.label }, group.name) { group = GroupByMode.valueOf(it); s.groupBy = group }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.done_f929)) } },
        dismissButton = { TextButton({ onChange(AppFilter(text = f.text)) }) { Text(stringResource(R.string.reset_526d)) } },
    )
}

@Composable
fun CategoryPickerDialog(initial: Set<String>, onDismiss: () -> Unit, onSave: (Set<String>) -> Unit) {
    val s = Settings.current
    var cats by remember { mutableStateOf(s.categories) }
    var chosen by remember { mutableStateOf(initial) }
    var newCat by remember { mutableStateOf("") }
    val palette = listOf(0xFFE57373, 0xFF64B5F6, 0xFF81C784, 0xFFFFB74D, 0xFFBA68C8, 0xFF4DB6AC, 0xFFF06292, 0xFFA1887F).map { it.toInt() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.categories_af1b)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                cats.keys.sorted().forEach { c ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(c in chosen, { chosen = if (it) chosen + c else chosen - c })
                        Text(c, Modifier.weight(1f), color = Color(cats[c] ?: 0))
                        IconButton({ cats = cats - c; s.categories = cats; chosen = chosen - c }) { Icon(Icons.Default.Close, Loc.t("Delete category")) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(newCat, { newCat = it }, label = { Text(stringResource(R.string.new_category_5201)) }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton({
                        val n = newCat.trim()
                        if (n.isNotEmpty()) { cats = cats + (n to palette[cats.size % palette.size]); s.categories = cats; chosen = chosen + n; newCat = "" }
                    }) { Text(stringResource(R.string.add_ec21)) }
                }
            }
        },
        confirmButton = { TextButton({ onSave(chosen) }) { Text(stringResource(R.string.save_c9cc)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel_ea47)) } },
    )
}

/** Obtainium-style swipe: right installs or updates, left asks to remove. The row always snaps back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableRow(
    enabled: Boolean, canInstall: Boolean, onInstall: () -> Unit, onRemove: () -> Unit,
    haptic: HapticFeedback, tactile: Boolean, content: @Composable () -> Unit,
) {
    if (!enabled) { content(); return }
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        when (v) {
            SwipeToDismissBoxValue.StartToEnd -> if (canInstall) { if (tactile) haptic.performHapticFeedback(HapticFeedbackType.LongPress); onInstall() }
            SwipeToDismissBoxValue.EndToStart -> { if (tactile) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onRemove() }
            else -> {}
        }
        false
    })
    SwipeToDismissBox(
        state,
        backgroundContent = {
            val cs = MaterialTheme.colorScheme
            when (state.dismissDirection) {
                SwipeToDismissBoxValue.StartToEnd -> if (canInstall) Row(Modifier.fillMaxSize().background(cs.primaryContainer).padding(start = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.InstallMobile, null, tint = cs.onPrimaryContainer)
                }
                SwipeToDismissBoxValue.EndToStart -> Row(Modifier.fillMaxSize().background(cs.errorContainer).padding(end = 24.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.DeleteOutline, null, tint = cs.onErrorContainer)
                }
                else -> {}
            }
        },
        content = { content() },
    )
}
