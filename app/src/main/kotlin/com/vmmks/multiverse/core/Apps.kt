package com.vmmks.multiverse.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import java.io.File

data class AppEntry(val pkg: String, val label: String, val isSystem: Boolean)

/** Read-only queries about installed packages. */
object Apps {
    fun list(ctx: Context, includeSystem: Boolean, exclude: Set<String>): List<AppEntry> {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val all = pm.getInstalledApplications(0)
        return all.asSequence()
            .filter { it.packageName != ctx.packageName && it.packageName !in exclude }
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
            .map { AppEntry(it.packageName, it.loadLabel(pm).toString(), it.flags and ApplicationInfo.FLAG_SYSTEM != 0) }
            .filter { includeSystem || !it.isSystem }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

    fun info(ctx: Context, pkg: String): ApplicationInfo? = try {
        @Suppress("DEPRECATION")
        ctx.packageManager.getApplicationInfo(pkg, 0)
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    fun packageInfo(ctx: Context, pkg: String, flags: Int = 0): PackageInfo? = try {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(pkg, flags)
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    fun isInstalled(ctx: Context, pkg: String) = info(ctx, pkg) != null

    fun versionCode(ctx: Context, pkg: String): Long? = packageInfo(ctx, pkg)?.let {
        if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
    }

    fun label(ctx: Context, pkg: String): String? = info(ctx, pkg)?.loadLabel(ctx.packageManager)?.toString()

    fun icon(ctx: Context, pkg: String): Drawable? = info(ctx, pkg)?.loadIcon(ctx.packageManager)

    fun apkFiles(ai: ApplicationInfo): List<File> =
        listOf(File(ai.sourceDir)) + (ai.splitSourceDirs?.map { File(it) } ?: emptyList())

    /** First signing certificate of an installed package, DER encoded. */
    fun signingCert(ctx: Context, pkg: String): ByteArray? {
        @Suppress("DEPRECATION")
        val info = packageInfo(ctx, pkg, PackageManager.GET_SIGNATURES) ?: return null
        @Suppress("DEPRECATION")
        return info.signatures?.firstOrNull()?.toByteArray()
    }
}
