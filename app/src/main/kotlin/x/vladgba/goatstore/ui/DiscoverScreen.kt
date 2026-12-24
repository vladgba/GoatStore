package x.vladgba.goatstore.ui

import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import x.vladgba.goatstore.model.StoreAppItem
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiscoverScreen(
    storeApps: List<StoreAppItem>,
    isRefreshing: Boolean,
    statusText: String,
    installedVersions: Map<String, String?>,
    onRefreshRepos: () -> Unit,
    onInstallStoreApp: (StoreAppItem) -> Unit,
    onTrackStoreApp: (StoreAppItem) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    // Null shows the shelves home; otherwise a full list (a shelf's "see all" or a category).
    var listMode by remember { mutableStateOf<DiscoverList?>(null) }
    var selectedApp by remember { mutableStateOf<StoreAppItem?>(null) }

    // One entry per package: the same app can be in several repos, keep the newest build.
    val unique = remember(storeApps) {
        storeApps.groupBy { it.packageName }.values.map { list -> list.maxBy { it.versionCode } }
    }
    val recentlyAdded = remember(unique) { unique.filter { it.added > 0 }.sortedByDescending { it.added } }
    val recentlyUpdated = remember(unique) { unique.filter { it.lastUpdated > 0 }.sortedByDescending { it.lastUpdated } }
    val installed = remember(unique, installedVersions) { unique.filter { installedVersions[it.packageName] != null } }
    val topCategories = remember(unique) {
        unique.flatMap { it.categories }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
    }

    BackHandler(enabled = listMode != null || searching) {
        if (searching) { searching = false; query = "" } else listMode = null
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        ) {
            if (listMode != null && !searching) {
                IconButton(onClick = { listMode = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Loc.t("Back")) }
            }
            if (searching) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.search_f_droid_izzyondroid_ac0e)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = { IconButton(onClick = { searching = false; query = "" }) { Icon(Icons.Default.Close, Loc.t("Close")) } },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Text(
                    listMode?.title ?: Loc.t("Discover"),
                    style = if (listMode == null) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, Loc.t("Search")) }
            }
            IconButton(onClick = onRefreshRepos, enabled = !isRefreshing) {
                if (isRefreshing) CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                else Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh_repos_2c4e))
            }
        }

        if (statusText.isNotBlank()) {
            Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
        }

        if (unique.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (isRefreshing) Loc.t("Loading F-Droid repositories...") else Loc.t("No apps loaded yet"), style = MaterialTheme.typography.bodyLarge)
                    if (!isRefreshing) {
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onRefreshRepos) { Text(stringResource(R.string.fetch_repositories_dbd9)) }
                    }
                }
            }
        } else if (searching || listMode != null) {
            val q = query.trim().lowercase()
            val base = when {
                searching -> unique
                else -> listMode!!.items(unique, recentlyAdded, recentlyUpdated, installed)
            }
            val shown = remember(base, q) {
                if (q.isEmpty()) base else base.filter {
                    it.name.lowercase().contains(q) || it.packageName.lowercase().contains(q) || it.summary.lowercase().contains(q)
                }
            }
            LazyColumn(contentPadding = PaddingValues(vertical = 8.dp), modifier = Modifier.fillMaxSize()) {
                if (searching && q.isEmpty()) {
                    item {
                        Text(Loc.t("Categories"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            topCategories.forEach { c ->
                                AssistChip(onClick = { searching = false; listMode = DiscoverList.Category(c) }, label = { Text(c) })
                            }
                        }
                    }
                } else {
                    items(shown, key = { it.packageName }) { item ->
                        DiscoverRow(item, installedVersions[item.packageName], { selectedApp = item }, { onInstallStoreApp(item) })
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.fillMaxSize()) {
                if (installed.isNotEmpty()) item("installed") {
                    Shelf(Loc.t("Installed from catalog"), installed.take(12), installedVersions, { listMode = DiscoverList.Installed }, { selectedApp = it })
                }
                if (recentlyAdded.isNotEmpty()) item("added") {
                    Shelf(Loc.t("Recently added"), recentlyAdded.take(12), installedVersions, { listMode = DiscoverList.RecentlyAdded }, { selectedApp = it })
                }
                if (recentlyUpdated.isNotEmpty()) item("updated") {
                    Shelf(Loc.t("Recently updated"), recentlyUpdated.take(12), installedVersions, { listMode = DiscoverList.RecentlyUpdated }, { selectedApp = it })
                }
                items(topCategories.take(8), key = { "cat:$it" }) { c ->
                    val catApps = remember(unique, c) { unique.filter { c in it.categories }.sortedByDescending { it.lastUpdated } }
                    Shelf(c, catApps.take(12), installedVersions, { listMode = DiscoverList.Category(c) }, { selectedApp = it })
                }
                item("all") {
                    TextButton(onClick = { listMode = DiscoverList.All }, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text(Loc.t("All apps (%1\$s)", unique.size))
                    }
                }
            }
        }
    }

    selectedApp?.let { app ->
        val context = LocalContext.current
        val siteUrl = app.sourceUrl.ifBlank {
            "https://f-droid.org/packages/${app.packageName}/"
        }
        val rawDesc = remember(app) {
            app.description.ifBlank { app.summary }
        }
        AlertDialog(
            onDismissRequest = { selectedApp = null },
            title = { Text(app.name) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        buildString {
                            append("${app.packageName} • v${app.latestVersion} (${app.repoName})")
                            val sz = formatBytes(app.apkSizeBytes)
                            if (sz.isNotBlank()) append(" • $sz")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(8.dp))
                    RichDescriptionText(rawDesc)
                }
            },
            confirmButton = {
                Button(onClick = {
                    onInstallStoreApp(app)
                    selectedApp = null
                }) {
                    Text(stringResource(R.string.install_3498))
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { openSiteUrl(context, siteUrl) }) {
                        Text(stringResource(R.string.open_site_0fdc))
                    }
                    OutlinedButton(onClick = {
                        onTrackStoreApp(app)
                        selectedApp = null
                    }) {
                        Text(stringResource(R.string.track_92ea))
                    }
                    TextButton(onClick = { selectedApp = null }) {
                        Text(stringResource(R.string.close_d3d2))
                    }
                }
            },
        )
    }
}

