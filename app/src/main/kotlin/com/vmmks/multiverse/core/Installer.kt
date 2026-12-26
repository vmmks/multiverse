package com.vmmks.multiverse.core

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.File

/**
 * Hands finished APKs to the phone's own installer. A single APK goes to the system installer
 * screen; a split set (apps from Google Play) can only be installed through a PackageInstaller
 * session, whose confirmation screen is also shown by the system.
 */
object Installer {
    private const val EXTRA_PKG = "mv_pkg"

    private val _confirm = MutableSharedFlow<Intent>(extraBufferCapacity = 4)
    /** System confirmation screens of split installs; the activity starts them. */
    val confirmRequests: SharedFlow<Intent> = _confirm

    private val _sessionDone = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Package names whose split install session finished (successfully or not). */
    val sessionDone: SharedFlow<String> = _sessionDone

    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    fun permissionIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))

    /** Where clone APKs are written: readable by the system installer on every Android version. */
    fun buildRoot(ctx: Context): File =
        if (Build.VERSION.SDK_INT < 24) File(ctx.externalCacheDir ?: ctx.cacheDir, "build") else File(ctx.cacheDir, "build")

    /** Intent that opens the system installer for one APK and returns when it closes. */
    fun installIntent(ctx: Context, apk: File): Intent {
        val uri = if (Build.VERSION.SDK_INT >= 24) {
            FileProvider.getUriForFile(ctx, ctx.packageName + ".files", apk)
        } else {
            Uri.fromFile(apk)
        }
        @Suppress("DEPRECATION")
        return Intent(Intent.ACTION_INSTALL_PACKAGE)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtra(Intent.EXTRA_RETURN_RESULT, true)
    }

    /** Starts a split install session; the system asks the user to confirm. Returns false if it could not start. */
    fun commitSession(ctx: Context, apks: List<File>, pkg: String): Boolean {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(pkg)
        params.setSize(apks.sumOf { it.length() })
        var id = -1
        return try {
            id = pi.createSession(params)
            pi.openSession(id).use { s ->
                for (f in apks) {
                    s.openWrite(f.name, 0, f.length()).use { out ->
                        f.inputStream().use { it.copyTo(out, 256 * 1024) }
                        s.fsync(out)
                    }
                }
                val intent = Intent(ctx, InstallReceiver::class.java).putExtra(EXTRA_PKG, pkg)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                s.commit(PendingIntent.getBroadcast(ctx, id, intent, flags).intentSender)
            }
            true
        } catch (e: Exception) {
            if (id >= 0) runCatching { pi.abandonSession(id) }
            false
        }
    }

    internal fun onSessionStatus(intent: Intent) {
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)?.let { _confirm.tryEmit(it) }
        } else {
            _sessionDone.tryEmit(pkg)
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Installer.onSessionStatus(intent)
}
