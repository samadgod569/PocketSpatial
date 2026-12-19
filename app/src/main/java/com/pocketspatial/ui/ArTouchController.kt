package com.pocketspatial.ui

import android.content.Context
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.pocketspatial.ar.RayCaster
import com.pocketspatial.browser.ChromeLayout
import com.pocketspatial.rendering.ArRenderer
import com.pocketspatial.screens.ScreenManager
import com.pocketspatial.screens.VirtualScreen
import kotlin.math.hypot

/**
 * Turns touches on the GL view into touches on virtual screens:
 * touch -> world ray -> nearest screen plane hit -> texture pixel -> browser bar action or WebView MotionEvent.
 * The screen hit on ACTION_DOWN owns the whole gesture, so other screens never receive stray events.
 */
class ArTouchController(
    context: Context,
    private val manager: ScreenManager,
    private val renderer: ArRenderer,
    private val host: Host
) : View.OnTouchListener {

    interface Host {
        fun isPlacing(): Boolean
        fun onPlacementTap(x: Float, y: Float)
        fun onScreenTouched(screen: VirtualScreen?)
        fun onCloseRequested(screen: VirtualScreen)
        fun onEditUrlRequested(screen: VirtualScreen)
    }

    private val spec = manager.spec
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private var captured: VirtualScreen? = null
    private var inChrome = false
    private var chromeCell: ChromeLayout.Cell? = null
    private var webDownTime = 0L
    private var lastWebX = 0f
    private var lastWebY = 0f

    private var downX = 0f
    private var downY = 0f
    private var tapCandidate = false

    override fun onTouch(v: View, ev: MotionEvent): Boolean {
        if (host.isPlacing()) {
            placementTouch(ev)
            return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> onDown(ev)
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onContinue(ev)
        }
        return true
    }

    private fun placementTouch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; tapCandidate = true }
            MotionEvent.ACTION_MOVE -> if (hypot(ev.x - downX, ev.y - downY) > slop) tapCandidate = false
            MotionEvent.ACTION_UP -> {
                if (tapCandidate && ev.eventTime - ev.downTime < 400) host.onPlacementTap(ev.x, ev.y)
                tapCandidate = false
            }
            MotionEvent.ACTION_CANCEL -> tapCandidate = false
        }
    }

    private fun onDown(ev: MotionEvent) {
        captured = null
        inChrome = false
        val snap = renderer.cameraSnapshot
        val ray = snap?.let { RayCaster.fromScreen(ev.x, ev.y, it) }
        val hit = ray?.let { manager.hitTest(it) }
        if (hit == null) {
            host.onScreenTouched(null)
            return
        }
        val s = hit.screen
        host.onScreenTouched(s)
        if (!s.model.interactive) return

        captured = s
        webDownTime = ev.downTime
        val px = hit.u * spec.width
        val py = hit.v * spec.height
        if (py < spec.barHeight) {
            inChrome = true
            chromeCell = ChromeLayout.hit(spec, px, py)
        } else {
            val wx = px.coerceIn(0f, spec.width - 1f)
            val wy = (py - spec.barHeight).coerceIn(0f, spec.webHeight - 1f)
            lastWebX = wx; lastWebY = wy
            s.browser.webView.requestFocus()
            forward(s, MotionEvent.ACTION_DOWN, wx, wy, ev.eventTime)
        }
    }

    private fun onContinue(ev: MotionEvent) {
        val s = captured ?: return
        val action = ev.actionMasked
        val finished = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL

        val snap = renderer.cameraSnapshot
        val world = s.model.worldCache
        val ray = if (snap != null) RayCaster.fromScreen(ev.x, ev.y, snap) else null
        val hit = if (ray != null && world != null) {
            RayCaster.intersect(ray, world, s.model.widthMeters, s.model.heightMeters, requireInside = false, frontOnly = false)
        } else null

        if (inChrome) {
            if (action == MotionEvent.ACTION_UP && hit != null) {
                val cell = ChromeLayout.hit(spec, hit.u * spec.width, hit.v * spec.height)
                if (cell != null && cell == chromeCell) runChrome(s, cell)
            }
        } else {
            if (hit != null) {
                lastWebX = (hit.u * spec.width).coerceIn(0f, spec.width - 1f)
                lastWebY = (hit.v * spec.height - spec.barHeight).coerceIn(0f, spec.webHeight - 1f)
                forward(s, action, lastWebX, lastWebY, ev.eventTime)
            } else {
                // Tracking lost mid-gesture: end it cleanly.
                forward(s, MotionEvent.ACTION_CANCEL, lastWebX, lastWebY, ev.eventTime)
                captured = null
                return
            }
        }
        if (finished) captured = null
    }

    private fun runChrome(s: VirtualScreen, cell: ChromeLayout.Cell) {
        when (cell) {
            ChromeLayout.Cell.BACK -> s.browser.goBack()
            ChromeLayout.Cell.FORWARD -> s.browser.goForward()
            ChromeLayout.Cell.REFRESH -> s.browser.reload()
            ChromeLayout.Cell.ADDRESS -> host.onEditUrlRequested(s)
            ChromeLayout.Cell.CLOSE -> host.onCloseRequested(s)
        }
        s.boost()
    }

    private fun forward(s: VirtualScreen, action: Int, x: Float, y: Float, time: Long) {
        val me = MotionEvent.obtain(webDownTime, time, action, x, y, 0)
        me.source = InputDevice.SOURCE_TOUCHSCREEN
        s.browser.dispatchTouch(me)
        me.recycle()
        s.boost(1200)
    }
}
