package com.bartchez.kidstablet.client.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.bartchez.kidstablet.client.service.TabletAgentService
import com.bartchez.kidstablet.common.NetworkLog

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action in SUPPORTED_ACTIONS) {
            Log.i(TAG, "Autostart trigger ($action) -> starting TabletAgentService in background")
            NetworkLog.log("BOOT", "Autostart w tle ($action)")
            runCatching {
                TabletAgentService.start(context.applicationContext)
            }.onFailure { e ->
                Log.w(TAG, "Deferred autostart failed for $action: ${e.message}")
                NetworkLog.log("BOOT", "Blad startu ($action): ${e.message}")
            }
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
    }
}
