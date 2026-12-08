package com.vmmks.multiverse.core

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Final result of one install session. */
data class InstallResult(val pkg: String, val status: Int, val message: String?) {
    val success get() = status == PackageInstaller.STATUS_SUCCESS
    val cancelled get() = status == PackageInstaller.STATUS_FAILURE_ABORTED
    val conflict get() = status == PackageInstaller.STATUS_FAILURE_CONFLICT ||
        (message?.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") == true) ||
        (message?.contains("signatures do not match", ignoreCase = true) == true)
}

/** Installs APK sets through PackageInstaller sessions (the user confirms each install). */
object Installer {
    private const val EXTRA_PKG = "mv_pkg"
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<InstallResult>>()

    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    fun permissionIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))

    /** Starts the install and suspends until it finishes, fails or is cancelled. */
    suspend fun install(ctx: Context, apks: List<File>, pkg: String): InstallResult {
        val waiter = CompletableDeferred<InstallResult>()
        waiters.put(pkg, waiter)?.cancel()
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(pkg)
        val id = pi.createSession(params)
        try {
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
                val pending = PendingIntent.getBroadcast(ctx, id, intent, flags)
                s.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            waiters.remove(pkg)
            runCatching { pi.abandonSession(id) }
            return InstallResult(pkg, PackageInstaller.STATUS_FAILURE, e.message)
        }
        return waiter.await()
    }

    internal fun onResult(ctx: Context, intent: Intent) {
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { ctx.startActivity(confirm) }.onFailure {
                    waiters.remove(pkg)?.complete(InstallResult(pkg, PackageInstaller.STATUS_FAILURE, it.message))
                }
            }
            return
        }
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        waiters.remove(pkg)?.complete(InstallResult(pkg, status, msg))
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Installer.onResult(context, intent)
}
