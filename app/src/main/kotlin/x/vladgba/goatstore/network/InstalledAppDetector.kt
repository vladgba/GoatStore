package x.vladgba.goatstore.network

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import x.vladgba.goatstore.model.StoreAppItem

data class SourceCandidate(
    val overrideSource: String? = null,
    val label: String,
    val sourceUrl: String,
    val latestVersion: String = "",
    val apkUrl: String = "",
)

data class DetectedAppSources(
    val packageName: String,
    val appName: String,
    val installedVersion: String,
    val candidates: List<SourceCandidate>,
)

object InstalledAppDetector {
    private val knownUpstreamRepos = mapOf(
        "dev.imranr.obtainium" to ("GitHub (ImranR98/Obtainium)" to "https://github.com/ImranR98/Obtainium"),
        "com.rosan.dhizuku" to ("GitHub (iamr0s/Dhizuku)" to "https://github.com/iamr0s/Dhizuku"),
        "com.rosan.installer.x.revived" to ("GitHub (wxxsfxyzm/InstallerX-Revived)" to "https://github.com/wxxsfxyzm/InstallerX-Revived"),
        "moe.shizuku.privileged.api" to ("GitHub (RikkaApps/Shizuku)" to "https://github.com/RikkaApps/Shizuku"),
        "me.timschneeberger.shizustore" to ("GitHub (timschneeb/ShizuStore)" to "https://github.com/timschneeb/ShizuStore"),
        "com.shizuposed.manager" to ("GitHub (Sharif-bot-cmd/ShizuPosed)" to "https://github.com/Sharif-bot-cmd/ShizuPosed"),
        "com.kitsumed.shizucallrecorder" to ("GitHub (kitsumed/ShizuCallRecorder)" to "https://github.com/kitsumed/ShizuCallRecorder"),
        "frb.axeron.manager" to ("GitHub (fahrez182/AxManager)" to "https://github.com/fahrez182/AxManager"),
        "com.bintianqi.owndroid" to ("GitHub (BinTianqi/OwnDroid)" to "https://github.com/BinTianqi/OwnDroid"),
        "com.aistra.hail" to ("GitHub (aistra0528/Hail)" to "https://github.com/aistra0528/Hail"),
        "com.aefyr.sai.fdroid" to ("GitHub (Aefyr/SAI)" to "https://github.com/Aefyr/SAI"),
        "com.deniscerri.ytdl" to ("GitHub (deniscerri/ytdlnis)" to "https://github.com/deniscerri/ytdlnis"),
        "app.morphe.manager" to ("GitHub (MorpheApp/morphe-manager)" to "https://github.com/MorpheApp/morphe-manager"),
        "app.revanced.android.gms" to ("GitHub (MorpheApp/MicroG-RE)" to "https://github.com/MorpheApp/MicroG-RE"),
        "com.foxdebug.acode" to ("GitHub (Acode-Foundation/Acode)" to "https://github.com/Acode-Foundation/Acode"),
        "com.github.catfriend1.syncthingandroid" to ("GitHub (Catfriend1/syncthing-android)" to "https://github.com/Catfriend1/syncthing-android"),
        "com.termux" to ("GitHub (termux/termux-app)" to "https://github.com/termux/termux-app"),
        "org.schabi.newpipe" to ("GitHub (TeamNewPipe/NewPipe)" to "https://github.com/TeamNewPipe/NewPipe"),
        "juloo.keyboard2" to ("GitHub (Julow/Unexpected-Keyboard)" to "https://github.com/Julow/Unexpected-Keyboard"),
        "io.github.lejw0925.virtualscreen" to ("GitHub (lejw0925/android-virtual-screen)" to "https://github.com/lejw0925/android-virtual-screen"),
        "io.github.shiaho777.logsleuth.app" to ("GitHub (shiaho777/LogSleuth)" to "https://github.com/shiaho777/LogSleuth"),
        "io.chameleon.ultra" to ("GitHub (GameTec-live/ChameleonUltraGUI)" to "https://github.com/GameTec-live/ChameleonUltraGUI"),
        "com.adilhanney.no_more_background" to ("GitHub (adil192/no_more_background)" to "https://github.com/adil192/no_more_background"),
        "io.github.oytuncagil.ethertether" to ("GitHub (oytuncagil/ethertether)" to "https://github.com/oytuncagil/ethertether"),
        "com.takeruf.perapplocale" to ("GitHub (TakeruF/android-perapp-language-selector)" to "https://github.com/TakeruF/android-perapp-language-selector"),
        "com.rajmani7584.payloaddumper" to ("GitHub (rajmani7584/Payload-Dumper-Android)" to "https://github.com/rajmani7584/Payload-Dumper-Android"),
        "gr.nikolasspyr.integritycheck" to ("GitHub (1nikolas/play-integrity-checker-app)" to "https://github.com/1nikolas/play-integrity-checker-app"),
        "net.christianbeier.droidvnc_ng" to ("GitHub (bk138/droidVNC-NG)" to "https://github.com/bk138/droidVNC-NG"),
        "com.manichord.mgit" to ("GitHub (maks/MGit)" to "https://github.com/maks/MGit"),
        "chat.fluffy.fluffychat" to ("GitHub (krille-chan/fluffychat)" to "https://github.com/krille-chan/fluffychat"),
        "org.thoughtcrime.securesms" to ("GitHub (signalapp/Signal-Android)" to "https://github.com/signalapp/Signal-Android"),
        "org.thunderdog.challegram" to ("GitHub (TGX-Android/Telegram-X)" to "https://github.com/TGX-Android/Telegram-X"),
        "com.tailscale.ipn" to ("GitHub (tailscale/tailscale-android)" to "https://github.com/tailscale/tailscale-android"),
        "app.organicmaps.debug" to ("GitHub (organicmaps/organicmaps)" to "https://github.com/organicmaps/organicmaps"),
        "com.rayenghanmi.rytunex" to ("GitHub (rayenghanmi/RyTuneX-Android)" to "https://github.com/rayenghanmi/RyTuneX-Android"),
        "io.github.jqssun.helium" to ("GitHub (jqssun/android-titanium-browser)" to "https://github.com/jqssun/android-titanium-browser"),
        "com.kiwibrowser.browser" to ("GitHub (kiwibrowser/src.next)" to "https://github.com/kiwibrowser/src.next"),
    )

