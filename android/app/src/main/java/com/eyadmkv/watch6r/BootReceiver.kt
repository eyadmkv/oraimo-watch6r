package com.eyadmkv.watch6r

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/** Restarts the service after a reboot, only if the user asked for it and Bluetooth permission is still granted. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Config.startOnBoot(context) || !Config.wantRunning(context)) return
        val perm = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.ACCESS_FINE_LOCATION
        if (context.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) return
        runCatching { context.startForegroundService(Intent(context, WatchService::class.java)) }
    }
}
