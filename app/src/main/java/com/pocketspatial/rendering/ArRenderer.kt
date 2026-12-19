package com.pocketspatial.rendering

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.pocketspatial.ar.ArSessionManager
import com.pocketspatial.ar.CameraSnapshot
import com.pocketspatial.ar.Placement
import com.pocketspatial.ar.RayCaster
import com.pocketspatial.models.AppSettings
import com.pocketspatial.models.ScreenModel
import com.pocketspatial.screens.ScreenManager
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.tan

/** GL thread: sensor tracking, camera background, world-fixed screen quads, tap placement. */
class ArRenderer(
    private val context: Context,
    private val arSession: ArSessionManager,
    private val manager: ScreenManager,
    private val settings: AppSettings,
    private val listener: Listener
) : GLSurfaceView.Renderer {

    interface Listener {
        fun onTrackingMessage(message: String?)
        fun onPlaced(model: ScreenModel)
        fun onPlacementFailed(message: String)
        fun onResetComplete()
        fun onFatalError(message: String)
    }

    @Volatile var placementTarget: ScreenModel? = null
    @Volatile var cameraSnapshot: CameraSnapshot? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private val background = BackgroundRenderer()
    private val quad = ScreenQuadRenderer()
    private val taps = ConcurrentLinkedQueue<FloatArray>()

    @Volatile private var resetRequested = false
    private var viewportW = 0
    private var viewportH = 0
    private var lastMessage: String? = "<unset>"

    private val view = FloatArray(16)
    private val proj = FloatArray(16)
    private val vp = FloatArray(16)

    fun queueTap(x: Float, y: Float) { taps.add(floatArrayOf(x, y)) }
    fun requestReset() { resetRequested = true }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        background.init()
        quad.init()
        manager.invalidateGl() // new GL context: every screen texture must be rebuilt
        background.surfaceTexture?.let { arSession.attachSurfaceTexture(it) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        viewportW = width
        viewportH = height
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        try {
            drawFrameInternal()
        } catch (t: Throwable) {
            Log.e(TAG, "Frame failed", t)
        }
    }

    private val c2w = FloatArray(9)

    private fun drawFrameInternal() {
        manager.drainGlTasks()
        if (resetRequested) doReset()
        manager.initPendingGl()

        background.update()
        val info = arSession.cameraInfo
        background.draw(info, viewportW, viewportH)

        if (viewportW <= 0 || viewportH <= 0) return

        if (!arSession.cameraToWorld(c2w)) {
            for (s in manager.screens) { s.model.worldCache = null; s.inView = false }
            taps.clear()
            postMessage("Starting motion sensors…")
            return
        }
        postMessage(null)

        // View matrix = inverse of camera-to-world rotation (camera sits at the origin).
        // c2w is column-major 3x3; its transpose goes into the upper-left of the column-major 4x4.
        Matrix.setIdentityM(view, 0)
        for (r in 0 until 3) for (c in 0 until 3) view[c * 4 + r] = c2w[r * 3 + c]

        val aImgPortrait = if (info.sensorOrientation % 180 == 90) info.previewHeight.toFloat() / info.previewWidth
                           else info.previewWidth.toFloat() / info.previewHeight
        val aScr = viewportW.toFloat() / viewportH
        val fvImg = if (info.sensorOrientation % 180 == 90) info.fovLong else info.fovShort
        val cy = if (aScr < aImgPortrait) 1f else aImgPortrait / aScr
        val fovY = 2f * Math.atan((tan(fvImg / 2f) * cy).toDouble()).toFloat()
        Matrix.perspectiveM(proj, 0, Math.toDegrees(fovY.toDouble()).toFloat(), aScr, 0.05f, 50f)

        cameraSnapshot = CameraSnapshot(view.clone(), proj.clone(), viewportW, viewportH)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)

        while (true) {
            val t = taps.poll() ?: break
            handleTap(t[0], t[1])
        }

        drawScreens()
    }

    private fun drawScreens() {
        val selectedId = manager.selectedId
        val noScale = FloatArray(16)
        val scaled = FloatArray(16)
        val mvp = FloatArray(16)

        for (s in manager.screens) {
            val model = s.model
            val world = model.computeWorld()
            model.worldCache = world
            if (world == null || !model.visible) { s.inView = false; continue }

            s.surface.updateTexture()
            if (!s.surface.isReady || s.surface.textureId == 0) continue

            Matrix.multiplyMM(noScale, 0, vp, 0, world, 0)
            val cw = noScale[15]
            s.inView = cw > 0f && abs(noScale[12] / cw) < 1.3f && abs(noScale[13] / cw) < 1.3f

            val w = model.widthMeters
            val h = model.heightMeters
            Matrix.scaleM(scaled, 0, world, 0, w, h, 1f)
            Matrix.multiplyMM(mvp, 0, vp, 0, scaled, 0)
            quad.drawTexture(s.surface.textureId, s.surface.texMatrix, mvp)

            if (s.id == selectedId) quad.drawFrame(noScale, w, h, 0.012f, 0.30f, 0.64f, 1.0f)
            else quad.drawFrame(noScale, w, h, 0.007f, 0.13f, 0.14f, 0.16f)
        }
    }

    private fun handleTap(x: Float, y: Float) {
        val target = placementTarget ?: return
        val snap = cameraSnapshot ?: return
        val ray = RayCaster.fromScreen(x, y, snap)
        if (ray == null) {
            main.post { listener.onPlacementFailed("Could not place the screen. Try again.") }
            return
        }
        target.worldBase = Placement.worldMatrix(ray, settings.placementDistance)
        target.yawDegrees = 0f
        placementTarget = null
        main.post { listener.onPlaced(target) }
    }

    private fun doReset() {
        resetRequested = false
        placementTarget = null
        for (s in manager.screens) s.model.releaseAnchor()
        cameraSnapshot = null
        val error = arSession.recreate()
        if (error != null) main.post { listener.onFatalError("Could not restart tracking: $error") }
        else main.post { listener.onResetComplete() }
    }

    private fun postMessage(msg: String?) {
        if (msg == lastMessage) return
        lastMessage = msg
        main.post { listener.onTrackingMessage(msg) }
    }

    private companion object {
        const val TAG = "ArRenderer"
    }
}
