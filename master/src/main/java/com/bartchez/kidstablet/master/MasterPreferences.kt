package com.bartchez.kidstablet.master

import android.content.Context
import com.bartchez.kidstablet.common.AppInfo
import com.bartchez.kidstablet.common.ChildProfile

class MasterPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getManualIp(profile: ChildProfile): String {
        return prefs.getString(keyFor(profile), "")?.trim().orEmpty()
    }

    fun setManualIp(profile: ChildProfile, ip: String) {
        prefs.edit().putString(keyFor(profile), ip.trim()).apply()
    }

    fun getFavoriteApps(profile: ChildProfile): List<AppInfo> {
        return (0 until FAVORITE_SLOTS_COUNT).map { slotIndex ->
            val pkg = prefs.getString(favPkgKey(profile, slotIndex), null)
            val label = prefs.getString(favLabelKey(profile, slotIndex), null)
            if (!pkg.isNullOrBlank() && !label.isNullOrBlank()) {
                AppInfo(packageName = pkg, label = label, isMediaApp = true)
            } else {
                DEFAULT_FAVORITES[slotIndex]
            }
        }
    }

    fun setFavoriteApp(profile: ChildProfile, slotIndex: Int, app: AppInfo) {
        if (slotIndex !in 0 until FAVORITE_SLOTS_COUNT) return
        prefs.edit()
            .putString(favPkgKey(profile, slotIndex), app.packageName)
            .putString(favLabelKey(profile, slotIndex), app.label)
            .apply()
    }

    fun resetFavoriteApps(profile: ChildProfile) {
        val editor = prefs.edit()
        for (slotIndex in 0 until FAVORITE_SLOTS_COUNT) {
            editor.remove(favPkgKey(profile, slotIndex))
            editor.remove(favLabelKey(profile, slotIndex))
        }
        editor.apply()
    }

    private fun keyFor(profile: ChildProfile): String = "manual_ip_${profile.id.lowercase()}"
    private fun favPkgKey(profile: ChildProfile, slot: Int): String = "fav_app_pkg_${profile.id.lowercase()}_$slot"
    private fun favLabelKey(profile: ChildProfile, slot: Int): String = "fav_app_label_${profile.id.lowercase()}_$slot"

    companion object {
        private const val PREFS_NAME = "jeep_rear_control_prefs"
        const val FAVORITE_SLOTS_COUNT = 4

        val DEFAULT_FAVORITES = listOf(
            AppInfo("com.google.android.youtube", "YouTube", true),
            AppInfo("com.google.android.apps.youtube.kids", "YT Kids", true),
            AppInfo("com.netflix.mediaclient", "Netflix", true),
            AppInfo("com.disney.disneyplus", "Disney+", true)
        )
    }
}
