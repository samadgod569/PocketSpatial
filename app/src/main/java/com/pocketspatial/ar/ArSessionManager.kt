package com.pocketspatial.ar

import android.app.Activity
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException

/** Owns the ARCore Session. Camera is owned exclusively by ARCore (no CameraX). */
class ArSessionManager(private val activity: Activity) {

    sealed class ResumeResult {
        object Ready : ResumeResult()
        object InstallRequested : ResumeResult()
        class Failed(val message: String) : ResumeResult()
    }

    @Volatile
    var session: Session? = null
        private set

    private var installRequested = false

    /** Main thread, with the GLSurfaceView paused. */
    fun resume(): ResumeResult {
        return try {
            var s = session
            if (s == null) {
                val status = ArCoreApk.getInstance().requestInstall(activity, !installRequested)
                if (status == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installRequested = true
                    return ResumeResult.InstallRequested
                }
                s = createSession()
            }
            s.resume()
            session = s
            ResumeResult.Ready
        } catch (e: UnavailableUserDeclinedInstallationException) {
            ResumeResult.Failed("Google Play Services for AR (ARCore) is required. Please install it and reopen the app.")
        } catch (e: UnavailableArcoreNotInstalledException) {
            ResumeResult.Failed("Google Play Services for AR (ARCore) is not installed.")
        } catch (e: UnavailableApkTooOldException) {
            ResumeResult.Failed("Please update Google Play Services for AR (ARCore) and reopen the app.")
        } catch (e: UnavailableSdkTooOldException) {
            ResumeResult.Failed("Please update PocketSpatial: it is too old for the installed ARCore.")
        } catch (e: UnavailableDeviceNotCompatibleException) {
            ResumeResult.Failed("This device does not support ARCore, so PocketSpatial cannot run on it.")
        } catch (e: CameraNotAvailableException) {
            ResumeResult.Failed("The camera is in use by another app. Close it and reopen PocketSpatial.")
        } catch (e: Exception) {
            ResumeResult.Failed("Could not start AR: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun pause() {
        session?.pause()
    }

    fun close() {
        session?.close()
        session = null
    }

    /** GL thread. Throws away the session (and thus all anchors) and starts a fresh one. Returns error text or null. */
    fun recreate(): String? {
        return try {
            session?.pause()
            session?.close()
            session = null
            val s = createSession()
            s.resume()
            session = s
            null
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    private fun createSession(): Session {
        val s = Session(activity)
        val config = Config(s)
        config.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
        config.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
        config.focusMode = Config.FocusMode.AUTO
        config.lightEstimationMode = Config.LightEstimationMode.DISABLED
        config.depthMode = Config.DepthMode.DISABLED
        config.instantPlacementMode = Config.InstantPlacementMode.DISABLED
        s.configure(config)
        return s
    }
}
