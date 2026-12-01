package com.bartchez.kidstablet.client.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.bartchez.kidstablet.client.service.TabletAgentService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            Log.i(TAG, "Boot detected ($action) -> starting TabletAgentService")
            TabletAgentService.start(context)
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
