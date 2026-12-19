package com.pocketspatial.rendering

import android.opengl.GLES20
import android.opengl.Matrix
import com.google.ar.core.Plane
import com.google.ar.core.TrackingState
import java.nio.FloatBuffer

/** Translucent overlay for detected planes. Walls are cyan, floors/tables are faint white. */
class PlaneRenderer {
    private var program = 0
    private var posLoc = 0
    private var mvpLoc = 0
    private var colorLoc = 0
    private var buffer: FloatBuffer = GlUtil.directFloats(3 * 256)
    private val model = FloatArray(16)
    private val mv = FloatArray(16)
    private val mvp = FloatArray(16)

    fun init() {
        program = GlUtil.program(VS, FS)
        posLoc = GLES20.glGetAttribLocation(program, "a_Position")
        mvpLoc = GLES20.glGetUniformLocation(program, "u_MVP")
        colorLoc = GLES20.glGetUniformLocation(program, "u_Color")
    }

    fun draw(planes: Collection<Plane>, view: FloatArray, proj: FloatArray, walls: Boolean, horizontals: Boolean) {
        GLES20.glUseProgram(program)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glEnableVertexAttribArray(posLoc)

        for (plane in planes) {
            if (plane.trackingState != TrackingState.TRACKING || plane.subsumedBy != null) continue
            if (plane.type == Plane.Type.HORIZONTAL_DOWNWARD_FACING) continue
            val vertical = plane.type == Plane.Type.VERTICAL
            if (vertical && !walls) continue
            if (!vertical && !horizontals) continue

            val poly = plane.polygon
            poly.rewind()
            val n = poly.remaining() / 2
            if (n < 3) continue

            val needed = (n + 2) * 3
            if (buffer.capacity() < needed) buffer = GlUtil.directFloats(needed * 2)
            buffer.clear()
            buffer.put(0f).put(0f).put(0f)
            var fx = 0f
            var fz = 0f
            for (i in 0 until n) {
                val x = poly.get()
                val z = poly.get()
                if (i == 0) { fx = x; fz = z }
                buffer.put(x).put(0f).put(z)
            }
            buffer.put(fx).put(0f).put(fz)
            buffer.position(0)

            plane.centerPose.toMatrix(model, 0)
            Matrix.multiplyMM(mv, 0, view, 0, model, 0)
            Matrix.multiplyMM(mvp, 0, proj, 0, mv, 0)
            GLES20.glUniformMatrix4fv(mvpLoc, 1, false, mvp, 0)
            if (vertical) GLES20.glUniform4f(colorLoc, 0.10f, 0.78f, 1.0f, 0.30f)
            else GLES20.glUniform4f(colorLoc, 1f, 1f, 1f, 0.10f)

            GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, 0, buffer)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, n + 2)
        }

        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    private companion object {
        val VS = """
            uniform mat4 u_MVP;
            attribute vec3 a_Position;
            void main() { gl_Position = u_MVP * vec4(a_Position, 1.0); }
        """.trimIndent()
        val FS = """
            precision mediump float;
            uniform vec4 u_Color;
            void main() { gl_FragColor = u_Color; }
        """.trimIndent()
    }
}
