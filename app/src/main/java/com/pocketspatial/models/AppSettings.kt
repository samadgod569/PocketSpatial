package com.pocketspatial.models

import android.content.Context

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("pocketspatial", Context.MODE_PRIVATE)

    @Volatile var alwaysShowPlanes: Boolean = prefs.getBoolean("alwaysShowPlanes", false)
        set(value) { field = value; prefs.edit().putBoolean("alwaysShowPlanes", value).apply() }

    @Volatile var showHorizontal: Boolean = prefs.getBoolean("showHorizontal", true)
        set(value) { field = value; prefs.edit().putBoolean("showHorizontal", value).apply() }

    @Volatile var desktopMode: Boolean = prefs.getBoolean("desktopMode", false)
        set(value) { field = value; prefs.edit().putBoolean("desktopMode", value).apply() }

    @Volatile var keepAwake: Boolean = prefs.getBoolean("keepAwake", true)
        set(value) { field = value; prefs.edit().putBoolean("keepAwake", value).apply() }
}
