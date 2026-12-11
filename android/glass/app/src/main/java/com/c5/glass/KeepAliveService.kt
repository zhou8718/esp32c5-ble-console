package com.c5.glass

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder

/** Keeps the process alive while the BLE link is up. */
class KeepAliveService : Service() {
    override fun onCreate() {
        super.onCreate()
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val builder: Notification.Builder = if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel("c5keep", "C5 连接", NotificationManager.IMPORTANCE_LOW)
                        .apply { setShowBadge(false) }
                )
                Notification.Builder(this, "c5keep")
            } else {
                Notification.Builder(this)
            }
            builder.setContentTitle("C5 控制台运行中")
                .setContentText("保持与设备的蓝牙连接")
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setOngoing(true)
            startForeground(1, builder.build())
        } catch (_: Throwable) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null
}
