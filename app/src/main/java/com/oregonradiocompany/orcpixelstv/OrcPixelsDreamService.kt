package com.oregonradiocompany.orcpixelstv

import android.opengl.GLSurfaceView
import android.service.dreams.DreamService
import com.oregonradiocompany.orcpixelstv.gl.LedMatrixRenderer
import com.oregonradiocompany.orcpixelstv.runtime.DisplayRuntime

class OrcPixelsDreamService : DreamService() {

    private var glView: GLSurfaceView? = null
    private var dreamRenderer: LedMatrixRenderer? = null
    private var runtime: DisplayRuntime? = null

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
        setContentView(view)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        glView?.onResume()
    }

    override fun onDreamingStopped() {
        glView?.onPause()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        glView = null
        dreamRenderer?.let { runtime?.releaseDreamRenderer(it) }
        dreamRenderer = null
        super.onDetachedFromWindow()
    }
}
