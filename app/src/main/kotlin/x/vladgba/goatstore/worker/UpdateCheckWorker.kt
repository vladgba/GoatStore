package x.vladgba.goatstore.worker

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import x.vladgba.goatstore.core.AppsRepository
import x.vladgba.goatstore.core.BgGuardMode
import x.vladgba.goatstore.core.Logs
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.core.UpdateHeldError

/** Background update checks (and silent installs), port of Obtainium's bgUpdateCheck. */
class UpdateCheckWorker : JobService() {
    private var scope: CoroutineScope? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        s.launch {
            try { run(applicationContext) } catch (t: Throwable) { Logs.error("Background check failed: ${t.message}") } finally { jobFinished(params, false) }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean { scope?.cancel(); scope = null; return true }

    companion object {
        private const val JOB_ID = 7001

        private fun onWifi(ctx: Context): Boolean {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }

        private fun charging(ctx: Context): Boolean {
            val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
            val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            return st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        }

        /** Returns (allowChecks, allowUpdates) given bg guard settings. */
        private fun guards(ctx: Context, s: Settings): Pair<Boolean, Boolean> {
            var checks = true; var updates = true
            fun apply(mode: BgGuardMode, ok: Boolean) {
                if (ok) return
                when (mode) {
                    BgGuardMode.CHECKS_AND_UPDATES -> { checks = false; updates = false }
                    BgGuardMode.CHECKS_ONLY -> checks = false
                    BgGuardMode.NOTHING -> {}
                }
            }
            apply(s.bgUpdatesOnWiFiOnly, onWifi(ctx))
            apply(s.bgUpdatesWhileChargingOnly, charging(ctx))
            if (s.bgUpdatesOnWiFiOnly != BgGuardMode.NOTHING && !onWifi(ctx)) updates = false
            if (s.bgUpdatesWhileChargingOnly != BgGuardMode.NOTHING && !charging(ctx)) updates = false
            return checks to updates
        }

        suspend fun run(ctx: Context) {
            val s = Settings.get(ctx)
            Settings.current = s
            val repo = AppsRepository.get(ctx)
            repo.loadApps()
            val (allowChecks, allowUpdates) = guards(ctx, s)
            if (!allowChecks) { Logs.info("Background check skipped by network/charging guard"); return }
            Logs.info("Background update check started")
            val before = repo.apps.value
            val errors = repo.checkUpdates(background = true)
            val apps = repo.apps.value.values
            val updateable = apps.filter { repo.isUpdateable(it) && !it.settings.bool("skipUpdateNotifications") }
            val newlyFound = updateable.filter { before[it.id]?.latestVersion != it.latestVersion || !repo.isUpdateable(before[it.id] ?: it) }
            val toInstall = if (s.enableBackgroundUpdates && allowUpdates) {
                updateable.filter { !it.trackOnly && !it.settings.bool("exemptFromBackgroundUpdates") && it.installedVersion != null && repo.canUpdateSilently(it) }
            } else emptyList()
            val installErrors = if (toInstall.isNotEmpty()) repo.downloadAndInstallMany(toInstall.map { it.id }, background = true) else emptyMap()
            val installed = toInstall.filter { it.id !in installErrors }
            if (installed.isNotEmpty()) Notifications.silentlyUpdated(ctx, installed.map { it.finalName })
            val pending = newlyFound.filter { it.id !in installed.map { i -> i.id } }
            if (pending.isNotEmpty()) Notifications.updatesAvailable(ctx, pending.map { it.finalName to it.latestVersion })
            if (errors.isNotEmpty()) Notifications.checkErrors(ctx, errors.mapKeys { repo.apps.value[it.key]?.finalName ?: it.key })
            // Updates held back because the app is in use are not errors; the next check tries them again.
            val failed = installErrors.filterValues { it !is UpdateHeldError }
            if (failed.isNotEmpty()) Notifications.installErrors(ctx, failed.mapKeys { repo.apps.value[it.key]?.finalName ?: it.key })
            Logs.info("Background check finished: ${updateable.size} updates, ${installed.size} installed, ${errors.size} errors")
        }

        fun schedule(ctx: Context, replaceExisting: Boolean = false) {
            val s = Settings.get(ctx)
            val js = ctx.getSystemService(JobScheduler::class.java)
            if (s.updateIntervalMinutes <= 0) { js.cancel(JOB_ID); return }
            if (!replaceExisting && js.getPendingJob(JOB_ID) != null) return
            val ms = s.updateIntervalMinutes.coerceAtLeast(15) * 60_000L
            runCatching {
                js.schedule(
                    JobInfo.Builder(JOB_ID, ComponentName(ctx, UpdateCheckWorker::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPeriodic(ms)
                        .setPersisted(true)
                        .build(),
                )
            }.onFailure { Logs.error("Could not schedule background checks: ${it.message}") }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { UpdateCheckWorker.schedule(context, true) }
}

class PackageChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.data?.schemeSpecificPart ?: return
        Settings.current = Settings.get(context)
        runCatching { AppsRepository.get(context).onPackageChanged(pkg) }
    }
}
