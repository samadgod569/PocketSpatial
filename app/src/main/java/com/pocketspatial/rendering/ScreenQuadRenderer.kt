package com.pocketspatial.rendering

import android.opengl.GLES11Ext
import android.opengl.GLES20

/** Draws a unit quad textured with a SurfaceTexture (the browser), plus a coloured frame around it. */
class ScreenQuadRenderer {
    private var texProgram = 0
    private var tPos = 0
    private var tTex = 0
    private var tMvp = 0
    private var tTexMat = 0
    private var tSampler = 0

    private var colProgram = 0
    private var cPos = 0
    private var cMvp = 0
    private var cColor = 0

    // x, y, u, v (triangle strip). (0,0) = bottom-left of the image.
    private val quad = GlUtil.directFloats(
        floatArrayOf(
            -0.5f, -0.5f, 0f, 0f,
            0.5f, -0.5f, 1f, 0f,
            -0.5f, 0.5f, 0f, 1f,
            0.5f, 0.5f, 1f, 1f
        )
    )
    private val ring = GlUtil.directFloats(20)
    private val xs = floatArrayOf(-1f, 1f, 1f, -1f, -1f)
    private val ys = floatArrayOf(-1f, -1f, 1f, 1f, -1f)

    fun init() {
        texProgram = GlUtil.program(TEX_VS, TEX_FS)
        tPos = GLES20.glGetAttribLocation(texProgram, "a_Position")
        tTex = GLES20.glGetAttribLocation(texProgram, "a_TexCoord")
        tMvp = GLES20.glGetUniformLocation(texProgram, "u_MVP")
        tTexMat = GLES20.glGetUniformLocation(texProgram, "u_TexMatrix")
        tSampler = GLES20.glGetUniformLocation(texProgram, "s_Texture")

        colProgram = GlUtil.program(COL_VS, COL_FS)
        cPos = GLES20.glGetAttribLocation(colProgram, "a_Position")
        cMvp = GLES20.glGetUniformLocation(colProgram, "u_MVP")
        cColor = GLES20.glGetUniformLocation(colProgram, "u_Color")
    }

    /** [mvp] must include the screen's width/height scale. */
    fun drawTexture(textureId: Int, texMatrix: FloatArray, mvp: FloatArray) {
        GLES20.glUseProgram(texProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniform1i(tSampler, 0)
        GLES20.glUniformMatrix4fv(tMvp, 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(tTexMat, 1, false, texMatrix, 0)

        quad.position(0)
        GLES20.glVertexAttribPointer(tPos, 2, GLES20.GL_FLOAT, false, 16, quad)
        quad.position(2)
        GLES20.glVertexAttribPointer(tTex, 2, GLES20.GL_FLOAT, false, 16, quad)
        quad.position(0)
        GLES20.glEnableVertexAttribArray(tPos)
        GLES20.glEnableVertexAttribArray(tTex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(tPos)
        GLES20.glDisableVertexAttribArray(tTex)
    }

    /** [mvp] has NO scale; w,h,t are in metres. */
    fun drawFrame(mvp: FloatArray, w: Float, h: Float, t: Float, r: Float, g: Float, b: Float) {
        val ox = w / 2f + t
        val oy = h / 2f + t
        val ix = w / 2f
        val iy = h / 2f
        ring.clear()
        for (i in 0..4) {
            ring.put(xs[i] * ox).put(ys[i] * oy)
            ring.put(xs[i] * ix).put(ys[i] * iy)
        }
        ring.position(0)

        GLES20.glUseProgram(colProgram)
        GLES20.glUniformMatrix4fv(cMvp, 1, false, mvp, 0)
        GLES20.glUniform4f(cColor, r, g, b, 1f)
        GLES20.glVertexAttribPointer(cPos, 2, GLES20.GL_FLOAT, false, 0, ring)
        GLES20.glEnableVertexAttribArray(cPos)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 10)
        GLES20.glDisableVertexAttribArray(cPos)
    }

    private companion object {
        val TEX_VS = """
            uniform mat4 u_MVP;
            uniform mat4 u_TexMatrix;
            attribute vec2 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_Tex;
            void main() {
                gl_Position = u_MVP * vec4(a_Position, 0.0, 1.0);
                v_Tex = (u_TexMatrix * vec4(a_TexCoord, 0.0, 1.0)).xy;
            }
        """.trimIndent()

        val TEX_FS = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES s_Texture;
            varying vec2 v_Tex;
            void main() { gl_FragColor = texture2D(s_Texture, v_Tex); }
        """.trimIndent()

        val COL_VS = """
            uniform mat4 u_MVP;
            attribute vec2 a_Position;
            void main() { gl_Position = u_MVP * vec4(a_Position, 0.0, 1.0); }
        """.trimIndent()

        val COL_FS = """
            precision mediump float;
            uniform vec4 u_Color;
            void main() { gl_FragColor = u_Color; }
        """.trimIndent()
    }
}
