package com.pocketspatial.screens

import android.os.SystemClock
import com.pocketspatial.browser.BrowserController
import com.pocketspatial.models.ScreenModel
import com.pocketspatial.rendering.BrowserSurface

/** A screen = pure data (model) + its own WebView (browser) + its own GL texture (surface). */
class VirtualScreen(val model: ScreenModel, val surface: BrowserSurface) {
    lateinit var browser: BrowserController

    @Volatile var dirty = true
    @Volatile var boostUntil = 0L
    @Volatile var inView = false
    var lastDraw = 0L

    val id: String get() = model.id

    /** Repaint at a high rate for a short while (after touches / page changes). */
    fun boost(ms: Long = 800L) {
        boostUntil = maxOf(boostUntil, SystemClock.uptimeMillis() + ms)
        dirty = true
    }
}
