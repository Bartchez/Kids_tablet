package com.bartchez.kidstablet.master

import android.content.Context
import com.bartchez.kidstablet.common.ChildProfile

class MasterPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getManualIp(profile: ChildProfile): String {
        return prefs.getString(keyFor(profile), "")?.trim().orEmpty()
    }

    fun setManualIp(profile: ChildProfile, ip: String) {
        prefs.edit().putString(keyFor(profile), ip.trim()).apply()
    }

    private fun keyFor(profile: ChildProfile): String = "manual_ip_${profile.id.lowercase()}"

    companion object {
        private const val PREFS_NAME = "jeep_rear_control_prefs"
    }
}
