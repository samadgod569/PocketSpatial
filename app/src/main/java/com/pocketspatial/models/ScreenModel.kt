package com.pocketspatial.models

import android.opengl.Matrix
import java.util.UUID

/**
 * Pure data for one virtual screen. World pose = worldBase * rotY(yaw).
 * Size = BASE size * scale (aspect ratio is fixed).
 */
class ScreenModel(val name: String, initialUrl: String) {
    val id: String = UUID.randomUUID().toString()

    @Volatile var url: String = initialUrl
    /** Rigid world matrix (columns right, up, normal, position) set when the screen is placed. */
    @Volatile var worldBase: FloatArray? = null
    @Volatile var yawDegrees: Float = 0f
    @Volatile var scale: Float = 1f
    @Volatile var visible: Boolean = true
    @Volatile var interactive: Boolean = true

    /** Published by the GL thread each frame (null when not tracked). Safe to read anywhere. */
    @Volatile var worldCache: FloatArray? = null

    val widthMeters: Float get() = BASE_WIDTH * scale
    val heightMeters: Float get() = BASE_HEIGHT * scale
    val isPlaced: Boolean get() = worldBase != null

    /** World position in metres, from the last tracked frame. */
    val position: FloatArray?
        get() = worldCache?.let { floatArrayOf(it[12], it[13], it[14]) }

    /** GL thread only. */
    fun computeWorld(): FloatArray? {
        val base = worldBase ?: return null
        val rot = FloatArray(16)
        Matrix.setRotateM(rot, 0, yawDegrees, 0f, 1f, 0f)
        val out = FloatArray(16)
        Matrix.multiplyMM(out, 0, base, 0, rot, 0)
        return out
    }

    /** Forgets the placement (name kept so callers need no change). */
    fun releaseAnchor() {
        worldBase = null
        worldCache = null
    }

    companion object {
        const val BASE_WIDTH = 1.0f
        const val BASE_HEIGHT = 0.6f
        const val MIN_SCALE = 0.4f
        const val MAX_SCALE = 2.5f

        fun identity(): FloatArray = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    }
}
