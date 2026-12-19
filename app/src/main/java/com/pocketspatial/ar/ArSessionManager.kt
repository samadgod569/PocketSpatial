package com.pocketspatial.ar

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import kotlin.math.atan
import kotlin.math.abs

/**
 * Sensor-based tracking (no ARCore, works on any phone with a gyroscope).
 *
 * - Orientation: GAME_ROTATION_VECTOR (fallback ROTATION_VECTOR) -> camera rotation, 3 degrees of freedom.
 * - Camera image: Camera2 streaming into a SurfaceTexture owned by the GL thread.
 */
class ArSessionManager(private val activity: Activity) : SensorEventListener {

    sealed class ResumeResult {
        object Ready : ResumeResult()
        class Failed(val message: String) : ResumeResult()
    }

    /** Camera geometry needed to draw the background and build a matching projection. */
    class CameraInfo(
        val previewWidth: Int,
        val previewHeight: Int,
        val sensorOrientation: Int,
        /** Field of view along the sensor's long / short side, radians. */
        val fovLong: Float,
        val fovShort: Float
    )

    @Volatile var cameraInfo: CameraInfo = CameraInfo(1280, 720, 90, Math.toRadians(66.0).toFloat(), Math.toRadians(52.0).toFloat())
        private set

    /** Called on the main thread when the camera fails after startup. */
    var onError: ((String) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val sensorManager = activity.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val cameraManager = activity.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    // ---- orientation -------------------------------------------------------------------------

    private val rotation = FloatArray(9)
    private val rotLock = Any()
    @Volatile private var hasRotation = false

    /** Camera-to-world rotation in OpenGL world axes (x east, y up, z south), column-major 3x3 copied into [out]. False until the first sensor event. */
    fun cameraToWorld(out: FloatArray): Boolean {
        if (!hasRotation) return false
        val r = FloatArray(9)
        synchronized(rotLock) { System.arraycopy(rotation, 0, r, 0, 9) }
        // r (row-major) maps device -> ENU (x east, y north, z up). GL world = (e, u, -n).
        // Row i of M*r:  x = r row 0,  y = r row 2,  z = -(r row 1).   Output column-major.
        // out[col*3+row]
        for (c in 0 until 3) {
            out[c * 3 + 0] = r[0 * 3 + c]
            out[c * 3 + 1] = r[2 * 3 + c]
            out[c * 3 + 2] = -r[1 * 3 + c]
        }
        return true
    }

    override fun onSensorChanged(event: SensorEvent) {
        val tmp = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(tmp, event.values)
        synchronized(rotLock) { System.arraycopy(tmp, 0, rotation, 0, 9) }
        hasRotation = true
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---- camera --------------------------------------------------------------------------------

    private var cameraId: String? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var capture: CameraCaptureSession? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var running = false
    private var generation = 0

    /** Main thread. */
    fun resume(): ResumeResult {
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: return ResumeResult.Failed("This phone has no rotation sensor (gyroscope), which PocketSpatial needs for tracking.")
        val id = pickCamera() ?: return ResumeResult.Failed("No back camera was found on this device.")
        cameraId = id

        hasRotation = false
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)

        synchronized(this) {
            running = true
            generation++
            val t = HandlerThread("ps-camera").also { it.start() }
            thread = t
            handler = Handler(t.looper)
            openCameraLocked()
        }
        return ResumeResult.Ready
    }

    fun pause() {
        sensorManager.unregisterListener(this)
        synchronized(this) {
            running = false
            generation++
            closeCameraLocked()
            thread?.quitSafely()
            thread = null
            handler = null
        }
    }

    fun close() {
        pause()
        synchronized(this) {
            surface?.release(); surface = null
            surfaceTexture = null
        }
    }

    /** Restart: re-zero heading and reopen the camera. */
    fun recreate(): String? {
        sensorManager.unregisterListener(this)
        hasRotation = false
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: return "No rotation sensor."
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        return null
    }

    /** GL thread: hands over the SurfaceTexture bound to the camera OES texture. */
    fun attachSurfaceTexture(st: SurfaceTexture) {
        synchronized(this) {
            closeCameraLocked()
            surface?.release()
            surfaceTexture = st
            surface = Surface(st)
            if (running) openCameraLocked()
        }
    }

    private fun pickCamera(): String? {
        var fallback: String? = null
        for (id in cameraManager.cameraIdList) {
            val c = cameraManager.getCameraCharacteristics(id)
            if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: continue
            if (!caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) continue
            if (c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) == null) continue
            if (fallback == null) fallback = id
        }
        return fallback
    }

