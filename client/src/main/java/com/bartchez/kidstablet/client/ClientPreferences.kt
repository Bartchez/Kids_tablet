package com.bartchez.kidstablet.client

import android.content.Context
import com.bartchez.kidstablet.common.ChildProfile

class ClientPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var profile: ChildProfile
        get() = ChildProfile.fromId(prefs.getString(KEY_PROFILE, ChildProfile.OLIWIA.id))
            ?: ChildProfile.OLIWIA
        set(value) {
            prefs.edit().putString(KEY_PROFILE, value.id).apply()
        }

    var savedVolumeBeforeMute: Int
        get() = prefs.getInt(KEY_SAVED_VOLUME, 50)
        set(value) {
            prefs.edit().putInt(KEY_SAVED_VOLUME, value.coerceIn(1, 100)).apply()
        }

    companion object {
        private const val PREFS_NAME = "kids_tablet_client_prefs"
        private const val KEY_PROFILE = "child_profile"
        private const val KEY_SAVED_VOLUME = "saved_volume_before_mute"
    }
}
