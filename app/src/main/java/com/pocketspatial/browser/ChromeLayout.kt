package com.pocketspatial.browser

import com.pocketspatial.models.SurfaceSpec

/** Hit regions of the browser bar drawn at the top of every screen texture. Cells are bar-height squares. */
object ChromeLayout {
    enum class Cell { BACK, FORWARD, REFRESH, ADDRESS, CLOSE }

    fun hit(spec: SurfaceSpec, x: Float, y: Float): Cell? {
        val b = spec.barHeight.toFloat()
        if (y < 0f || y >= b) return null
        return when {
            x < b -> Cell.BACK
            x < 2 * b -> Cell.FORWARD
            x < 3 * b -> Cell.REFRESH
            x >= spec.width - b -> Cell.CLOSE
            else -> Cell.ADDRESS
        }
    }
}
