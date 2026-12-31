package com.oregonradiocompany.orcpixelstv

import android.opengl.GLSurfaceView
import android.service.dreams.DreamService
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import com.oregonradiocompany.orcpixelstv.gl.LedMatrixRenderer
import com.oregonradiocompany.orcpixelstv.runtime.DisplayRuntime
import com.oregonradiocompany.orcpixelstv.video.videoSurfaceView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class OrcPixelsDreamService : DreamService() {

    private var glView: GLSurfaceView? = null
    private var videoView: SurfaceView? = null
    private var dreamRenderer: LedMatrixRenderer? = null
    private var runtime: DisplayRuntime? = null
    private var scope: CoroutineScope? = null
    private var dreaming = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true

        val runtime = DisplayRuntime.get(this)
        this.runtime = runtime
        runtime.ensureStarted()
        // Own renderer: never share GL state with the activity's surface (black screensaver otherwise).
        val dreamRenderer = runtime.createDreamRenderer()
        this.dreamRenderer = dreamRenderer

        val view = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 0, 0)
            preserveEGLContextOnPause = true
            setRenderer(dreamRenderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        glView = view
        // Full screen video from the PC: shown instead of the LED matrix while a video session runs.
        val vv = videoSurfaceView(this, runtime.video).apply { visibility = View.GONE }
        videoView = vv
        val root = FrameLayout(this)
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(vv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)

        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = sc
        sc.launch {
            runtime.state.map { it.videoActive }.distinctUntilChanged().collect { on -> showVideo(on) }
        }
    }

    private fun showVideo(on: Boolean) {
        videoView?.visibility = if (on) View.VISIBLE else View.GONE
        glView?.let {
            it.visibility = if (on) View.GONE else View.VISIBLE
            if (dreaming) {
                if (on) it.onPause() else it.onResume()
            }
        }
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        dreaming = true
        if (runtime?.state?.value?.videoActive != true) glView?.onResume()
    }

    override fun onDreamingStopped() {
        dreaming = false
        glView?.onPause()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        scope?.cancel()
        scope = null
        glView = null
        videoView = null
        dreamRenderer?.let { runtime?.releaseDreamRenderer(it) }
        dreamRenderer = null
        super.onDetachedFromWindow()
    }
}
