package x.vladgba.goatstore.worker

import x.vladgba.goatstore.core.Loc
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import x.vladgba.goatstore.MainActivity
import x.vladgba.goatstore.R

/** Notification channels and builders, port of Obtainium's NotificationsProvider. */
object Notifications {
    private const val CH_UPDATES = "updates"
    private const val CH_SILENT = "silent_updates"
    private const val CH_ERRORS = "errors"
    private const val CH_DOWNLOAD = "downloads"

    private fun nm(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_UPDATES, Loc.t("Updates available"), NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_SILENT, Loc.t("Apps updated"), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ERRORS, Loc.t("Errors"), NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_DOWNLOAD, Loc.t("Downloads"), NotificationManager.IMPORTANCE_LOW))
        return nm
    }

    private fun open(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun post(ctx: Context, id: Int, channel: String, title: String, text: String) {
        runCatching {
            nm(ctx).notify(
                id,
                Notification.Builder(ctx, channel).setSmallIcon(R.drawable.ic_launcher).setContentTitle(title)
                    .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                    .setContentIntent(open(ctx)).setAutoCancel(true).build(),
            )
        }
    }

    fun updatesAvailable(ctx: Context, apps: List<Pair<String, String>>) = post(
        ctx, 2, CH_UPDATES,
        if (apps.size == 1) Loc.t("Update available") else Loc.t("%1\$s updates available", apps.size),
        apps.joinToString("\n") { "${it.first}: ${it.second}" },
    )

    fun silentlyUpdated(ctx: Context, names: List<String>) = post(
        ctx, 3, CH_SILENT, if (names.size == 1) Loc.t("App updated") else Loc.t("%1\$s apps updated", names.size), names.joinToString(", "),
    )

    fun checkErrors(ctx: Context, errors: Map<String, Throwable>) = post(
        ctx, 4, CH_ERRORS, Loc.t("Errors while checking for updates"), errors.entries.joinToString("\n") { "${it.key}: ${it.value.message}" },
    )

    fun installErrors(ctx: Context, errors: Map<String, Throwable>) = post(
        ctx, 5, CH_ERRORS, Loc.t("Errors while installing updates"), errors.entries.joinToString("\n") { "${it.key}: ${it.value.message}" },
    )

    fun downloading(ctx: Context, name: String, percent: Int) {
        runCatching {
            nm(ctx).notify(
                name.hashCode(),
                Notification.Builder(ctx, CH_DOWNLOAD).setSmallIcon(R.drawable.ic_launcher).setContentTitle(Loc.t("Downloading %1\$s", name))
                    .setProgress(100, percent.coerceAtLeast(0), percent < 0).setOngoing(true).build(),
            )
        }
    }

    fun cancel(ctx: Context, name: String) = runCatching { nm(ctx).cancel(name.hashCode()) }
}
