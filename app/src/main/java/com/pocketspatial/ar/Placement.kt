package com.pocketspatial.ar

import kotlin.math.sqrt

/** Computes where (and how oriented) a screen should sit for a tap, at a fixed distance along the tap ray. */
object Placement {

    /**
     * Returns a column-major world matrix with columns right, up, normal(facing viewer), position.
     * The screen stays upright and turns to face the viewer.
     */
    fun worldMatrix(ray: RayCaster.Ray, distance: Float): FloatArray {
        val d = ray.dir
        val pos = floatArrayOf(
            ray.origin[0] + d[0] * distance,
            ray.origin[1] + d[1] * distance,
            ray.origin[2] + d[2] * distance
        )
        val up = floatArrayOf(0f, 1f, 0f)
        // Normal points back toward the viewer, flattened so the screen stays vertical.
        val flat = floatArrayOf(-d[0], 0f, -d[2])
        val n = if (length(flat) > 1e-3f) normalize(flat) else floatArrayOf(0f, 0f, 1f)
        val right = normalize(cross(up, n))
        return floatArrayOf(
            right[0], right[1], right[2], 0f,
            up[0], up[1], up[2], 0f,
            n[0], n[1], n[2], 0f,
            pos[0], pos[1], pos[2], 1f
        )
    }

    private fun length(a: FloatArray) = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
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
