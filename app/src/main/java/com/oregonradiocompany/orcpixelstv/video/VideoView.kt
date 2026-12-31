package com.oregonradiocompany.orcpixelstv.video

import android.content.Context
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/** Full screen SurfaceView whose surface feeds [VideoSink] (MediaCodec renders straight into it). */
fun videoSurfaceView(ctx: Context, sink: VideoSink): SurfaceView = SurfaceView(ctx).apply {
    holder.addCallback(object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = sink.attachSurface(holder.surface)
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
            sink.attachSurface(holder.surface)
        override fun surfaceDestroyed(holder: SurfaceHolder) = sink.detachSurface(holder.surface)
    })
}

@Composable
fun VideoView(
    sink: VideoSink,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        modifier = modifier,
        factory = { ctx -> videoSurfaceView(ctx, sink) },
    )
}
