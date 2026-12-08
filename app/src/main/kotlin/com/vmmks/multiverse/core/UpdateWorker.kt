package com.vmmks.multiverse.core

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vmmks.multiverse.MainActivity
import com.vmmks.multiverse.R
import com.vmmks.multiverse.data.CloneRecord
import com.vmmks.multiverse.data.Prefs
import com.vmmks.multiverse.data.Store
import com.vmmks.multiverse.ui.stringsFor
import java.util.concurrent.TimeUnit

object Updates {
    const val CHANNEL = "updates"

    /** Source packages whose installed version is newer than one of their installed copies. */
    fun outdatedSources(ctx: Context, records: List<CloneRecord>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for ((src, recs) in records.groupBy { it.sourcePackage }) {
            val v = Apps.versionCode(ctx, src) ?: continue
            if (recs.any { r -> Apps.versionCode(ctx, r.clonePackage)?.let { v > it } == true }) out[src] = v
        }
        return out
    }

    fun schedule(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("update-check", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun createChannel(ctx: Context, name: String) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}

class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val prefs = Prefs(ctx)
        val s = stringsFor(prefs.lang)
        val outdated = Updates.outdatedSources(ctx, Store(ctx).all())
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return Result.success()
        Updates.createChannel(ctx, s.notifTitle)
        for ((src, version) in outdated) {
            if (prefs.notifiedVersion(src) >= version) continue
            val label = Apps.label(ctx, src) ?: src
            val open = PendingIntent.getActivity(
                ctx, src.hashCode(), Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0),
            )
            val n = NotificationCompat.Builder(ctx, Updates.CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(s.notifTitle)
                .setContentText(s.notifBody(label))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            runCatching { NotificationManagerCompat.from(ctx).notify(src.hashCode(), n) }
            prefs.setNotifiedVersion(src, version)
        }
        return Result.success()
    }
}
