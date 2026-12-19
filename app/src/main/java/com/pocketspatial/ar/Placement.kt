package com.pocketspatial.ar

import com.google.ar.core.Plane
import com.google.ar.core.Pose
import kotlin.math.sqrt

/** Computes where (and how oriented) a screen should sit for a tap on a plane. */
object Placement {

    /** Returns a column-major world matrix with columns right, up, normal(facing viewer), position. */
    fun worldMatrix(hitPose: Pose, type: Plane.Type, cameraPos: FloatArray, screenHeight: Float): FloatArray {
        val p = hitPose.translation
        val toCam = floatArrayOf(cameraPos[0] - p[0], cameraPos[1] - p[1], cameraPos[2] - p[2])
        val up = floatArrayOf(0f, 1f, 0f)
        val right: FloatArray
        val upv: FloatArray
        val n: FloatArray
        val pos: FloatArray

        if (type == Plane.Type.VERTICAL) {
            var pn = hitPose.getTransformedAxis(1, 1f)
            if (dot(pn, toCam) < 0f) pn = floatArrayOf(-pn[0], -pn[1], -pn[2])
            // Keep the screen upright: flatten the normal onto the horizontal plane.
            val flat = floatArrayOf(pn[0], 0f, pn[2])
            n = if (length(flat) > 1e-3f) normalize(flat) else pn
            right = normalize(cross(up, n))
            upv = cross(n, right)
            pos = floatArrayOf(p[0] + n[0] * 0.005f, p[1] + n[1] * 0.005f, p[2] + n[2] * 0.005f)
        } else {
            // Floor / table: stand the screen upright, facing the user.
            val flat = floatArrayOf(toCam[0], 0f, toCam[2])
            n = if (length(flat) > 1e-3f) normalize(flat) else floatArrayOf(0f, 0f, 1f)
            right = normalize(cross(up, n))
            upv = up
            pos = floatArrayOf(p[0], p[1] + screenHeight / 2f + 0.01f, p[2])
        }

        return floatArrayOf(
            right[0], right[1], right[2], 0f,
            upv[0], upv[1], upv[2], 0f,
            n[0], n[1], n[2], 0f,
            pos[0], pos[1], pos[2], 1f
        )
    }

    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun length(a: FloatArray) = sqrt(dot(a, a))
    private fun normalize(a: FloatArray): FloatArray {
        val l = length(a)
        return floatArrayOf(a[0] / l, a[1] / l, a[2] / l)
    }
    private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0]
    )
}
