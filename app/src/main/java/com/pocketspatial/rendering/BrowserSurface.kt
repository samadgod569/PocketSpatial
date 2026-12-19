package com.pocketspatial.rendering

import android.graphics.Canvas
import android.graphics.SurfaceTexture
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The bridge between Android views and GL: the main thread paints into [surface] (software canvas),
 * the GL thread latches the newest frame into an external OES texture.
 * At most one frame is ever in flight, so the main thread can never block on a stalled GL thread.
 */
class BrowserSurface(val width: Int, val height: Int) {
    private val lock = Any()
    private var surfaceTexture: SurfaceTexture? = null

    @Volatile private var surface: Surface? = null
    @Volatile var textureId = 0
        private set

    val texMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    private val frameAvailable = AtomicBoolean(false)
    @Volatile private var inFlight = false
    @Volatile private var inFlightSince = 0L

    val isReady: Boolean get() = surface != null

    /** GL thread. */
    fun initGl() {
        val id = GlUtil.externalTexture() // generates, binds and configures a fresh OES texture
        val st = SurfaceTexture(id)
        st.setDefaultBufferSize(width, height)
        st.setOnFrameAvailableListener { frameAvailable.set(true) }
        synchronized(lock) {
            textureId = id
            surfaceTexture = st
            surface = Surface(st)
        }
    }

    /** GL thread, every frame. */
    fun updateTexture() {
        val st = surfaceTexture ?: return
        if (frameAvailable.getAndSet(false)) {
            try {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
            } catch (e: Exception) {
                Log.w(TAG, "updateTexImage failed", e)
            }
            inFlight = false
        }
    }

    /** Main thread. Skips if the previous frame has not been consumed yet. */
    fun draw(block: (Canvas) -> Unit) {
        if (inFlight && SystemClock.uptimeMillis() - inFlightSince < 500) return
        synchronized(lock) {
            val s = surface ?: return
            inFlight = true
            inFlightSince = SystemClock.uptimeMillis()
            try {
                val canvas = s.lockCanvas(null)
                try {
                    block(canvas)
                } finally {
                    s.unlockCanvasAndPost(canvas)
                }
            } catch (e: Exception) {
                inFlight = false
                Log.w(TAG, "paint failed", e)
            }
        }
    }

    /** The EGL context was lost: GL objects are already gone, just drop our references. */
    fun dropGlState() {
        release(deleteTexture = false)
    }

    fun release(deleteTexture: Boolean) {
        synchronized(lock) {
            surface?.release()
            surfaceTexture?.release()
            surface = null
            surfaceTexture = null
            if (deleteTexture && textureId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            }
            textureId = 0
            inFlight = false
            frameAvailable.set(false)
        }
    }

    private companion object {
        const val TAG = "BrowserSurface"
    }
}
