package com.pocketspatial.ui

import android.Manifest
import android.content.ComponentCallbacks2
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pocketspatial.R
import com.pocketspatial.ar.ArSessionManager
import com.pocketspatial.browser.BrowserController
import com.pocketspatial.models.AppSettings
import com.pocketspatial.models.ScreenModel
import com.pocketspatial.models.SurfaceSpec
import com.pocketspatial.permissions.CameraPermission
import com.pocketspatial.rendering.ArRenderer
import com.pocketspatial.screens.ScreenManager
import com.pocketspatial.screens.VirtualScreen

class MainActivity : AppCompatActivity(), ScreenManager.Listener, ArRenderer.Listener, ArTouchController.Host {

    private lateinit var settings: AppSettings
    private lateinit var arSession: ArSessionManager
    private lateinit var manager: ScreenManager
    private lateinit var renderer: ArRenderer
    private lateinit var touch: ArTouchController

    private lateinit var glView: GLSurfaceView
    private lateinit var webHost: FrameLayout
    private lateinit var fullscreenHost: FrameLayout
    private lateinit var banner: View
    private lateinit var bannerText: TextView
    private lateinit var trackingText: TextView
    private lateinit var controlsScroll: View
    private lateinit var blockingPanel: View
    private lateinit var blockingText: TextView
    private lateinit var blockingButton: Button

    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var placingModel: ScreenModel? = null
    private var placingIsNew = false
    private var permissionAsked = false
    private var arStarted = false

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            manager.tick(SystemClock.uptimeMillis())
            handler.postDelayed(this, 16)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* onResume re-checks */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        settings = AppSettings(this)
        applyKeepAwake()

        glView = findViewById(R.id.glView)
        webHost = findViewById(R.id.webHost)
        fullscreenHost = findViewById(R.id.fullscreenHost)
        banner = findViewById(R.id.banner)
        bannerText = findViewById(R.id.bannerText)
        trackingText = findViewById(R.id.trackingText)
        controlsScroll = findViewById(R.id.controlsScroll)
        blockingPanel = findViewById(R.id.blockingPanel)
        blockingText = findViewById(R.id.blockingText)
        blockingButton = findViewById(R.id.blockingButton)

        val spec = SurfaceSpec.forDisplay(resources.displayMetrics.widthPixels)
        arSession = ArSessionManager(this)
        arSession.onError = { message -> showBlocking(message, null, null) }
        manager = ScreenManager(this, webHost, spec, settings, this)
        renderer = ArRenderer(this, arSession, manager, settings, this)
        touch = ArTouchController(this, manager, renderer, this)

        glView.preserveEGLContextOnPause = true
        glView.setEGLContextClientVersion(2)
        glView.setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        glView.setWillNotDraw(false)
        glView.setOnTouchListener(touch)

        bindToolbar()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreenCallback != null -> fullscreenCallback?.onCustomViewHidden()
                    placingModel != null -> cancelPlacement()
                    manager.selected() != null -> manager.select(null)
                    else -> finish()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()

        if (!CameraPermission.has(this)) {
            if (!permissionAsked) {
                permissionAsked = true
                permissionLauncher.launch(Manifest.permission.CAMERA)
            } else {
                showBlocking(getString(R.string.camera_needed), getString(R.string.grant_camera)) {
                    if (CameraPermission.shouldShowRationale(this)) permissionLauncher.launch(Manifest.permission.CAMERA)
                    else CameraPermission.openSettings(this)
                }
            }
            return
        }

        when (val result = arSession.resume()) {
            is ArSessionManager.ResumeResult.Ready -> {
                hideBlocking()
                glView.onResume()
                manager.resumeAll()
                arStarted = true
                handler.post(ticker)
            }
            is ArSessionManager.ResumeResult.Failed -> showBlocking(result.message, null, null)
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        if (arStarted) {
            // GL thread must stop before the session is paused.
            glView.onPause()
            arSession.pause()
            manager.pauseAll()
            arStarted = false
        }
    }

