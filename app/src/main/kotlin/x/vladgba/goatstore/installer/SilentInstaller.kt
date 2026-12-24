package x.vladgba.goatstore.installer

import x.vladgba.goatstore.core.Loc
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.IInterface
import android.os.Process
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import x.vladgba.goatstore.core.InstallerMode as InstallMethod
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume

object SilentInstaller {
    private const val ACTION_PREFIX = "x.vladgba.goatstore.INSTALL_STATUS."

    suspend fun checkPermission(context: Context, method: InstallMethod): Boolean {
        val appContext = context.applicationContext
        return when (method) {
            InstallMethod.SYSTEM -> true
            InstallMethod.DHIZUKU -> ensureDhizukuPermission(appContext)
            InstallMethod.SHIZUKU -> ensureShizukuPermission()
            InstallMethod.ROOT -> RootShell.available()
            InstallMethod.EXTERNAL -> true
        }
    }

    private suspend fun ensureDhizukuPermission(context: Context): Boolean {
        val ok = runCatching { Dhizuku.init(context) }.getOrDefault(false)
        if (!ok) return false
        val granted = runCatching { Dhizuku.isPermissionGranted() }.getOrDefault(false)
        if (granted) return true
        return suspendCancellableCoroutine { cont ->
            try {
                Dhizuku.requestPermission(object : DhizukuRequestPermissionListener() {
                    override fun onRequestPermission(grantResult: Int) {
                        if (cont.isActive) {
                            cont.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                        }
                    }
                })
            } catch (_: Throwable) {
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    private suspend fun ensureShizukuPermission(): Boolean {
        if (!Shizuku.pingBinder()) return false
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return true
        return suspendCancellableCoroutine { cont ->
            val code = (1000..9999).random()
            val listener = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    if (requestCode == code) {
                        Shizuku.removeRequestPermissionResultListener(this)
                        if (cont.isActive) {
                            cont.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                        }
                    }
                }
            }
            Shizuku.addRequestPermissionResultListener(listener)
            cont.invokeOnCancellation { Shizuku.removeRequestPermissionResultListener(listener) }
            try {
                Shizuku.requestPermission(code)
            } catch (_: Throwable) {
                Shizuku.removeRequestPermissionResultListener(listener)
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    private fun createWrappedPackageInstaller(
        context: Context,
        method: InstallMethod,
    ): PackageInstaller {
        if (method == InstallMethod.SYSTEM) {
            return context.packageManager.packageInstaller
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            HiddenApiBypass.addHiddenApiExemptions("Landroid/content", "Landroid/os")
        }
        val iPackageInstallerClass = Class.forName("android.content.pm.IPackageInstaller")
        val stubClass = Class.forName("android.content.pm.IPackageInstaller\$Stub")
        val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)

        val wrappedBinder: IBinder
        val ownerPackage: String

        if (method == InstallMethod.DHIZUKU) {
            val baseInstaller = context.packageManager.packageInstaller
            val mInstallerField = PackageInstaller::class.java.getDeclaredField("mInstaller").apply {
                isAccessible = true
            }
            val originalIInstaller = mInstallerField.get(baseInstaller) as IInterface
            wrappedBinder = Dhizuku.binderWrapper(originalIInstaller.asBinder())
            ownerPackage = Dhizuku.getOwnerComponent().packageName
        } else {
            val pmBinder = ShizukuBinderWrapper(SystemServiceHelper.getSystemService("package"))
            val iPmStub = Class.forName("android.content.pm.IPackageManager\$Stub")
            val iPm = iPmStub.getMethod("asInterface", IBinder::class.java).invoke(null, pmBinder)
            val rawInstaller = iPm.javaClass.getMethod("getPackageInstaller").invoke(iPm) as IInterface
            wrappedBinder = ShizukuBinderWrapper(rawInstaller.asBinder())
            ownerPackage = "com.android.shell"
        }

        val iInstaller = asInterface.invoke(null, wrappedBinder)
        val userId = Process.myUid() / 100000

        return try {
            val ctor4 = PackageInstaller::class.java.getConstructor(
                iPackageInstallerClass,
                String::class.java,
                String::class.java,
                Int::class.javaPrimitiveType,
            )
            ctor4.newInstance(iInstaller, ownerPackage, null, userId)
        } catch (_: NoSuchMethodException) {
            val ctor3 = PackageInstaller::class.java.getConstructor(
                iPackageInstallerClass,
                String::class.java,
                Int::class.javaPrimitiveType,
            )
            ctor3.newInstance(iInstaller, ownerPackage, userId)
        }
    }

    suspend fun installFile(
        context: Context,
        downloadedFile: File,
        method: InstallMethod,
        zippedApkFilterRegEx: String = "",
        pretendToBeGooglePlay: Boolean = false,
        installerPackageOverride: String? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val tempDir = File(appContext.cacheDir, "splits_${System.currentTimeMillis()}")
        try {
            val apkFiles = if (downloadedFile.name.endsWith(".apk", ignoreCase = true)) {
                listOf(downloadedFile)
            } else {
                extractApksFromArchive(downloadedFile, tempDir, zippedApkFilterRegEx)
            }
            when (method) {
                InstallMethod.ROOT -> RootShell.installApks(apkFiles)
                InstallMethod.EXTERNAL -> ExternalInstaller.launch(appContext, apkFiles.first())
                else -> installApkFiles(appContext, apkFiles, method, pretendToBeGooglePlay, installerPackageOverride)
            }
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    suspend fun installApkFiles(
        context: Context,
        apkFiles: List<File>,
        method: InstallMethod,
        pretendToBeGooglePlay: Boolean = false,
        installerPackageOverride: String? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        try {
            if (apkFiles.isEmpty()) {
                return@withContext Result.failure(IllegalStateException(Loc.t("No APK files found")))
            }
            if (method != InstallMethod.SYSTEM && !checkPermission(appContext, method)) {
                return@withContext Result.failure(
                    IllegalStateException(Loc.t("%1\$s is not running or permission was denied", method.label)),
                )
            }
            val packageInstaller = createWrappedPackageInstaller(appContext, method)
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL,
            ).apply {
                setInstallReason(PackageManager.INSTALL_REASON_USER)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                val fakeInstaller = installerPackageOverride ?: if (pretendToBeGooglePlay) "com.android.vending" else null
                if (fakeInstaller != null && method == InstallMethod.SHIZUKU) {
                    runCatching {
                        PackageInstaller.SessionParams::class.java.getDeclaredField("installerPackageName")
                            .apply { isAccessible = true }.set(this, fakeInstaller)
                    }
                }
            }
            val sessionId = packageInstaller.createSession(params)
            val session = packageInstaller.openSession(sessionId)
            if (method != InstallMethod.SYSTEM) {
                val mSessionField = PackageInstaller.Session::class.java
                    .getDeclaredField("mSession")
                    .apply { isAccessible = true }
                val originalISession = mSessionField.get(session) as IInterface
                val wrappedSessionBinder = if (method == InstallMethod.DHIZUKU) {
                    Dhizuku.binderWrapper(originalISession.asBinder())
                } else {
                    ShizukuBinderWrapper(originalISession.asBinder())
                }
                val iSessionStub = Class.forName("android.content.pm.IPackageInstallerSession\$Stub")
                val wrappedISession = iSessionStub
                    .getMethod("asInterface", IBinder::class.java)
                    .invoke(null, wrappedSessionBinder)
                mSessionField.set(session, wrappedISession)
            }
            try {
                for (apk in apkFiles) {
                    session.openWrite(apk.name, 0, apk.length()).use { out ->
                        FileInputStream(apk).use { input ->
                            input.copyTo(out)
                        }
                        session.fsync(out)
                    }
                }
                commitAndWait(appContext, session, sessionId)
            } finally {
                runCatching { session.close() }
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun extractApksFromArchive(archive: File, destDir: File, filter: String = ""): List<File> {
        val re = filter.takeIf { it.isNotBlank() }?.let { Regex(it) }
        destDir.mkdirs()
        val apks = mutableListOf<File>()
        ZipInputStream(FileInputStream(archive)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true) && (re == null || re.containsMatchIn(entry.name))) {
                    val outFile = File(destDir, File(entry.name).name)
                    FileOutputStream(outFile).use { fos ->
                        zis.copyTo(fos)
                    }
                    apks.add(outFile)
                }
                entry = zis.nextEntry
            }
        }
        return apks
    }

    private suspend fun commitAndWait(
        appContext: Context,
        session: PackageInstaller.Session,
        sessionId: Int,
    ): Result<Unit> = suspendCancellableCoroutine { cont ->
        val action = "$ACTION_PREFIX$sessionId"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                val status = intent.getIntExtra(
                    PackageInstaller.EXTRA_STATUS,
                    PackageInstaller.STATUS_FAILURE,
                )
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    val confirmIntent =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(Intent.EXTRA_INTENT)
                        }
                    if (confirmIntent != null) {
                        confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        appContext.startActivity(confirmIntent)
                    }
                    return
                }
                runCatching { appContext.unregisterReceiver(this) }
                if (!cont.isActive) return
                if (status == PackageInstaller.STATUS_SUCCESS) {
                    cont.resume(Result.success(Unit))
                } else {
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                        ?: Loc.t("Install failed with status %1\$s", status)
                    cont.resume(Result.failure(IllegalStateException(msg)))
                }
            }
        }

        val filter = IntentFilter(action)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appContext.registerReceiver(receiver, filter)
        }
        cont.invokeOnCancellation { runCatching { appContext.unregisterReceiver(receiver) } }

        val statusIntent = Intent(action).apply { setPackage(appContext.packageName) }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(appContext, sessionId, statusIntent, flags)
        session.commit(pi.intentSender)
    }
}
