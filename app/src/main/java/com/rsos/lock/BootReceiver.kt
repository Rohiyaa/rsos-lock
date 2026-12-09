package com.rsos.lock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return

        if (action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            SecurityPrefs.getInstance(ctx).isLocked = true
            RootPropertyHelper.setLockedPropertyAsync(true)
            LockMonitorService.startService(ctx)
            LockMonitorService.launchLockScreen(ctx)
        }
    }
}
