package com.jubran.naqil

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/** Keeps the process alive while files are moving and the screen is off. The work itself is in [Transfers]. */
class TransferService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("transfer", "نقل الملفات", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "transfer")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("جاري نقل الملفات")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        running = true
        // The transfer can end before this service has started.
        if ((application as NaqilApp).transfers.current.value?.isOver != false) stopSelf()
        return START_NOT_STICKY
    }

    companion object {
        fun start(context: Context) {
            // Refused when the app is in the background. The transfer still runs, only less protected.
            runCatching { context.startForegroundService(Intent(context, TransferService::class.java)) }
        }

        /** Only stops a service that is up: stopping one that is still starting would crash the app. */
        fun stop(context: Context) {
            if (running) context.stopService(Intent(context, TransferService::class.java))
        }

        @Volatile private var running = false
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }
}
