package com.codealpha.syncroom

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder

class ProjectionService : Service() {
    companion object { var onReady: (() -> Unit)? = null }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel("sharing", "Screen sharing", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, "sharing").setContentTitle("SyncRoom")
            .setContentText("Screen sharing is active").setSmallIcon(android.R.drawable.presence_video_online).build()
        startForeground(41, notification)
        onReady?.invoke(); onReady = null
        return START_NOT_STICKY
    }
}
