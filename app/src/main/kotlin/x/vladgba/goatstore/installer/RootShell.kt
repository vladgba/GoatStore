package x.vladgba.goatstore.installer

import x.vladgba.goatstore.core.Loc
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import x.vladgba.goatstore.core.Settings
import java.io.File

/** Installs via `su` using pm install-create / install-write / install-commit. */
object RootShell {
    fun run(cmd: String): Pair<Int, String> {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    fun available(): Boolean = runCatching { run("id").second.contains("uid=0") }.getOrDefault(false)

    fun installApks(apks: List<File>): Result<Unit> = runCatching {
        if (!available()) error(Loc.t("Root access is not available"))
        val total = apks.sumOf { it.length() }
        val (_, created) = run("pm install-create -r -d -i com.android.vending -S $total")
        val session = Regex("\\[(\\d+)]").find(created)?.groupValues?.get(1) ?: error(Loc.t("Could not create install session: %1\$s", created))
        apks.forEachIndexed { i, f ->
            val (code, out) = run("cat '${f.absolutePath}' | pm install-write -S ${f.length()} $session $i.apk -")
            if (code != 0) error(Loc.t("install-write failed: %1\$s", out))
        }
        val (code, out) = run("pm install-commit $session")
        if (code != 0 || !out.contains("Success")) error(Loc.t("Install failed: %1\$s", out))
    }

    /** Whether [pkg] has the activity the user is currently looking at. */
    fun isInForeground(pkg: String): Boolean = runCatching {
        run("dumpsys activity activities").second.lineSequence()
            .any { ("ResumedActivity" in it || "topResumedActivity" in it) && " $pkg/" in it }
    }.getOrDefault(false)

    fun uninstall(pkg: String): Result<Unit> = runCatching {
        val (code, out) = run("pm uninstall $pkg")
        if (code != 0) error(out)
    }
}

/** Hands the APK to another installer app (Settings.externalInstallerPackage) or the system chooser. */
object ExternalInstaller {
    fun launch(ctx: Context, apk: File): Result<Unit> = runCatching {
        val shared = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val target = File(shared, apk.name)
        apk.copyTo(target, overwrite = true)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", target)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            Settings.current.externalInstallerPackage.takeIf { it.isNotBlank() }?.let { setPackage(it) }
        }
        ctx.startActivity(intent)
    }

    fun share(ctx: Context, file: File, mime: String = "application/vnd.android.package-archive") {
        val shared = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val target = File(shared, file.name)
        file.copyTo(target, overwrite = true)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", target)
        ctx.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                },
                null,
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