private sealed class DiscoverList(val title: String) {
    data object All : DiscoverList(Loc.t("All apps"))
    data object Installed : DiscoverList(Loc.t("Installed from catalog"))
    data object RecentlyAdded : DiscoverList(Loc.t("Recently added"))
    data object RecentlyUpdated : DiscoverList(Loc.t("Recently updated"))
    data class Category(val name: String) : DiscoverList(name)

    fun items(all: List<StoreAppItem>, added: List<StoreAppItem>, updated: List<StoreAppItem>, installed: List<StoreAppItem>) = when (this) {
        All -> all.sortedBy { it.name.lowercase() }
        Installed -> installed
        RecentlyAdded -> added
        RecentlyUpdated -> updated
        is Category -> all.filter { name in it.categories }.sortedByDescending { it.lastUpdated }
    }
}

/** A titled horizontal row of app tiles with a chevron opening the full list. */
@Composable
private fun Shelf(
    title: String,
    items: List<StoreAppItem>,
    installedVersions: Map<String, String?>,
    onSeeAll: () -> Unit,
    onOpen: (StoreAppItem) -> Unit,
) {
    if (items.isEmpty()) return
    Column(Modifier.padding(top = 12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable(onClick = onSeeAll).padding(start = 16.dp, end = 4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = onSeeAll) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, Loc.t("See all"), tint = MaterialTheme.colorScheme.primary)
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(items, key = { it.packageName }) { item ->
                Column(Modifier.width(80.dp).clickable { onOpen(item) }) {
                    Box {
                        RemoteAppIcon(item.iconUrl, item.name, Modifier.size(80.dp).clip(RoundedCornerShape(18.dp)))
                        if (installedVersions[item.packageName] != null) {
                            Icon(
                                Icons.Default.CheckCircle, Loc.t("Installed"),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp)
                                    .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(formatBytes(item.apkSizeBytes).ifBlank { item.latestVersion }, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun DiscoverRow(item: StoreAppItem, installedVer: String?, onOpen: () -> Unit, onInstall: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        RemoteAppIcon(item.iconUrl, item.name, Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.summary.ifBlank { item.packageName }, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                buildString {
                    append("v${item.latestVersion}")
                    formatBytes(item.apkSizeBytes).takeIf { it.isNotBlank() }?.let { append(" • $it") }
                    append(" • ${item.repoName}")
                    if (installedVer != null) append(Loc.t(" (Installed: %1\$s)", installedVer))
                },
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onInstall) { Icon(Icons.Default.Add, contentDescription = stringResource(R.string.install_3498)) }
    }
}
