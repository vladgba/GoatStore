package x.vladgba.goatstore

import x.vladgba.goatstore.core.defaultValues
import x.vladgba.goatstore.core.Loc
import x.vladgba.goatstore.R
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ImportExport
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import x.vladgba.goatstore.ui.UpdateHealthScreen
import x.vladgba.goatstore.ui.PinnedCertificatesScreen
import x.vladgba.goatstore.core.ColourSchemeMode
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.Typography
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import x.vladgba.goatstore.core.App
import x.vladgba.goatstore.core.AppFont
import x.vladgba.goatstore.core.AppsRepository
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.core.SourceProvider
import x.vladgba.goatstore.core.ThemeMode
import x.vladgba.goatstore.core.jsonToMap
import x.vladgba.goatstore.data.AppDatabase
import x.vladgba.goatstore.model.StoreAppItem
import x.vladgba.goatstore.network.SourceFetcher
import x.vladgba.goatstore.ui.AddAppScreen
import x.vladgba.goatstore.ui.AppDetailScreen
import x.vladgba.goatstore.ui.AppsScreen
import x.vladgba.goatstore.ui.DiscoverScreen
import x.vladgba.goatstore.ui.ImportExportScreen
import x.vladgba.goatstore.ui.InstalledImportScreen
import x.vladgba.goatstore.ui.LogsScreen
import x.vladgba.goatstore.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    /** URL coming from a share intent or an obtainium:// link. */
    val incomingUrl = MutableStateFlow<String?>(null)
    val incomingJson = MutableStateFlow<String?>(null)

    override fun attachBaseContext(base: android.content.Context) {
        // Android 13+ handles per-app language through LocaleManager; older versions need a wrapped context.
        val tag = if (Build.VERSION.SDK_INT < 33) Settings.get(base).forcedLocale else ""
        if (tag.isBlank()) return super.attachBaseContext(base)
        val conf = android.content.res.Configuration(base.resources.configuration)
        conf.setLocale(java.util.Locale.forLanguageTag(tag))
        super.attachBaseContext(base.createConfigurationContext(conf))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        handleIntent(intent)
        val repo = AppsRepository.get(applicationContext)
        x.vladgba.goatstore.ui.applyForcedLocale(this, Settings.get(this).forcedLocale)
        setContent { Root(repo, this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onPause() {
        super.onPause()
        x.vladgba.goatstore.core.AppContext.foreground = false
    }

    override fun onResume() {
        super.onResume()
        x.vladgba.goatstore.core.AppContext.foreground = true
        AppsRepository.get(applicationContext).scope.launch { AppsRepository.get(applicationContext).refreshInstallStatus() }
    }

    private fun handleIntent(i: Intent?) {
        i ?: return
        when (i.action) {
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.let { t ->
                Regex("https?://\\S+").find(t)?.value?.let { incomingUrl.value = it }
            }
            Intent.ACTION_VIEW -> {
                val data = i.data ?: return
                if (data.scheme == "obtainium" || data.scheme == "goatstore") {
                    val raw = data.toString().substringAfter("://")
                    when {
                        raw.startsWith("add/") -> incomingUrl.value = raw.removePrefix("add/")
                        raw.startsWith("app/") -> incomingJson.value = java.net.URLDecoder.decode(raw.removePrefix("app/"), "UTF-8")
                        raw.startsWith("apps/") -> incomingJson.value = java.net.URLDecoder.decode(raw.removePrefix("apps/"), "UTF-8")
                    }
                } else runCatching {
                    contentResolver.openInputStream(data)?.bufferedReader()?.readText()?.let { incomingJson.value = it }
                }
            }
        }
    }
}

@Composable
private fun Root(repo: AppsRepository, activity: MainActivity) {
    val s = Settings.current
    var themeTick by remember { mutableIntStateOf(0) }
    val dark = when (s.theme) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
    val ctx = LocalContext.current
    val scheme = remember(themeTick, dark) {
        val mode = s.colourSchemeMode
        var c = if (mode == ColourSchemeMode.MATERIAL_YOU && Build.VERSION.SDK_INT >= 31) { if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx) }
        else seededScheme(Color(s.themeColor), dark, mode)
        if (dark && s.useBlackTheme) c = c.copy(background = Color.Black, surface = Color.Black, surfaceContainer = Color(0xFF111111))
        c
    }
    val typography = remember(themeTick) {
        val family = when (s.appFont) {
            AppFont.MONTSERRAT -> FontFamily(androidx.compose.ui.text.font.Font(R.font.montserrat_regular))
            AppFont.DEFAULT -> FontFamily.Default
            AppFont.DETECTED_SYSTEM -> deviceFontFamily()
        }
        val base = Typography()
        Typography(
            displayLarge = base.displayLarge.copy(fontFamily = family), displayMedium = base.displayMedium.copy(fontFamily = family), displaySmall = base.displaySmall.copy(fontFamily = family),
            headlineLarge = base.headlineLarge.copy(fontFamily = family), headlineMedium = base.headlineMedium.copy(fontFamily = family), headlineSmall = base.headlineSmall.copy(fontFamily = family),
            titleLarge = base.titleLarge.copy(fontFamily = family), titleMedium = base.titleMedium.copy(fontFamily = family), titleSmall = base.titleSmall.copy(fontFamily = family),
            bodyLarge = base.bodyLarge.copy(fontFamily = family), bodyMedium = base.bodyMedium.copy(fontFamily = family), bodySmall = base.bodySmall.copy(fontFamily = family),
            labelLarge = base.labelLarge.copy(fontFamily = family), labelMedium = base.labelMedium.copy(fontFamily = family), labelSmall = base.labelSmall.copy(fontFamily = family),
        )
    }
    MaterialTheme(colorScheme = scheme, typography = typography) { Main(repo, activity, themeTick) { themeTick++ } }
}

/** The font the phone's own interface uses; falls back to Android's default. */
private fun deviceFontFamily(): FontFamily {
    val res = android.content.res.Resources.getSystem()
    val id = res.getIdentifier("config_bodyFontFamily", "string", "android")
    val name = if (id != 0) res.getString(id) else ""
    if (name.isBlank()) return FontFamily.Default
    return FontFamily(android.graphics.Typeface.create(name, android.graphics.Typeface.NORMAL))
}

/** Builds a scheme from the seed colour. Vibrant boosts saturation, Expressive shifts secondary and tertiary hues. */
private fun seededScheme(seed: Color, dark: Boolean, mode: ColourSchemeMode): ColorScheme {
    fun shift(c: Color, hueDelta: Float, sat: Float?, value: Float?): Color {
        val hsv = FloatArray(3); android.graphics.Color.colorToHSV(c.toArgb(), hsv)
        hsv[0] = (hsv[0] + hueDelta + 360f) % 360f
        if (sat != null) hsv[1] = sat
        if (value != null) hsv[2] = value
        return Color(android.graphics.Color.HSVToColor(hsv))
    }
    val boosted = if (mode == ColourSchemeMode.VIBRANT) shift(seed, 0f, 1f, 0.85f) else seed
    val primary = if (dark) shift(boosted, 0f, null, 0.9f).let { Color((it.red + 1f) / 2f, (it.green + 1f) / 2f, (it.blue + 1f) / 2f) } else boosted
    val base = if (dark) darkColorScheme(primary = primary) else lightColorScheme(primary = primary)
    return when (mode) {
        ColourSchemeMode.EXPRESSIVE -> base.copy(secondary = shift(primary, 40f, null, null), tertiary = shift(primary, -70f, null, null))
        ColourSchemeMode.VIBRANT -> base.copy(secondary = shift(primary, 20f, null, null), tertiary = shift(primary, 120f, null, null))
        ColourSchemeMode.MONOCHROME -> monochrome(if (dark) darkColorScheme() else lightColorScheme(), dark)
        else -> base
    }
}

/** Removes the hue from every role; errors keep their colour so that problems stay visible. */
private fun monochrome(c: ColorScheme, dark: Boolean): ColorScheme {
    fun g(x: Color) = androidx.core.graphics.ColorUtils.calculateLuminance(x.toArgb()).let { y ->
        val v = if (y <= 0.0031308) 12.92 * y else 1.055 * Math.pow(y, 1 / 2.4) - 0.055
        Color(v.toFloat(), v.toFloat(), v.toFloat())
    }
    val strong = if (dark) Color.White else Color.Black
    val onStrong = if (dark) Color.Black else Color.White
    return c.copy(
        primary = strong, onPrimary = onStrong, primaryContainer = g(c.primaryContainer), onPrimaryContainer = g(c.onPrimaryContainer), inversePrimary = g(c.inversePrimary),
        secondary = g(c.secondary), onSecondary = g(c.onSecondary), secondaryContainer = g(c.secondaryContainer), onSecondaryContainer = g(c.onSecondaryContainer),
        tertiary = g(c.tertiary), onTertiary = g(c.onTertiary), tertiaryContainer = g(c.tertiaryContainer), onTertiaryContainer = g(c.onTertiaryContainer),
        background = if (dark) g(c.background) else Color.White, onBackground = strong, surface = if (dark) g(c.surface) else Color.White, onSurface = strong,
        surfaceVariant = g(c.surfaceVariant), onSurfaceVariant = g(c.onSurfaceVariant), surfaceTint = g(c.surfaceTint),
        inverseSurface = g(c.inverseSurface), inverseOnSurface = g(c.inverseOnSurface), outline = g(c.outline), outlineVariant = g(c.outlineVariant),
        surfaceBright = g(c.surfaceBright), surfaceDim = g(c.surfaceDim), surfaceContainer = g(c.surfaceContainer), surfaceContainerHigh = g(c.surfaceContainerHigh),
        surfaceContainerHighest = g(c.surfaceContainerHighest), surfaceContainerLow = g(c.surfaceContainerLow), surfaceContainerLowest = g(c.surfaceContainerLowest),
    )
}

@Composable
private fun Main(repo: AppsRepository, activity: MainActivity, themeTick: Int, onThemeChanged: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    fun toast(m: String) { scope.launch { snackbar.showSnackbar(m) } }
    var tab by remember { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<String?>(null) }
    var overlay by remember { mutableStateOf<String?>(null) }
    val apps by repo.apps.collectAsState()
    val incoming by activity.incomingUrl.collectAsState()
    val incomingJson by activity.incomingJson.collectAsState()

    // Discover (F-Droid catalog) state, GoatStore extension.
    val db = remember { AppDatabase(ctx) }
    var storeApps by remember { mutableStateOf(db.getCachedStoreApps()) }
    var storeBusy by remember { mutableStateOf(false) }
    var storeStatus by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if (Settings.current.checkOnStart) runCatching { repo.checkUpdates() }
    }
    LaunchedEffect(incoming) { if (incoming != null) { tab = 1; detail = null } }
    LaunchedEffect(incomingJson) {
        val text = incomingJson ?: return@LaunchedEffect
        activity.incomingJson.value = null
        runCatching {
            val t = text.trim()
            if (t.startsWith("{") && JSONObject(t).has("apps") || t.startsWith("[")) {
                val (n, _) = repo.importJson(t, overwriteSettings = false); toast(Loc.t("Imported %1\$s apps", n))
            } else {
                val o = JSONObject(t)
                val settings = o.opt("additionalSettings").let { if (it is String) jsonToMap(JSONObject(it)) else if (it is JSONObject) jsonToMap(it) else emptyMap() }
                val src = SourceProvider.getSource(o.getString("url"), o.optString("overrideSource").takeIf { it.isNotEmpty() && it != "null" })
                val app = withContext(Dispatchers.IO) { SourceProvider.getApp(src, o.getString("url"), src.allAppSettingItems.defaultValues() + settings, sourceIsOverridden = src.hostChanged) }
                repo.saveApps(listOf(app)); toast(Loc.t("Added %1\$s", app.finalName)); detail = app.id
            }
        }.onFailure { toast(Loc.t("Could not import: %1\$s", it.message)) }
    }

    fun trackStoreItem(item: StoreAppItem, install: Boolean) {
        scope.launch {
            val base = db.getRepos().firstOrNull { it.name == item.repoName }?.baseUrl ?: "https://f-droid.org/repo"
            val (url, ovr) = when {
                "f-droid.org" in base -> "https://f-droid.org/packages/${item.packageName}" to null
                "izzysoft.de" in base -> "https://apt.izzysoft.de/fdroid/index/apk/${item.packageName}" to null
                else -> base to "FDroidRepo"
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    val src = SourceProvider.getSource(url, ovr)
                    val st = src.allAppSettingItems.defaultValues() + ("appIdOrName" to item.packageName)
                    SourceProvider.getApp(src, url, st, sourceIsOverridden = ovr != null).copy(id = item.packageName, iconUrl = item.iconUrl)
                }
            }.onSuccess { app: App ->
                val existing = apps[app.id]
                repo.saveApps(listOf(existing?.copy(iconUrl = existing.iconUrl ?: item.iconUrl) ?: app))
                toast(Loc.t("Tracking %1\$s", item.name))
                if (install) runCatching { repo.downloadAndInstall(app.id) }.onFailure { toast(it.message ?: Loc.t("Install failed")) }
            }.onFailure { toast("${item.name}: ${it.message}") }
        }
    }

    BackHandler(enabled = detail != null || overlay != null) { if (overlay != null) overlay = null else detail = null }

    var welcome by remember { mutableStateOf(!Settings.current.welcomeShown) }
    if (welcome) AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.welcome_8321)) },
        text = { Text(stringResource(R.string.goatstore_tracks_apps_from_their_1c8a)) },
        confirmButton = { TextButton({ Settings.current.welcomeShown = true; welcome = false }) { Text(stringResource(R.string.ok_e0aa)) } },
    )

    var googleWarning by remember { mutableStateOf(Settings.current.welcomeShown && !Settings.current.googleVerificationWarningShown) }
    LaunchedEffect(welcome) { if (!welcome && !Settings.current.googleVerificationWarningShown) googleWarning = true }
    if (googleWarning && !welcome) AlertDialog(
        onDismissRequest = { Settings.current.googleVerificationWarningShown = true; googleWarning = false },
        title = { Text(Loc.t("Note")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(Loc.t("Google has announced that, starting in 2026/2027, all apps on \"certified\" Android devices will require the developer to submit personal identity details directly to Google.\n\nSince the developers of the apps GoatStore tracks may not agree to this requirement, installing them may stop working on certified Android devices after that time."))
                Text(Loc.t("Go to https://keepandroidopen.org/ for more information."), fontWeight = FontWeight.Bold, modifier = Modifier.clickable { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://keepandroidopen.org/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) })
                Text(Loc.t("Note that in the short term, it may continue to be possible to install \"unverified\" (non-compliant) apps through an \"advanced flow\" process that Google has promised to implement, but they have not detailed how this would work.\n\nNon-certified OSes, like GrapheneOS, should be unaffected by this for as long as they are allowed to continue to exist."))
            }
        },
        confirmButton = { TextButton({ Settings.current.googleVerificationWarningShown = true; googleWarning = false }) { Text(stringResource(R.string.ok_e0aa)) } },
    )

    val wide = !Settings.current.alwaysUsePhoneLayout && LocalConfiguration.current.screenWidthDp >= 600
    val destinations = listOf("Apps" to Icons.Default.Apps, "Add" to Icons.Default.Add, "Discover" to Icons.Default.Search, "Import" to Icons.Default.ImportExport, "Settings" to Icons.Default.Settings)
    val showNav = detail == null && overlay == null

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (showNav && !wide) NavigationBar {
                val updates = apps.values.count { repo.isUpdateable(it) }
                NavigationBarItem(tab == 0, { tab = 0 }, { BadgedBox({ if (updates > 0) Badge { Text("$updates") } }) { Icon(Icons.Default.Apps, null) } }, label = { Text(stringResource(R.string.apps_a6f0)) })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Default.Add, null) }, label = { Text(stringResource(R.string.add_ec21)) })
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Default.Search, null) }, label = { Text(stringResource(R.string.discover_abfc)) })
                NavigationBarItem(tab == 3, { tab = 3 }, { Icon(Icons.Default.ImportExport, null) }, label = { Text(stringResource(R.string.import_72d6)) })
                NavigationBarItem(tab == 4, { tab = 4 }, { Icon(Icons.Default.Settings, null) }, label = { Text(stringResource(R.string.settings_f4f7)) })
            }
        },
    ) { pad ->
      Row(Modifier.padding(pad)) {
        if (showNav && wide) NavigationRail {
            destinations.forEachIndexed { i, (label, icon) ->
                NavigationRailItem(tab == i, { tab = i }, {
                    if (i == 0) BadgedBox({ val n = apps.values.count { repo.isUpdateable(it) }; if (n > 0) Badge { Text("$n") } }) { Icon(icon, null) } else Icon(icon, null)
                }, label = { Text(label) })
            }
        }
        Box(Modifier.weight(1f)) {
            when {
                overlay == "logs" -> LogsScreen { overlay = null }
                overlay == "pins" -> PinnedCertificatesScreen({ overlay = null }, ::toast)
                overlay == "health" -> UpdateHealthScreen(repo, { overlay = null; detail = it }, { overlay = null })
                overlay == "installed" -> InstalledImportScreen(repo, { overlay = null }, ::toast)
                detail != null -> AppDetailScreen(repo, detail!!, { detail = null }, ::toast)
                tab == 0 -> AppsScreen(repo, { detail = it }, ::toast)
                tab == 1 -> AddAppScreen(repo, incoming, { activity.incomingUrl.value = null; detail = it }, ::toast)
                tab == 2 -> DiscoverScreen(
                    storeApps = storeApps,
                    isRefreshing = storeBusy,
                    statusText = storeStatus,
                    installedVersions = remember(storeApps, apps) { storeApps.associate { it.packageName to db.getInstalledVersion(it.packageName) } },
                    onRefreshRepos = {
                        scope.launch {
                            storeBusy = true
                            val all = mutableListOf<StoreAppItem>()
                            for (r in db.getRepos().filter { it.enabled }) {
                                storeStatus = Loc.t("Fetching %1\$s...", r.name)
                                runCatching { SourceFetcher.fetchFDroidRepoCatalog(r) }.onSuccess { all += it }.onFailure { toast("${r.name}: ${it.message}") }
                            }
                            if (all.isNotEmpty()) { storeApps = all; db.saveCachedStoreApps(all) }
                            storeStatus = ""; storeBusy = false
                        }
                    },
                    onInstallStoreApp = { trackStoreItem(it, true) },
                    onTrackStoreApp = { trackStoreItem(it, false) },
                )
                tab == 3 -> ImportExportScreen(repo, { overlay = "installed" }, ::toast)
                else -> SettingsScreen(onThemeChanged, { overlay = "logs" }, ::toast, { overlay = "pins" }, { overlay = "health" })
            }
        }
      }
    }
}
