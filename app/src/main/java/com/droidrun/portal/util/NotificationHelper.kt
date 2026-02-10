package com.droidrun.portal.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

object NotificationHelper {
    fun ensureChannel(context: Context, channelId: String, name: String, importance: Int) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(channelId, name, importance)
        manager.createNotificationChannel(channel)
    }
}
