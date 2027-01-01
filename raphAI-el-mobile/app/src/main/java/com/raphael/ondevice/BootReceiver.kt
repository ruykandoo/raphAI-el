package com.raphael.ondevice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "BootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_QUICKBOOT_POWERON) {
            Log.i(TAG, "Boot completed, starting services")

            // Auto-start SIP registration if configured
            // This would use SharedPreferences to get saved SIP config
            // and start the registration in background

            // For now, just log
            Log.i(TAG, "Would auto-register SIP and connect daemon")
        }
    }
}