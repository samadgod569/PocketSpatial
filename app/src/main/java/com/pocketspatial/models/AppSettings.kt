package com.pocketspatial.models

import android.content.Context

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("pocketspatial", Context.MODE_PRIVATE)

    /** Distance in metres at which new screens are placed along the tapped direction. */
    @Volatile var placementDistance: Float = prefs.getFloat("placementDistance", 1.6f)
        set(value) { field = value; prefs.edit().putFloat("placementDistance", value).apply() }

    @Volatile var desktopMode: Boolean = prefs.getBoolean("desktopMode", false)
        set(value) { field = value; prefs.edit().putBoolean("desktopMode", value).apply() }

    @Volatile var keepAwake: Boolean = prefs.getBoolean("keepAwake", true)
        set(value) { field = value; prefs.edit().putBoolean("keepAwake", value).apply() }
}
