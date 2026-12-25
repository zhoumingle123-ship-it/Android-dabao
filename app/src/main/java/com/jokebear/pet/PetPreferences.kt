package com.jokebear.pet

import android.content.Context
import android.content.SharedPreferences

class PetPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var overlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, value).apply()

    var petScale: Float
        get() = prefs.getFloat(KEY_SCALE, 1.0f).coerceIn(0.5f, 1.8f)
        set(value) = prefs.edit().putFloat(KEY_SCALE, value.coerceIn(0.5f, 1.8f)).apply()

    var petAlpha: Float
        get() = prefs.getFloat(KEY_ALPHA, 1.0f).coerceIn(0.3f, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_ALPHA, value.coerceIn(0.3f, 1.0f)).apply()

    var clickThrough: Boolean
        get() = prefs.getBoolean(KEY_CLICK_THROUGH, false)
        set(value) = prefs.edit().putBoolean(KEY_CLICK_THROUGH, value).apply()

    var scheduleTrigger: Boolean
        get() = prefs.getBoolean(KEY_SCHEDULE_TRIGGER, true)
        set(value) = prefs.edit().putBoolean(KEY_SCHEDULE_TRIGGER, value).apply()

    var batteryLink: Boolean
        get() = prefs.getBoolean(KEY_BATTERY_LINK, true)
        set(value) = prefs.edit().putBoolean(KEY_BATTERY_LINK, value).apply()

    var edgeSnap: Boolean
        get() = prefs.getBoolean(KEY_EDGE_SNAP, true)
        set(value) = prefs.edit().putBoolean(KEY_EDGE_SNAP, value).apply()

    var lockedStateId: String?
        get() = prefs.getString(KEY_LOCKED_STATE, null)
        set(value) {
            if (value == null) prefs.edit().remove(KEY_LOCKED_STATE).apply()
            else prefs.edit().putString(KEY_LOCKED_STATE, value).apply()
        }

    var posX: Int
        get() = prefs.getInt(KEY_POS_X, UNSET_POS)
        set(value) = prefs.edit().putInt(KEY_POS_X, value).apply()

    var posY: Int
        get() = prefs.getInt(KEY_POS_Y, UNSET_POS)
        set(value) = prefs.edit().putInt(KEY_POS_Y, value).apply()

    companion object {
        private const val PREFS_NAME = "jokebear_pet_prefs"
        private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
        private const val KEY_SCALE = "pet_scale"
        private const val KEY_ALPHA = "pet_alpha"
        private const val KEY_CLICK_THROUGH = "click_through"
        private const val KEY_SCHEDULE_TRIGGER = "schedule_trigger"
        private const val KEY_BATTERY_LINK = "battery_link"
        private const val KEY_EDGE_SNAP = "edge_snap"
        private const val KEY_LOCKED_STATE = "locked_state"
        private const val KEY_POS_X = "pos_x"
        private const val KEY_POS_Y = "pos_y"
        const val UNSET_POS = Int.MIN_VALUE
    }
}
