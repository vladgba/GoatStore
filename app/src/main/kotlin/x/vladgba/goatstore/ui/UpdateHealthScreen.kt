package x.vladgba.goatstore.ui

import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import x.vladgba.goatstore.core.App
import x.vladgba.goatstore.core.AppsRepository
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.core.UpdateHealth

/** Port of pages/update_health.dart: apps with update health warnings, ignored apps, and the global thresholds. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateHealthScreen(repo: AppsRepository, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val s = Settings.current
    val apps by repo.apps.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    fun bump() { tick++ }

    // Reasons computed as if the app were not ignored, so the ignored list can still show why it was flagged.
    fun rawReasons(a: App) = UpdateHealth.reasons(a.copy(updateHealthEnabled = true, updateHealthDismissedVersion = null), s)
    val shown = tick.let { apps.values.filter { !UpdateHealth.isHidden(it, s) } }
    val detected = shown.filter { UpdateHealth.reasons(it, s).isNotEmpty() }.sortedBy { it.finalName.lowercase() }
    val ignored = shown.filter { a ->
        !a.disabled && !a.hasPendingRepoRename && rawReasons(a).isNotEmpty() &&
            (!a.updateHealthEnabled || (a.updateHealthDismissedVersion != null && a.updateHealthDismissedVersion == a.latestVersion))
    }.sortedBy { it.finalName.lowercase() }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(R.string.update_health_f0f3)) }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Loc.t("Back")) } })
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                androidx.compose.runtime.key(tick) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val days = listOf(0, 30, 60, 90, 180, 365, 730).map { it.toString() to if (it == 0) "Off" else Loc.plural("day", it) }
                        val counts = listOf(0, 1, 2, 3, 5, 8, 10, 15, 20).map { it.toString() to if (it == 0) "Off" else "$it" }
                        DropdownField("Stale release check", days, s.updateHealthStaleReleaseDays.toString()) { s.updateHealthStaleReleaseDays = it.toInt(); bump() }
                        DropdownField("Stale version check", days, s.updateHealthStaleVersionDays.toString()) { s.updateHealthStaleVersionDays = it.toInt(); bump() }
                        DropdownField("Failed checks threshold", counts, s.updateHealthFailedChecksCount.toString()) { s.updateHealthFailedChecksCount = it.toInt(); bump() }
                        DropdownField("Filtered releases threshold", counts, s.updateHealthFilteredReleasesCount.toString()) { s.updateHealthFilteredReleasesCount = it.toInt(); bump() }
                        SwitchRow("Archived repository check", s.updateHealthArchivedEnabled) { s.updateHealthArchivedEnabled = it; bump() }
                        SwitchRow("Flag apps without an expected signing certificate hash", s.updateHealthMissingCertHashEnabled) { s.updateHealthMissingCertHashEnabled = it; bump() }
                        SwitchRow("Flag apps whose filters leave more than one APK", s.updateHealthMultipleApksEnabled) { s.updateHealthMultipleApksEnabled = it; bump() }
                        SwitchRow("Hide non-installed apps", s.updateHealthHideNonInstalled) { s.updateHealthHideNonInstalled = it; bump() }
                        SwitchRow("Show update health indicator", s.showUpdateHealthIndicator) { s.showUpdateHealthIndicator = it; bump() }
                    }
                }
            }
            item { Text(Loc.t("Apps with issues (%1\$s)", detected.size), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) }
            if (detected.isEmpty()) item { Text(stringResource(R.string.no_apps_have_update_health_issue_fe6b)) }
            items(detected, key = { "d_" + it.id }) { a ->
                HealthRow(a, UpdateHealth.reasons(a, s).map { it.label }, { onOpen(a.id) }) {
                    var menu by remember { mutableStateOf(false) }
                    IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, Loc.t("More")) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.ignore_for_this_version_1702)) }, { menu = false; repo.saveApps(listOf(a.copy(updateHealthDismissedVersion = a.latestVersion))) })
                        DropdownMenuItem({ Text(stringResource(R.string.ignore_permanently_4338)) }, { menu = false; repo.saveApps(listOf(a.copy(updateHealthEnabled = false))) })
                    }
                }
            }
            if (ignored.isNotEmpty()) item { Text(Loc.t("Ignored apps (%1\$s)", ignored.size), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) }
            items(ignored, key = { "i_" + it.id }) { a ->
                val note = if (!a.updateHealthEnabled) Loc.t("Ignored permanently") else Loc.t("Ignored for this version")
                HealthRow(a, listOf(note) + rawReasons(a).map { it.label }, { onOpen(a.id) }) {
                    IconButton({ repo.saveApps(listOf(a.copy(updateHealthEnabled = true, updateHealthDismissedVersion = null))) }) { Icon(Icons.Default.Restore, Loc.t("Restore")) }
                }
            }
        }
    }
}

@Composable
private fun HealthRow(a: App, lines: List<String>, onClick: () -> Unit, trailing: @Composable () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(a.finalName, style = MaterialTheme.typography.titleSmall)
                lines.forEach { Text(tr(it), style = MaterialTheme.typography.bodySmall) }
            }
            trailing()
        }
    }
}
