package com.pocketspatial.ar

/** Immutable copy of the camera matrices from the last tracked frame, for touch ray-casting on the main thread. */
class CameraSnapshot(val view: FloatArray, val proj: FloatArray, val width: Int, val height: Int)
