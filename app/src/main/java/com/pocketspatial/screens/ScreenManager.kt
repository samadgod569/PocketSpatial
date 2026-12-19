package com.pocketspatial.screens

import android.content.Context
import android.view.View
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import com.pocketspatial.ar.RayCaster
import com.pocketspatial.browser.BrowserController
import com.pocketspatial.browser.ChromePainter
import com.pocketspatial.browser.ChromeState
import com.pocketspatial.models.AppSettings
import com.pocketspatial.models.ScreenModel
import com.pocketspatial.models.SurfaceSpec
import com.pocketspatial.rendering.BrowserSurface
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList

class ScreenHit(val screen: VirtualScreen, val u: Float, val v: Float)

class ScreenManager(
    private val context: Context,
    private val webHost: FrameLayout,
    val spec: SurfaceSpec,
    private val settings: AppSettings,
    private val listener: Listener
) {
    interface Listener {
        fun onSelectionChanged(screen: VirtualScreen?)
        fun onFullscreenShow(view: View, callback: WebChromeClient.CustomViewCallback)
        fun onFullscreenHide()
    }

    val screens = CopyOnWriteArrayList<VirtualScreen>()
    @Volatile var selectedId: String? = null
        private set
    @Volatile var lowMemory = false

    private val glTasks = ConcurrentLinkedQueue<Runnable>()
    private val chromePainter = ChromePainter(spec)
    private var counter = 0

    val canAdd: Boolean get() = screens.size < MAX_SCREENS && !lowMemory

    fun selected(): VirtualScreen? = selectedId?.let { id -> screens.firstOrNull { it.id == id } }

    fun create(url: String): VirtualScreen? {
        if (!canAdd) return null
        counter++
        val model = ScreenModel("Screen $counter", url)
        val vs = VirtualScreen(model, BrowserSurface(spec.width, spec.height))
        vs.browser = BrowserController(context, webHost, spec, settings.desktopMode, object : BrowserController.Listener {
            override fun onBrowserChanged() { vs.boost(400) }
            override fun onFullscreenShow(view: View, callback: WebChromeClient.CustomViewCallback) =
                listener.onFullscreenShow(view, callback)
            override fun onFullscreenHide() = listener.onFullscreenHide()
        })
        vs.browser.load(url)
        screens.add(vs)
        return vs
    }

    fun select(vs: VirtualScreen?) {
        val newId = vs?.id
        if (newId == selectedId) return
        selectedId = newId
        vs?.boost()
        listener.onSelectionChanged(vs)
    }

    fun remove(vs: VirtualScreen) {
        if (!screens.remove(vs)) return
        if (selectedId == vs.id) {
            selectedId = null
            listener.onSelectionChanged(null)
        }
        // Anchor + GL texture are released on the GL thread; the WebView right now on the main thread.
        runOnGl(Runnable {
            vs.model.releaseAnchor()
            vs.surface.release(deleteTexture = true)
        })
        vs.browser.destroy()
    }

    fun hitTest(ray: RayCaster.Ray): ScreenHit? {
        var best: ScreenHit? = null
        var bestT = Float.MAX_VALUE
        for (s in screens) {
            val m = s.model
            if (!m.visible) continue
            val world = m.worldCache ?: continue
            val h = RayCaster.intersect(ray, world, m.widthMeters, m.heightMeters, requireInside = true, frontOnly = true) ?: continue
            if (h.t < bestT) {
                bestT = h.t
                best = ScreenHit(s, h.u, h.v)
            }
        }
        return best
    }

    // ---- GL-thread side ------------------------------------------------------------------------

    fun runOnGl(task: Runnable) { glTasks.add(task) }

    fun drainGlTasks() {
        while (true) {
            val t = glTasks.poll() ?: break
            t.run()
        }
    }

    fun initPendingGl() {
        for (s in screens) if (!s.surface.isReady) s.surface.initGl()
    }

    fun invalidateGl() {
        for (s in screens) s.surface.dropGlState()
    }

    // ---- Main-thread side ----------------------------------------------------------------------

    /**
     * Repaints screens that need it. Selected / just-touched screens run at up to ~30 fps,
     * others at ~4 fps, off-camera ones at 0.5 fps, and everything slows down under memory pressure.
     */
    fun tick(now: Long) {
        for (s in screens) {
            if (!s.surface.isReady || !s.model.visible) continue
            val selected = s.id == selectedId
            val interval = when {
                now < s.boostUntil -> 33L
                selected -> 66L
                !s.inView -> 2000L
                lowMemory -> 1000L
                else -> 250L
            }
            if (s.dirty || now - s.lastDraw >= interval) {
                s.dirty = false
                s.lastDraw = now
                paint(s, selected)
            }
        }
    }

    private fun paint(s: VirtualScreen, selected: Boolean) {
        val b = s.browser
        val state = ChromeState(b.displayText(), b.canGoBack, b.canGoForward, b.progress, selected)
        s.surface.draw { canvas ->
            chromePainter.paint(canvas, state)
            canvas.save()
            canvas.translate(0f, spec.barHeight.toFloat())
            b.drawContent(canvas)
            canvas.restore()
        }
    }

    fun applyDesktopMode(enabled: Boolean) {
        for (s in screens) s.browser.setDesktop(enabled)
    }

    fun pauseAll() {
        for (s in screens) s.browser.onPause()
        screens.firstOrNull()?.browser?.webView?.pauseTimers()
    }

    fun resumeAll() {
        for (s in screens) { s.browser.onResume(); s.boost() }
        screens.firstOrNull()?.browser?.webView?.resumeTimers()
    }

    fun trimMemory() {
        for (s in screens) if (s.id != selectedId) s.browser.trimMemory()
    }

    fun destroyAll() {
        for (s in screens) {
            s.browser.destroy()
            s.surface.release(deleteTexture = false)
        }
        screens.clear()
    }

    companion object {
        const val MAX_SCREENS = 6
    }
}