    override fun onDestroy() {
        manager.destroyAll()
        arSession.close()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            manager.lowMemory = true
            manager.trimMemory()
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
                Toast.makeText(this, "Low memory: close some screens.", Toast.LENGTH_LONG).show()
            }
        } else if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            manager.lowMemory = false
        }
    }

    // ---- Toolbar -------------------------------------------------------------------------------

    private fun bindToolbar() {
        findViewById<Button>(R.id.btnAdd).setOnClickListener {
            if (placingModel != null) return@setOnClickListener
            val vs = manager.create(BrowserController.HOME_URL)
            if (vs == null) {
                Toast.makeText(this, "Screen limit reached (${ScreenManager.MAX_SCREENS}) or memory is low.", Toast.LENGTH_SHORT).show()
            } else {
                manager.select(null)
                startPlacement(vs.model, isNew = true)
            }
        }
        findViewById<Button>(R.id.btnScreens).setOnClickListener { showScreenList() }
        findViewById<Button>(R.id.btnReset).setOnClickListener { confirmReset() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { showSettings() }
        findViewById<Button>(R.id.bannerCancel).setOnClickListener { cancelPlacement() }

        findViewById<Button>(R.id.btnMove).setOnClickListener {
            manager.selected()?.let { startPlacement(it.model, isNew = false) }
        }
        findViewById<Button>(R.id.btnSmaller).setOnClickListener { resizeSelected(0.9f) }
        findViewById<Button>(R.id.btnBigger).setOnClickListener { resizeSelected(1.1f) }
        findViewById<Button>(R.id.btnRotL).setOnClickListener { rotateSelected(-15f) }
        findViewById<Button>(R.id.btnRotR).setOnClickListener { rotateSelected(15f) }
        findViewById<Button>(R.id.btnUrl).setOnClickListener { manager.selected()?.let { showUrlDialog(it) } }
        findViewById<Button>(R.id.btnDelete).setOnClickListener { manager.selected()?.let { manager.remove(it) } }
    }

    private fun resizeSelected(factor: Float) {
        val s = manager.selected() ?: return
        s.model.scale = (s.model.scale * factor).coerceIn(ScreenModel.MIN_SCALE, ScreenModel.MAX_SCALE)
    }

    private fun rotateSelected(deg: Float) {
        val s = manager.selected() ?: return
        s.model.yawDegrees = (s.model.yawDegrees + deg) % 360f
    }

    private fun refreshControls() {
        controlsScroll.visibility = if (manager.selected() != null && placingModel == null) View.VISIBLE else View.GONE
    }

    // ---- Placement -----------------------------------------------------------------------------

    private fun startPlacement(model: ScreenModel, isNew: Boolean) {
        placingModel = model
        placingIsNew = isNew
        renderer.placementTarget = model
        bannerText.text = if (isNew) "Look where you want the screen, then tap there to place it."
        else "Tap where you want \"${model.name}\" to appear."
        banner.visibility = View.VISIBLE
        refreshControls()
    }

    private fun endPlacement() {
        placingModel = null
        renderer.placementTarget = null
        banner.visibility = View.GONE
        refreshControls()
    }

    private fun cancelPlacement() {
        val m = placingModel ?: return
        val toRemove = if (placingIsNew && !m.isPlaced) manager.screens.firstOrNull { it.model === m } else null
        endPlacement()
        toRemove?.let { manager.remove(it) }
    }

    private fun nextUnplaced(): VirtualScreen? = manager.screens.firstOrNull { !it.model.isPlaced }

    // ---- Dialogs -------------------------------------------------------------------------------

    private fun showScreenList() {
        val list = manager.screens.toList()
        if (list.isEmpty()) {
            MaterialAlertDialogBuilder(this).setMessage("No screens yet. Tap Add Screen.").setPositiveButton("OK", null).show()
            return
        }
        val labels = list.mapIndexed { i, s ->
            "${i + 1}. ${s.model.name}: ${s.browser.displayText()}" + if (s.model.isPlaced) "" else "  (not placed)"
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Screens")
            .setItems(labels) { _, which -> showScreenActions(list[which]) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showScreenActions(vs: VirtualScreen) {
        val actions = arrayOf("Select", if (vs.model.isPlaced) "Move to another spot" else "Place it", "Change URL", "Delete")
        MaterialAlertDialogBuilder(this)
            .setTitle(vs.model.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> manager.select(vs)
                    1 -> { manager.select(vs); startPlacement(vs.model, isNew = false) }
                    2 -> showUrlDialog(vs)
                    3 -> manager.remove(vs)
                }
            }
            .show()
    }

    private fun showUrlDialog(vs: VirtualScreen) {
        val input = EditText(this).apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setText(vs.browser.editableUrl())
            selectAll()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Address or search")
            .setView(container)
            .setPositiveButton("Go") { _, _ -> vs.browser.load(input.text.toString()) }
            .setNegativeButton("Cancel", null)
            .create()
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                vs.browser.load(input.text.toString())
                dialog.dismiss()
                true
            } else false
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun showSettings() {
        val items = arrayOf("Desktop-style sites", "Keep screen awake")
        val checked = booleanArrayOf(settings.desktopMode, settings.keepAwake)
        MaterialAlertDialogBuilder(this)
            .setTitle("Settings")
            .setMultiChoiceItems(items, checked) { _, which, isChecked ->
                when (which) {
                    0 -> { settings.desktopMode = isChecked; manager.applyDesktopMode(isChecked) }
                    1 -> { settings.keepAwake = isChecked; applyKeepAwake() }
                }
            }
            .setPositiveButton("Done", null)
            .setNeutralButton("Placement distance…") { _, _ -> showDistanceDialog() }
            .show()
    }

    private fun showDistanceDialog() {
        val labels = arrayOf("Near (1.0 m)", "Medium (1.6 m)", "Far (2.5 m)")
        val values = floatArrayOf(1.0f, 1.6f, 2.5f)
        val current = values.indexOfFirst { kotlin.math.abs(it - settings.placementDistance) < 0.05f }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("New screens appear…")
            .setSingleChoiceItems(labels, current) { d, which ->
                settings.placementDistance = values[which]
                d.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmReset() {
        val go = {
            endPlacement()
            renderer.requestReset()
            Toast.makeText(this, "Restarting tracking…", Toast.LENGTH_SHORT).show()
        }
        if (manager.screens.none { it.model.isPlaced }) {
            go()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Reset tracking?")
            .setMessage("Tracking will start over and re-centre, so your screens lose their positions. They keep their pages and you can place them again.")
            .setPositiveButton("Reset") { _, _ -> go() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showBlocking(message: String, buttonText: String?, action: (() -> Unit)?) {
        blockingText.text = message
        if (buttonText != null && action != null) {
            blockingButton.text = buttonText
            blockingButton.setOnClickListener { action() }
            blockingButton.visibility = View.VISIBLE
        } else {
            blockingButton.visibility = View.GONE
        }
        blockingPanel.visibility = View.VISIBLE
    }

    private fun hideBlocking() { blockingPanel.visibility = View.GONE }

    private fun hideSystemBars() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun applyKeepAwake() {
        if (settings.keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ---- ScreenManager.Listener ----------------------------------------------------------------

    override fun onSelectionChanged(screen: VirtualScreen?) = refreshControls()

    override fun onFullscreenShow(view: View, callback: WebChromeClient.CustomViewCallback) {
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = callback
        fullscreenHost.removeAllViews()
        fullscreenHost.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fullscreenHost.visibility = View.VISIBLE
    }

    override fun onFullscreenHide() {
        fullscreenHost.removeAllViews()
        fullscreenHost.visibility = View.GONE
        fullscreenCallback = null
    }

    // ---- ArRenderer.Listener -------------------------------------------------------------------

    override fun onTrackingMessage(message: String?) {
        if (message == null) {
            trackingText.visibility = View.GONE
        } else {
            trackingText.text = message
            trackingText.visibility = View.VISIBLE
        }
    }

    override fun onPlaced(model: ScreenModel) {
        val vs = manager.screens.firstOrNull { it.model === model }
        endPlacement()
        vs?.let { manager.select(it) }
        nextUnplaced()?.let { startPlacement(it.model, isNew = false) }
    }

    override fun onPlacementFailed(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onResetComplete() {
        manager.select(null)
        nextUnplaced()?.let { startPlacement(it.model, isNew = false) }
    }

    override fun onFatalError(message: String) {
        showBlocking(message, null, null)
    }

    // ---- ArTouchController.Host ----------------------------------------------------------------

    override fun isPlacing(): Boolean = placingModel != null

    override fun onPlacementTap(x: Float, y: Float) = renderer.queueTap(x, y)

    override fun onScreenTouched(screen: VirtualScreen?) = manager.select(screen)

    override fun onCloseRequested(screen: VirtualScreen) = manager.remove(screen)

    override fun onEditUrlRequested(screen: VirtualScreen) = showUrlDialog(screen)
}
