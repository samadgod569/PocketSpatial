package com.pocketspatial.models

/** Pixel layout of every virtual screen's texture: [browser bar | web content]. */
class SurfaceSpec(val width: Int) {
    val height: Int = (width * 0.6f).toInt()
    val barHeight: Int = (width * 0.055f).toInt()
    val webHeight: Int = height - barHeight

    companion object {
        fun forDisplay(displayWidthPx: Int): SurfaceSpec {
            val w = (minOf(1280, displayWidthPx) / 8) * 8
            return SurfaceSpec(w)
        }
    }
}
