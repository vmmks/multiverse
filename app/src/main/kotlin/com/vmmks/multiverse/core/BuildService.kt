package com.vmmks.multiverse.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.vmmks.multiverse.MainActivity
import com.vmmks.multiverse.R
import com.vmmks.multiverse.data.Prefs
import com.vmmks.multiverse.ui.stringsFor

/**
 * Keeps a clone build alive while the user leaves the app. Building a large copy can take
 * a while; without a foreground service Android may kill the process mid-build and the
 * copy is lost. The service only shows progress — the build itself stays in the ViewModel,
 * and every start/stop is best-effort so a service failure can never break a build.
 * Progress is handed over through [update] (plain fields the service polls), because
 * starting a service again from the background is restricted on newer Android versions.
 */
class BuildService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var shownPercent = -1
    private val ticker = object : Runnable {
        override fun run() {
            if (percent != shownPercent) {
                shownPercent = percent
                runCatching {
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIFICATION_ID, buildNotification())
                }
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel(stringsFor(Prefs(this).lang).buildingTitle)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
            shownPercent = percent
            handler.removeCallbacks(ticker)
            handler.postDelayed(ticker, 1000)
        } catch (e: Exception) {
            // Foreground-service restrictions vary by Android version and vendor;
            // the build continues without it rather than failing.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val s = stringsFor(Prefs(this).lang)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0),
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(s.buildingTitle)
            .setContentText(if (label.isEmpty()) s.percent(percent) else "$label · ${s.percent(percent)}")
            .setProgress(100, percent, percent == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    private fun createChannel(name: String) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    companion object {
        private const val CHANNEL = "build"
        private const val NOTIFICATION_ID = 7101

        @Volatile private var label: String = ""
        @Volatile private var percent: Int = 0

        fun start(ctx: Context, label: String) {
            this.label = label
            percent = 0
            runCatching {
                ContextCompat.startForegroundService(ctx, Intent(ctx, BuildService::class.java))
            }
        }

        fun update(label: String, percent: Int) {
            this.label = label
            this.percent = percent.coerceIn(0, 100)
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, BuildService::class.java)) }
        }
    }
}
