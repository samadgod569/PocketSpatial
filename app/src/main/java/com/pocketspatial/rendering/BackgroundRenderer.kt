package com.pocketspatial.rendering

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import com.pocketspatial.ar.ArSessionManager
import java.util.concurrent.atomic.AtomicBoolean

/** Draws the Camera2 image (aspect-fill, rotated upright for a portrait screen) as a full-screen background. */
class BackgroundRenderer {
    var textureId = 0
        private set

    /** Created in [init] on the GL thread. */
    var surfaceTexture: SurfaceTexture? = null
        private set

    private val frameAvailable = AtomicBoolean(false)
    private var hasFrame = false
    private val stMatrix = FloatArray(16)
    private val texMat = FloatArray(16)

    private var program = 0
    private var posLoc = 0
    private var samplerLoc = 0
    private var texMatLoc = 0
    private val quad = GlUtil.directFloats(floatArrayOf(-1f, -1f, -1f, 1f, 1f, -1f, 1f, 1f))

    fun init() {
        textureId = GlUtil.externalTexture()
        program = GlUtil.program(VS, FS)
        posLoc = GLES20.glGetAttribLocation(program, "a_Position")
        samplerLoc = GLES20.glGetUniformLocation(program, "s_Texture")
        texMatLoc = GLES20.glGetUniformLocation(program, "u_TexMat")
        surfaceTexture?.release()
        hasFrame = false
        frameAvailable.set(false)
        surfaceTexture = SurfaceTexture(textureId).also { st ->
            st.setOnFrameAvailableListener { frameAvailable.set(true) }
        }
    }

    /** GL thread, once per frame: pulls the newest camera image. */
    fun update() {
        val st = surfaceTexture ?: return
        if (frameAvailable.getAndSet(false)) {
            try {
                st.updateTexImage()
                st.getTransformMatrix(stMatrix)
                hasFrame = true
            } catch (_: Exception) {
            }
        }
    }

    fun draw(info: ArSessionManager.CameraInfo, viewportW: Int, viewportH: Int) {
        if (!hasFrame || viewportW <= 0 || viewportH <= 0) return

        // Screen uv -> upright image coords (aspect-fill crop) -> sensor coords (rotation) -> texture coords.
        val rot = info.sensorOrientation
        val imgW: Float
        val imgH: Float
        if (rot % 180 == 90) { imgW = info.previewHeight.toFloat(); imgH = info.previewWidth.toFloat() }
        else { imgW = info.previewWidth.toFloat(); imgH = info.previewHeight.toFloat() }
        val aImg = imgW / imgH
        val aScr = viewportW.toFloat() / viewportH
        val cx = if (aScr < aImg) aScr / aImg else 1f
        val cy = if (aScr < aImg) 1f else aImg / aScr

        val crop = FloatArray(16)
        Matrix.setIdentityM(crop, 0)
        Matrix.translateM(crop, 0, 0.5f, 0.5f, 0f)
        Matrix.scaleM(crop, 0, cx, cy, 1f)
        Matrix.translateM(crop, 0, -0.5f, -0.5f, 0f)

        val rotM = FloatArray(16)
        Matrix.setIdentityM(rotM, 0)
        Matrix.translateM(rotM, 0, 0.5f, 0.5f, 0f)
        Matrix.rotateM(rotM, 0, rot.toFloat(), 0f, 0f, 1f)
        Matrix.translateM(rotM, 0, -0.5f, -0.5f, 0f)

        val tmp = FloatArray(16)
        Matrix.multiplyMM(tmp, 0, rotM, 0, crop, 0)
        Matrix.multiplyMM(texMat, 0, stMatrix, 0, tmp, 0)

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUseProgram(program)
        GLES20.glUniform1i(samplerLoc, 0)
        GLES20.glUniformMatrix4fv(texMatLoc, 1, false, texMat, 0)

        quad.position(0)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posLoc)

        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    private companion object {
        val VS = """
            attribute vec4 a_Position;
            uniform mat4 u_TexMat;
            varying vec2 v_Tex;
            void main() {
                gl_Position = a_Position;
                vec2 uv = a_Position.xy * 0.5 + 0.5;
                v_Tex = (u_TexMat * vec4(uv, 0.0, 1.0)).xy;
            }
        """.trimIndent()

        val FS = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 v_Tex;
            uniform samplerExternalOES s_Texture;
            void main() {
                gl_FragColor = texture2D(s_Texture, v_Tex);
            }
        """.trimIndent()
    }
}