    suspend fun detectSources(
        context: Context,
        storeApps: List<StoreAppItem>,
        repoBaseUrls: Map<String, String>,
    ): List<DetectedAppSources> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val storeByPkg = storeApps.groupBy { it.packageName }

        val packages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }

        val results = mutableListOf<DetectedAppSources>()
        for (pkgInfo in packages) {
            val appInfo = pkgInfo.applicationInfo ?: continue
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem) continue

            val pkg = pkgInfo.packageName
            if (pkg == context.packageName) continue

            val appName = appInfo.loadLabel(pm).toString()
            val installedVer = pkgInfo.versionName ?: ""
            val candidates = mutableListOf<SourceCandidate>()
            val seenUrls = mutableSetOf<String>()

            fun addCandidate(candidate: SourceCandidate) {
                val key = candidate.sourceUrl
                if (seenUrls.add(key)) {
                    candidates.add(candidate)
                }
            }

            knownUpstreamRepos[pkg]?.let { (label, url) ->
                addCandidate(
                    SourceCandidate(
                        label = label,
                        sourceUrl = url,
                    ),
                )
            }

            storeByPkg[pkg]?.forEach { storeItem ->
                val baseUrl = repoBaseUrls[storeItem.repoName] ?: "https://f-droid.org/repo"
                val (srcUrl, ovr) = when {
                    "f-droid.org" in baseUrl -> "https://f-droid.org/packages/$pkg" to null
                    "izzysoft.de" in baseUrl -> "https://apt.izzysoft.de/fdroid/index/apk/$pkg" to null
                    else -> "$baseUrl?appId=$pkg" to "FDroidRepo"
                }
                addCandidate(
                    SourceCandidate(
                        overrideSource = ovr,
                        label = storeItem.repoName,
                        sourceUrl = srcUrl,
                        latestVersion = storeItem.latestVersion,
                        apkUrl = storeItem.apkUrl,
                    ),
                )
                val upstream = storeItem.sourceUrl
                if (upstream.isNotBlank() &&
                    ("github.com" in upstream.lowercase() ||
                        "gitlab.com" in upstream.lowercase() ||
                        "codeberg.org" in upstream.lowercase())
                ) {
                    addCandidate(
                        SourceCandidate(
                            label = "Upstream (from ${storeItem.repoName})",
                            sourceUrl = upstream,
                        ),
                    )
                }
            }

            if (candidates.isNotEmpty()) {
                results.add(
                    DetectedAppSources(
                        packageName = pkg,
                        appName = appName,
                        installedVersion = installedVer,
                        candidates = candidates,
                    ),
                )
            }
        }
        results.sortedBy { it.appName.lowercase() }
    }

    private fun getInstallerPackage(pm: PackageManager, pkg: String): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(pkg).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(pkg)
            }
        } catch (_: Throwable) {
            null
        }
    }
}
