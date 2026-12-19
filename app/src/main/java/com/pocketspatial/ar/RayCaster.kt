package com.pocketspatial.ar

import android.opengl.Matrix
import kotlin.math.abs
import kotlin.math.sqrt

object RayCaster {
    class Ray(val origin: FloatArray, val dir: FloatArray)

    /** u,v in screen space: (0,0) top-left, (1,1) bottom-right. t = distance along ray. */
    class Hit(val u: Float, val v: Float, val t: Float)

    fun fromScreen(x: Float, y: Float, snap: CameraSnapshot): Ray? {
        if (snap.width <= 0 || snap.height <= 0) return null
        val vp = FloatArray(16)
        Matrix.multiplyMM(vp, 0, snap.proj, 0, snap.view, 0)
        val inv = FloatArray(16)
        if (!Matrix.invertM(inv, 0, vp, 0)) return null
        val nx = 2f * x / snap.width - 1f
        val ny = 1f - 2f * y / snap.height
        val near = unproject(inv, nx, ny, -1f)
        val far = unproject(inv, nx, ny, 1f)
        val d = floatArrayOf(far[0] - near[0], far[1] - near[1], far[2] - near[2])
        val len = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        if (len < 1e-6f) return null
        return Ray(near, floatArrayOf(d[0] / len, d[1] / len, d[2] / len))
    }

    private fun unproject(inv: FloatArray, x: Float, y: Float, z: Float): FloatArray {
        val out = FloatArray(4)
        Matrix.multiplyMV(out, 0, inv, 0, floatArrayOf(x, y, z, 1f), 0)
        return floatArrayOf(out[0] / out[3], out[1] / out[3], out[2] / out[3])
    }

    /**
     * Intersects [ray] with a screen whose rigid world matrix is [world]
     * (columns: right, up, normal, position) and size [w] x [h] metres.
     */
    fun intersect(ray: Ray, world: FloatArray, w: Float, h: Float, requireInside: Boolean, frontOnly: Boolean): Hit? {
        val right = floatArrayOf(world[0], world[1], world[2])
        val up = floatArrayOf(world[4], world[5], world[6])
        val n = floatArrayOf(world[8], world[9], world[10])
        val p = floatArrayOf(world[12], world[13], world[14])
        val denom = dot(ray.dir, n)
        if (abs(denom) < 1e-6f) return null
        if (frontOnly && denom >= 0f) return null
        val po = floatArrayOf(p[0] - ray.origin[0], p[1] - ray.origin[1], p[2] - ray.origin[2])
        val t = dot(po, n) / denom
        if (t <= 0f) return null
        val hit = floatArrayOf(
            ray.origin[0] + ray.dir[0] * t - p[0],
            ray.origin[1] + ray.dir[1] * t - p[1],
            ray.origin[2] + ray.dir[2] * t - p[2]
        )
        val u = dot(hit, right) / w + 0.5f
        val v = 0.5f - dot(hit, up) / h
        if (requireInside && (u < 0f || u > 1f || v < 0f || v > 1f)) return null
        return Hit(u, v, t)
    }

    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}
