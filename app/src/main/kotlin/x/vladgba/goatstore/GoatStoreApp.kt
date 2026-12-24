package x.vladgba.goatstore

import android.app.Application
import x.vladgba.goatstore.core.AppContext
import x.vladgba.goatstore.core.AppsRepository
import x.vladgba.goatstore.core.Logs
import x.vladgba.goatstore.core.Settings
import x.vladgba.goatstore.installer.SilentInstaller
import x.vladgba.goatstore.worker.UpdateCheckWorker

class GoatStoreApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppContext.ctx = this
        Settings.current = Settings.get(this)
        x.vladgba.goatstore.core.PinStore.init(this)
        Logs.init(this)
        migrateLegacySettings()
        val repo = AppsRepository.get(this)
        Settings.current.migrateLegacyVerifier { listOf("dev.soupslurpr.appverifier", "com.roundsalmon4.appverifier").any { repo.installedInfo(it) != null } }
        runCatching { SilentInstaller.abandonStaleSessions(this) }
        runCatching { UpdateCheckWorker.schedule(this) }
    }

    /** Carries GoatStore 1.x preferences over to the new settings store. */
    private fun migrateLegacySettings() {
        val old = getSharedPreferences("goatstore_prefs", MODE_PRIVATE)
        if (old.getBoolean("migrated_v2", false)) return
        val s = Settings.current
        old.getString("github_token", null)?.takeIf { it.isNotBlank() }?.let { s.setSettingString("github-creds", it) }
        old.getString("install_method", null)?.let { m -> runCatching { s.installerMode = x.vladgba.goatstore.core.InstallerMode.valueOf(m) } }
        if (old.contains("update_interval_minutes")) s.updateIntervalMinutes = old.getLong("update_interval_minutes", 360L).toInt()
        if (old.contains("bg_updates_enabled") && !old.getBoolean("bg_updates_enabled", true)) s.updateIntervalMinutes = 0
        if (old.contains("auto_install_updates")) s.enableBackgroundUpdates = old.getBoolean("auto_install_updates", true)
        old.edit().putBoolean("migrated_v2", true).apply()
    }
}