    private fun computeInfo(id: String): CameraInfo {
        val c = cameraManager.getCameraCharacteristics(id)
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val sizes = map.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray()
        // Largest size up to 1920x1080, preferring 16:9 / 4:3.
        val best = sizes
            .filter { it.width <= 1920 && it.height <= 1080 && it.width >= it.height }
            .sortedWith(compareByDescending<android.util.Size> { score(it) }.thenByDescending { it.width * it.height })
            .firstOrNull() ?: sizes.minByOrNull { abs(it.width - 1280) + abs(it.height - 720) }
            ?: android.util.Size(1280, 720)
        val orientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val phys = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        var fovLong = Math.toRadians(66.0).toFloat()
        var fovShort = Math.toRadians(52.0).toFloat()
        if (phys != null && focal != null && focal > 0f) {
            val longSide = maxOf(phys.width, phys.height)
            val shortSide = minOf(phys.width, phys.height)
            fovLong = (2.0 * atan((longSide / (2f * focal)).toDouble())).toFloat()
            fovShort = (2.0 * atan((shortSide / (2f * focal)).toDouble())).toFloat()
        }
        return CameraInfo(best.width, best.height, orientation, fovLong, fovShort)
    }

    private fun score(s: android.util.Size): Int {
        val r = s.width.toFloat() / s.height
        return if (abs(r - 16f / 9f) < 0.02f || abs(r - 4f / 3f) < 0.02f) 1 else 0
    }

    @SuppressLint("MissingPermission")
    private fun openCameraLocked() {
        val id = cameraId ?: return
        val st = surfaceTexture ?: return
        val h = handler ?: return
        val gen = generation
        try {
            val info = computeInfo(id)
            cameraInfo = info
            st.setDefaultBufferSize(info.previewWidth, info.previewHeight)
            cameraManager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    synchronized(this@ArSessionManager) {
                        if (gen != generation || !running) { camera.close(); return }
                        device = camera
                        startSessionLocked(camera, gen)
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    reportError("The camera was disconnected. Close other apps that use it and reopen PocketSpatial.", gen)
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    reportError("The camera is unavailable (error $error). Close other apps that use it and reopen PocketSpatial.", gen)
                }
            }, h)
        } catch (e: CameraAccessException) {
            reportError("Could not open the camera: ${e.message}", gen)
        } catch (e: SecurityException) {
            reportError("Camera permission is missing.", gen)
        } catch (e: Exception) {
            reportError("Could not start the camera: ${e.message ?: e.javaClass.simpleName}", gen)
        }
    }

    @Suppress("DEPRECATION")
    private fun startSessionLocked(camera: CameraDevice, gen: Int) {
        val s = surface ?: return
        val h = handler ?: return
        try {
            camera.createCaptureSession(listOf(s), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    synchronized(this@ArSessionManager) {
                        if (gen != generation || !running || device !== camera) { session.close(); return }
                        capture = session
                        try {
                            val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                            req.addTarget(s)
                            req.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            req.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            session.setRepeatingRequest(req.build(), null, h)
                        } catch (e: Exception) {
                            reportError("Could not start the camera preview: ${e.message ?: e.javaClass.simpleName}", gen)
                        }
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    reportError("Could not configure the camera.", gen)
                }
            }, h)
        } catch (e: Exception) {
            reportError("Could not start the camera: ${e.message ?: e.javaClass.simpleName}", gen)
        }
    }

    private fun closeCameraLocked() {
        try { capture?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        capture = null
        device = null
    }

    private fun reportError(message: String, gen: Int) {
        synchronized(this) { if (gen != generation) return }
        main.post { onError?.invoke(message) }
    }
}
