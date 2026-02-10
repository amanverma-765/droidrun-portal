package com.droidrun.portal.util

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import com.droidrun.portal.events.DroidrunNotificationListener

object PermissionUtils {
    fun isNotificationServiceEnabled(context: Context): Boolean {
        val componentName = ComponentName(context, DroidrunNotificationListener::class.java)
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        return flat?.contains(componentName.flattenToString()) == true
    }
}
