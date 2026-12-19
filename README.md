# PocketSpatial

Android AR workspace: place multiple real, independent WebView browsers on walls, anchored with ARCore.

## Build
- **GitHub Actions:** push to `main`; the *Build APK* workflow uploads `PocketSpatial-debug-apk` (Actions → run → Artifacts).
- **Local:** Android Studio (Koala+) → open folder → Run. Or `gradle assembleDebug` (Gradle 8.7, JDK 17).
- Needs an ARCore-supported phone, Android 7.0+ (API 24).

## Rendering architecture
1. Each screen has its own `WebView`, attached in a hidden host layout *behind* the `GLSurfaceView`, sized to the texture's content area.
2. A `BrowserSurface` owns a `SurfaceTexture` + `Surface`. A main-thread ticker paints the Canvas-drawn browser bar and `webView.draw(canvas)` into that Surface (selected/touched screens ~30 fps, others ~4 fps, off-camera 0.5 fps).
3. The GL thread calls `updateTexImage()` and draws a quad textured with the `GL_TEXTURE_EXTERNAL_OES` texture at `anchorPose × baseLocal × yaw × scale`.
4. Taps become world rays (inverse view-projection), hit the screen planes, and map to texture pixels: bar region → back/forward/refresh/address/close, otherwise a `MotionEvent` to that screen's WebView. The screen hit on ACTION_DOWN owns the gesture.

## Layout
`ar/` session, placement, ray-casting · `rendering/` GL + `ArRenderer` · `screens/` manager · `browser/` WebView + bar · `ui/` activity + touch · `permissions/` · `models/`

## Known limits
- Max 6 screens. One-finger touch only (no pinch inside pages). Text entry inside pages is best-effort; use the address dialog for URLs.
- "Move" = tap a new surface. Resize/rotate are buttons.
- Edit `app/src/main/assets/home.html` to change shortcuts (the CraftersGPT URL is a guess).
