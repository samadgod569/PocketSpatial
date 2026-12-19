package com.pocketspatial.rendering

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import com.google.ar.core.Camera
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.pocketspatial.ar.ArSessionManager
import com.pocketspatial.ar.CameraSnapshot
import com.pocketspatial.ar.Placement
import com.pocketspatial.models.AppSettings
import com.pocketspatial.models.ScreenModel
import com.pocketspatial.screens.ScreenManager
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs

/** GL thread: ARCore frame loop, camera background, plane overlay, anchored screen quads, tap placement. */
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
    private val planes = PlaneRenderer()
    private val quad = ScreenQuadRenderer()
    private val taps = ConcurrentLinkedQueue<FloatArray>()

    @Volatile private var resetRequested = false
    private var viewportW = 0
    private var viewportH = 0
    private var viewportChanged = false
    private var boundSession: Session? = null
    private var lastMessage: String? = "<unset>"

    private val view = FloatArray(16)
    private val proj = FloatArray(16)
    private val vp = FloatArray(16)

    fun queueTap(x: Float, y: Float) { taps.add(floatArrayOf(x, y)) }
    fun requestReset() { resetRequested = true }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        background.init()
        planes.init()
        quad.init()
        manager.invalidateGl() // new GL context: every screen texture must be rebuilt
        boundSession = null
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        viewportW = width
        viewportH = height
        viewportChanged = true
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        try {
            drawFrameInternal()
        } catch (t: Throwable) {
            Log.e(TAG, "Frame failed", t)
        }
    }

    private fun drawFrameInternal() {
        manager.drainGlTasks()
        if (resetRequested) doReset()

        val session = arSession.session ?: return
        manager.initPendingGl()

        if (boundSession !== session) {
            session.setCameraTextureName(background.textureId)
            boundSession = session
            viewportChanged = true
        }
        if (viewportChanged && viewportW > 0) {
            @Suppress("DEPRECATION")
            val rotation = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
            session.setDisplayGeometry(rotation, viewportW, viewportH)
            viewportChanged = false
        }

        val frame: Frame = try {
            session.update()
        } catch (e: CameraNotAvailableException) {
            postMessage("Camera unavailable. Close other apps that use the camera.")
            return
        } catch (e: Exception) {
            Log.w(TAG, "session.update failed", e)
            return
        }

        val camera = frame.camera
        background.draw(frame)

        if (camera.trackingState != TrackingState.TRACKING) {
            // Anchors are not reliable while tracking is lost: hide screens until relocalized.
            for (s in manager.screens) { s.model.worldCache = null; s.inView = false }
            taps.clear()
            postMessage(trackingMessage(camera))
            return
        }
        postMessage(null)

        camera.getProjectionMatrix(proj, 0, 0.05f, 50f)
        camera.getViewMatrix(view, 0)
        cameraSnapshot = CameraSnapshot(view.clone(), proj.clone(), viewportW, viewportH)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)

        while (true) {
            val t = taps.poll() ?: break
            handleTap(frame, camera, t[0], t[1])
        }

        val placing = placementTarget != null
        val showPlanes = placing || settings.alwaysShowPlanes
        if (showPlanes) {
            planes.draw(
                session.getAllTrackables(Plane::class.java), view, proj,
                walls = true, horizontals = settings.showHorizontal
            )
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

    private fun handleTap(frame: Frame, camera: Camera, x: Float, y: Float) {
        val target = placementTarget ?: return
        for (hit in frame.hitTest(x, y)) {
            val trackable = hit.trackable
            if (trackable !is Plane || !trackable.isPoseInPolygon(hit.hitPose)) continue
            if (trackable.type == Plane.Type.HORIZONTAL_DOWNWARD_FACING) continue

            val world = Placement.worldMatrix(hit.hitPose, trackable.type, camera.pose.translation, target.heightMeters)
            val anchor = hit.createAnchor()
            val anchorM = FloatArray(16)
            anchor.pose.toMatrix(anchorM, 0)
            val inv = FloatArray(16)
            Matrix.invertM(inv, 0, anchorM, 0)
            val local = FloatArray(16)
            Matrix.multiplyMM(local, 0, inv, 0, world, 0)

            val old = target.anchor
            target.baseLocal = local
            target.yawDegrees = 0f
            target.anchor = anchor
            old?.detach()
            placementTarget = null
            main.post { listener.onPlaced(target) }
            return
        }
        main.post { listener.onPlacementFailed("No surface found there. Keep scanning the wall, then tap a highlighted area.") }
    }

    private fun doReset() {
        resetRequested = false
        placementTarget = null
        for (s in manager.screens) s.model.releaseAnchor()
        cameraSnapshot = null
        boundSession = null
        val error = arSession.recreate()
        if (error != null) main.post { listener.onFatalError("Could not restart AR: $error") }
        else main.post { listener.onResetComplete() }
    }

    private fun postMessage(msg: String?) {
        if (msg == lastMessage) return
        lastMessage = msg
        main.post { listener.onTrackingMessage(msg) }
    }

    private fun trackingMessage(camera: Camera): String = when (camera.trackingState) {
        TrackingState.STOPPED -> "Tracking stopped. Try Reset."
        else -> when (camera.trackingFailureReason) {
            TrackingFailureReason.INSUFFICIENT_LIGHT -> "Too dark. Move to a brighter area."
            TrackingFailureReason.EXCESSIVE_MOTION -> "Moving too fast. Slow down."
            TrackingFailureReason.INSUFFICIENT_FEATURES -> "Point at a textured surface (not a blank wall)."
            TrackingFailureReason.CAMERA_UNAVAILABLE -> "Camera unavailable."
            else -> "Finding your surroundings. Move the phone slowly."
        }
    }

    private companion object {
        const val TAG = "ArRenderer"
    }
}
