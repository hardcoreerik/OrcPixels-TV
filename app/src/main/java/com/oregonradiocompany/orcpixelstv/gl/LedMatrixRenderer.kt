package com.oregonradiocompany.orcpixelstv.gl

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import com.oregonradiocompany.orcpixelstv.model.LedStyle
import com.oregonradiocompany.orcpixelstv.model.DotGeometry
import com.oregonradiocompany.orcpixelstv.model.PixelFrame
import com.oregonradiocompany.orcpixelstv.model.RenderStats
import com.oregonradiocompany.orcpixelstv.model.RenderStyle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class LedMatrixRenderer(
    private val stats: RenderStats = RenderStats(),
) : GLSurfaceView.Renderer {

    private val pendingFrame = AtomicReference<PixelFrame?>(null)
    private val lastFrame = AtomicReference<PixelFrame?>(null)

    @Volatile
    var ledStyle: LedStyle = LedStyle.PLAIN_TV

    @Volatile
    var brightness: Float = 0.75f

    @Volatile
    var oledShiftEnabled: Boolean = true

    @Volatile
    var powerOn: Boolean = true

    /** LED dots styles only: dark gap as a fraction of one cell (0..0.5). */
    @Volatile
    var dotGap: Float = RenderStyle.GAP_DEFAULT

    /** LED dots styles only: brightness of an unlit LED (0..0.25). */
    @Volatile
    var dotUnlit: Float = RenderStyle.UNLIT_DEFAULT

    private var programId = 0
    private var texId = 0
    private var texW = 0
    private var texH = 0
    private var viewportW = 1920
    private var viewportH = 1080
    private var texBuffer: ByteBuffer? = null

    // LED dots are drawn as GL_POINTS. The old full-screen shader rebuilt each pixel
    // index from the mediump varying vUv (floor(vUv * uActiveSize)). Mali-470 fragment
    // mediump is fp16, so that reconstruction is off by a pixel on the right and bottom
    // of a 1920x1080 panel and the dot width jumps: dark vertical and horizontal seams.
    // Point centers and sizes are computed on the CPU and the vertex shader is highp.
    private var pointProgram = 0
    private var pointPos: FloatBuffer? = null
    private var pointSize: FloatBuffer? = null
    private var pointColor: FloatBuffer? = null
    private var pointDot: FloatBuffer? = null
    private var pointGridW = 0
    private var pointGridH = 0
    private var pointActiveW = 0
    private var pointActiveH = 0
    private var pointGap = -1f
    private var pointCount = 0
    private var aPointPos = -1
    private var aPointSize = -1
    private var aPointColor = -1
    private var aPointDot = -1
    private var uPointBrightness = -1
    private var uPointUnlit = -1
    private var uPointRound = -1

    private var plainProgram = 0
    private var uPlainTex = -1
    private var uPlainBrightness = -1
    private var maskProgram = 0
    private var maskTexId = 0
    private var maskGridW = 0
    private var maskGridH = 0
    private var maskActiveW = 0
    private var maskActiveH = 0
    private var maskGap = -1f
    private var maskRound = false
    private var uMaskFrame = -1
    private var uMaskLookup = -1
    private var uMaskGrid = -1
    private var uMaskActive = -1
    private var uMaskOrigin = -1
    private var uMaskBrightness = -1
    private var uMaskUnlit = -1
    private var uTexLoc = -1
    private var uGridSizeLoc = -1
    private var uViewportLoc = -1
    private var uActiveSizeLoc = -1
    private var uStyleLoc = -1
    private var uBrightnessLoc = -1
    private var uShiftPxLoc = -1
    private var uQuadScaleLoc = -1
    private var uGapLoc = -1
    private var uUnlitLoc = -1

    private val quadVerts: FloatBuffer = ByteBuffer
        .allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(
                floatArrayOf(
                    -1f, -1f, 0f, 1f,
                    1f, -1f, 1f, 1f,
                    -1f, 1f, 0f, 0f,
                    1f, 1f, 1f, 0f,
                )
            )
            position(0)
        }

    /** Latest wins: a frame that was not drawn before the next one arrived is dropped (counted). */
    fun submitFrame(frame: PixelFrame) {
        lastFrame.set(frame)
        if (pendingFrame.getAndSet(frame) != null) stats.glDropped.incrementAndGet()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        texW = 0
        texH = 0
        if (pendingFrame.get() == null) {
            lastFrame.get()?.let { pendingFrame.compareAndSet(null, it) }
        }
        programId = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        pointProgram = buildProgram(POINT_VERTEX_SHADER, POINT_FRAGMENT_SHADER)
        aPointPos = GLES20.glGetAttribLocation(pointProgram, "aPos")
        aPointSize = GLES20.glGetAttribLocation(pointProgram, "aPointSize")
        aPointColor = GLES20.glGetAttribLocation(pointProgram, "aColor")
        aPointDot = GLES20.glGetAttribLocation(pointProgram, "aDot")
        uPointBrightness = GLES20.glGetUniformLocation(pointProgram, "uBrightness")
        uPointUnlit = GLES20.glGetUniformLocation(pointProgram, "uUnlit")
        uPointRound = GLES20.glGetUniformLocation(pointProgram, "uRound")
        pointGridW = 0
        pointGridH = 0
        plainProgram = buildProgram(PLAIN_VERTEX_SHADER, PLAIN_FRAGMENT_SHADER)
        uPlainTex = GLES20.glGetUniformLocation(plainProgram, "uTex")
        uPlainBrightness = GLES20.glGetUniformLocation(plainProgram, "uBrightness")
        maskProgram = buildProgram(MASK_VERTEX_SHADER, MASK_FRAGMENT_SHADER)
        uMaskFrame = GLES20.glGetUniformLocation(maskProgram, "uTex")
        uMaskLookup = GLES20.glGetUniformLocation(maskProgram, "uLookup")
        uMaskGrid = GLES20.glGetUniformLocation(maskProgram, "uGridSize")
        uMaskActive = GLES20.glGetUniformLocation(maskProgram, "uActiveSize")
        uMaskOrigin = GLES20.glGetUniformLocation(maskProgram, "uOrigin")
        uMaskBrightness = GLES20.glGetUniformLocation(maskProgram, "uBrightness")
        uMaskUnlit = GLES20.glGetUniformLocation(maskProgram, "uUnlit")
        maskGridW = 0
        maskGridH = 0
        if (maskTexId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(maskTexId), 0)
            maskTexId = 0
        }
        uTexLoc = GLES20.glGetUniformLocation(programId, "uTex")
        uGridSizeLoc = GLES20.glGetUniformLocation(programId, "uGridSize")
        uViewportLoc = GLES20.glGetUniformLocation(programId, "uViewport")
        // Fragment active-area size. Must NOT be named uViewport: the vertex shader declares
        // uViewport at its default highp, and on Mali-400/450/470 (no fragment highp) the
        // fragment shader is mediump, so a shared name fails to link and the picture stays black.
        uActiveSizeLoc = GLES20.glGetUniformLocation(programId, "uActiveSize")
        uStyleLoc = GLES20.glGetUniformLocation(programId, "uStyle")
        uBrightnessLoc = GLES20.glGetUniformLocation(programId, "uBrightness")
        uShiftPxLoc = GLES20.glGetUniformLocation(programId, "uShiftPx")
        uQuadScaleLoc = GLES20.glGetUniformLocation(programId, "uQuadScale")
        uGapLoc = GLES20.glGetUniformLocation(programId, "uGap")
        uUnlitLoc = GLES20.glGetUniformLocation(programId, "uUnlit")
        val maxTex = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
        if (maxTex[0] > 0) maxTextureSize = maxTex[0]

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        texId = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportW = width.coerceAtLeast(1)
        viewportH = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, viewportW, viewportH)
    }

    override fun onDrawFrame(gl: GL10?) {
        stats.glDraws.incrementAndGet()
        GLES20.glViewport(0, 0, viewportW, viewportH)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val frame = pendingFrame.getAndSet(null)
        if (frame != null) {
            uploadFrame(frame)
        }
        if (texW <= 0 || texH <= 0 || !powerOn) return

        // Integer-pixel, centred, aspect-fit active area: every LED cell edge lands on a whole screen pixel.
        val rect = DotGeometry.activeRect(viewportW, viewportH, texW, texH)
        val shift = currentShiftPx()
        GLES20.glViewport(rect[0] + shift.first.toInt(), rect[1] + shift.second.toInt(), rect[2], rect[3])

        if (ledStyle == LedStyle.PLAIN_TV) {
            drawPlain()
            return
        }

        if (ledStyle.isDots) {
            drawDotMask(rect[0] + shift.first.toInt(), rect[1] + shift.second.toInt(), rect[2], rect[3])
            return
        }

        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(uTexLoc, 0)
        GLES20.glUniform2f(uGridSizeLoc, texW.toFloat(), texH.toFloat())
        GLES20.glUniform2f(uQuadScaleLoc, 1f, 1f)
        GLES20.glUniform2f(uViewportLoc, rect[2].toFloat(), rect[3].toFloat())
        GLES20.glUniform2f(uActiveSizeLoc, rect[2].toFloat(), rect[3].toFloat())
        GLES20.glUniform1i(uStyleLoc, ledStyle.shaderMode)
        GLES20.glUniform1f(uBrightnessLoc, brightness.coerceIn(0f, 1f))
        GLES20.glUniform2f(uShiftPxLoc, 0f, 0f)
        GLES20.glUniform1f(uGapLoc, dotGap.coerceIn(RenderStyle.GAP_MIN, RenderStyle.GAP_MAX))
        GLES20.glUniform1f(uUnlitLoc, dotUnlit.coerceIn(0f, RenderStyle.UNLIT_MAX))

        quadVerts.position(0)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 16, quadVerts)
        quadVerts.position(2)
        GLES20.glEnableVertexAttribArray(1)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 16, quadVerts)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }




    /** Plain TV: full screen with no dot mask, gap, bloom or OLED shift. Low-res standalone frames use GL_NEAREST to stay sharp; hi-res PC frames use GL_LINEAR. */
    private fun drawPlain() {
        GLES20.glViewport(0, 0, viewportW, viewportH)
        GLES20.glUseProgram(plainProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        val filter = if (plainFilterIsNearest(texW, texH)) GLES20.GL_NEAREST else GLES20.GL_LINEAR
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter)
        GLES20.glUniform1i(uPlainTex, 0)
        GLES20.glUniform1f(uPlainBrightness, brightness.coerceIn(0f, 1f))
        quadVerts.position(0)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 16, quadVerts)
        quadVerts.position(2)
        GLES20.glEnableVertexAttribArray(1)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 16, quadVerts)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
    }
    private fun drawDotMask(originX: Int, originY: Int, activeW: Int, activeH: Int) {
        if (activeW > maxTextureSize || activeH > maxTextureSize) {
            drawDotPoints(activeW, activeH)
            return
        }
        val gap = dotGap.coerceIn(RenderStyle.GAP_MIN, RenderStyle.GAP_MAX)
        val round = ledStyle.shaderMode == 5
        ensureMask(texW, texH, activeW, activeH, gap, round)

        GLES20.glUseProgram(maskProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(uMaskFrame, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId)
        GLES20.glUniform1i(uMaskLookup, 1)
        GLES20.glUniform2f(uMaskGrid, texW.toFloat(), texH.toFloat())
        GLES20.glUniform2f(uMaskActive, activeW.toFloat(), activeH.toFloat())
        GLES20.glUniform2f(uMaskOrigin, originX.toFloat(), originY.toFloat())
        GLES20.glUniform1f(uMaskBrightness, brightness.coerceIn(0f, 1f))
        GLES20.glUniform1f(uMaskUnlit, dotUnlit.coerceIn(0f, RenderStyle.UNLIT_MAX))

        quadVerts.position(0)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 16, quadVerts)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    private fun ensureMask(gridW: Int, gridH: Int, activeW: Int, activeH: Int, gap: Float, round: Boolean) {
        if (maskTexId != 0 && maskGridW == gridW && maskGridH == gridH &&
            maskActiveW == activeW && maskActiveH == activeH && maskGap == gap && maskRound == round
        ) return
        maskGridW = gridW
        maskGridH = gridH
        maskActiveW = activeW
        maskActiveH = activeH
        maskGap = gap
        maskRound = round

        val cx = activeW.toDouble() / gridW
        val cy = activeH.toDouble() / gridH
        val colOf = IntArray(activeW) { DotGeometry.cellOf(it, cx, gridW) }
        val rowOf = IntArray(activeH) { DotGeometry.cellOf(it, cy, gridH) }
        val bytes = ByteArray(activeW * activeH * 4)
        var o = 0
        for (y in 0 until activeH) {
            val row = rowOf[y]
            for (x in 0 until activeW) {
                val c = colOf[x]
                bytes[o] = (c and 0xFF).toByte()
                bytes[o + 1] = ((c shr 8) and 0xFF).toByte()
                bytes[o + 2] = (row and 0xFF).toByte()
                bytes[o + 3] = if (DotGeometry.insideDot(x, y, gridW, gridH, activeW, activeH, gap, round)) 0xFF.toByte() else 0
                o += 4
            }
        }
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buf.put(bytes)
        buf.position(0)
        if (maskTexId == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            maskTexId = ids[0]
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, activeW, activeH, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf,
        )
    }
    private fun drawDotPoints(activeW: Int, activeH: Int) {
        val frame = lastFrame.get() ?: return
        if (frame.width != texW || frame.height != texH) return
        val gap = dotGap.coerceIn(RenderStyle.GAP_MIN, RenderStyle.GAP_MAX)
        ensurePointGrid(texW, texH, activeW, activeH, gap)
        fillPointColors(frame)
        val pos = pointPos ?: return
        val sizes = pointSize ?: return
        val cols = pointColor ?: return
        val dots = pointDot ?: return

        GLES20.glClearColor(0.008f, 0.009f, 0.011f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(pointProgram)
        GLES20.glUniform1f(uPointBrightness, brightness.coerceIn(0f, 1f))
        GLES20.glUniform1f(uPointUnlit, dotUnlit.coerceIn(0f, RenderStyle.UNLIT_MAX))
        GLES20.glUniform1i(uPointRound, if (ledStyle.shaderMode == 5) 1 else 0)

        pos.position(0)
        GLES20.glEnableVertexAttribArray(aPointPos)
        GLES20.glVertexAttribPointer(aPointPos, 2, GLES20.GL_FLOAT, false, 0, pos)
        sizes.position(0)
        GLES20.glEnableVertexAttribArray(aPointSize)
        GLES20.glVertexAttribPointer(aPointSize, 1, GLES20.GL_FLOAT, false, 0, sizes)
        cols.position(0)
        GLES20.glEnableVertexAttribArray(aPointColor)
        GLES20.glVertexAttribPointer(aPointColor, 3, GLES20.GL_FLOAT, false, 0, cols)
        dots.position(0)
        GLES20.glEnableVertexAttribArray(aPointDot)
        GLES20.glVertexAttribPointer(aPointDot, 1, GLES20.GL_FLOAT, false, 0, dots)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, pointCount)
        GLES20.glDisableVertexAttribArray(aPointPos)
        GLES20.glDisableVertexAttribArray(aPointSize)
        GLES20.glDisableVertexAttribArray(aPointColor)
        GLES20.glDisableVertexAttribArray(aPointDot)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
    }

    private fun ensurePointGrid(gridW: Int, gridH: Int, activeW: Int, activeH: Int, gap: Float) {
        if (pointPos != null && pointGridW == gridW && pointGridH == gridH &&
            pointActiveW == activeW && pointActiveH == activeH && pointGap == gap
        ) return
        pointGridW = gridW
        pointGridH = gridH
        pointActiveW = activeW
        pointActiveH = activeH
        pointGap = gap
        pointCount = gridW * gridH
        val pos = ByteBuffer.allocateDirect(pointCount * 2 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val sizes = ByteBuffer.allocateDirect(pointCount * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val dots = ByteBuffer.allocateDirect(pointCount * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        pointColor = ByteBuffer.allocateDirect(pointCount * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val cx = activeW.toDouble() / gridW
        val cy = activeH.toDouble() / gridH
        val base = DotGeometry.basePx(cx, cy)
        val dot = DotGeometry.dotPx(base, gap).toFloat()
        for (r in 0 until gridH) {
            val sy = DotGeometry.cellStart(r, cy)
            val ey = DotGeometry.cellStart(r + 1, cy)
            val spanY = (ey - sy).coerceAtLeast(1)
            val centerY = (sy + ey) * 0.5
            val ndcY = 1.0 - centerY / activeH * 2.0
            for (c in 0 until gridW) {
                val sx = DotGeometry.cellStart(c, cx)
                val ex = DotGeometry.cellStart(c + 1, cx)
                val spanX = (ex - sx).coerceAtLeast(1)
                val centerX = (sx + ex) * 0.5
                val ndcX = centerX / activeW * 2.0 - 1.0
                pos.put(ndcX.toFloat())
                pos.put(ndcY.toFloat())
                val span = minOf(spanX, spanY).toFloat()
                sizes.put(span)
                dots.put(minOf(dot, span))
            }
        }
        pos.position(0)
        sizes.position(0)
        dots.position(0)
        pointPos = pos
        pointSize = sizes
        pointDot = dots
    }

    private fun fillPointColors(frame: PixelFrame) {
        val cols = pointColor ?: return
        val rgb = frame.rgb
        cols.position(0)
        val n = minOf(pointCount, frame.width * frame.height)
        for (i in 0 until n) {
            val o = i * 3
            if (o + 2 >= rgb.size) break
            cols.put((rgb[o].toInt() and 0xFF) / 255f)
            cols.put((rgb[o + 1].toInt() and 0xFF) / 255f)
            cols.put((rgb[o + 2].toInt() and 0xFF) / 255f)
        }
        cols.position(0)
    }
    private fun currentShiftPx(): Pair<Float, Float> {
        if (!oledShiftEnabled) return 0f to 0f
        val step = (System.currentTimeMillis() / 180_000L) % 8L
        return when (step.toInt()) {
            0 -> 0f to 0f
            1 -> 2f to 0f
            2 -> 2f to 2f
            3 -> 0f to 2f
            4 -> -2f to 2f
            5 -> -2f to 0f
            6 -> -2f to -2f
            else -> 0f to -2f
        }
    }

    private fun uploadFrame(frame: PixelFrame) {
        val needed = frame.width * frame.height * 3
        if (frame.rgb.size < needed) return
        if (frame.width > maxTextureSize || frame.height > maxTextureSize) return
        stats.glUploads.incrementAndGet()
        var buf = texBuffer
        if (buf == null || buf.capacity() < needed) {
            buf = ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
            texBuffer = buf
        }
        buf.clear()
        buf.put(frame.rgb, 0, needed)
        buf.position(0)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        if (texW != frame.width || texH != frame.height) {
            texW = frame.width
            texH = frame.height
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_RGB,
                texW,
                texH,
                0,
                GLES20.GL_RGB,
                GLES20.GL_UNSIGNED_BYTE,
                buf,
            )
        } else {
            GLES20.glTexSubImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                0,
                0,
                texW,
                texH,
                GLES20.GL_RGB,
                GLES20.GL_UNSIGNED_BYTE,
                buf,
            )
        }
    }

    private fun buildProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glBindAttribLocation(prog, 0, "aPos")
        GLES20.glBindAttribLocation(prog, 1, "aUv")
        GLES20.glLinkProgram(prog)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            android.util.Log.e("OrcPixelsGL", "program link failed: " + GLES20.glGetProgramInfoLog(prog))
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, src)
        GLES20.glCompileShader(id)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            android.util.Log.e("OrcPixelsGL", "shader compile failed: " + GLES20.glGetShaderInfoLog(id))
        }
        return id
    }

    companion object {
        /** Pixel-art / standalone frames (<= 320x180) use GL_NEAREST so crisp pixel art and 3x5 text don't blur; hi-res PC frames use GL_LINEAR. */
        fun plainFilterIsNearest(w: Int, h: Int): Boolean = w <= 320 || h <= 180

        /** GL_MAX_TEXTURE_SIZE of this TV's GPU, once a surface exists (GLES2 TVs report 2048-8192). */
        @Volatile
        var maxTextureSize: Int = 2048
            private set

        private const val VERTEX_SHADER = """
attribute vec2 aPos;
attribute vec2 aUv;
uniform vec2 uQuadScale;
uniform vec2 uShiftPx;
uniform vec2 uViewport;
varying vec2 vUv;
void main() {
    vec2 shiftNdc = (uShiftPx * 2.0) / max(uViewport, vec2(1.0));
    gl_Position = vec4(aPos * uQuadScale + shiftNdc, 0.0, 1.0);
    vUv = aUv;
}
"""

        private const val FRAGMENT_SHADER = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 vUv;
uniform sampler2D uTex;
uniform vec2 uGridSize;
uniform vec2 uActiveSize;
uniform int uStyle;
uniform float uBrightness;
uniform float uGap;
uniform float uUnlit;

vec3 sampleCell(vec2 cell) {
    vec2 c = clamp(cell, vec2(0.0), uGridSize - vec2(1.0));
    return texture2D(uTex, (c + vec2(0.5)) / uGridSize).rgb;
}

// LED dots (modes 4 = square, 5 = round): crisp, pixel-snapped, no filtering. Same math as DotGeometry.kt.
vec4 ledDots(bool roundDot) {
    vec2 cellPx = uActiveSize / uGridSize;
    vec2 p = floor(vUv * uActiveSize);
    vec2 c = clamp(ceil((p + 0.5) / cellPx) - 1.0, vec2(0.0), uGridSize - 1.0);
    vec2 s0 = floor(c * cellPx + 0.5);
    vec2 s1 = floor((c + 1.0) * cellPx + 0.5);
    c = clamp(c - step(p + 0.5, s0) + step(s1, p + 0.5), vec2(0.0), uGridSize - 1.0);
    s0 = floor(c * cellPx + 0.5);
    vec2 span = floor((c + 1.0) * cellPx + 0.5) - s0;
    vec3 col = texture2D(uTex, (c + vec2(0.5)) / uGridSize).rgb;

    float inside = 1.0;
    if (roundDot || uGap > 0.001) {
        float base = max(1.0, floor(min(cellPx.x, cellPx.y)));
        float dotPx = base;
        if (uGap > 0.001) dotPx = clamp(floor(base * (1.0 - uGap) + 0.5), 1.0, base);
        vec2 d = p - s0 - floor((span - dotPx) * 0.5);
        inside = step(0.0, d.x) * step(0.0, d.y) * step(d.x, dotPx - 1.0) * step(d.y, dotPx - 1.0);
        if (roundDot && dotPx >= 4.0) {
            vec2 q = d + 0.5 - dotPx * 0.5;
            float r = dotPx * 0.5;
            inside *= step(dot(q, q), r * r);
        }
    }
    float luma = max(col.r, max(col.g, col.b));
    vec3 unlit = vec3(uUnlit * 0.9, uUnlit, uUnlit * 1.1);
    vec3 lit = mix(unlit, col, step(0.02, luma));
    vec3 gapCol = vec3(0.008, 0.009, 0.011);
    return vec4(clamp(mix(gapCol, lit, inside) * uBrightness, 0.0, 1.0), 1.0);
}

void main() {
    if (uStyle >= 4) {
        gl_FragColor = ledDots(uStyle == 5);
        return;
    }
    vec2 gridPos = vUv * uGridSize;
    vec2 cell = floor(gridPos);
    vec2 f = fract(gridPos) - 0.5;
    vec3 col = sampleCell(cell);

    if (uStyle == 2) {
        gl_FragColor = vec4(col * uBrightness, 1.0);
        return;
    }

    if (uStyle == 3) {
        vec2 q = abs(f) - vec2(0.41);
        float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0);
        float mask = 1.0 - smoothstep(0.0, 0.04, d);
        float core = 1.0 - smoothstep(0.0, 0.36, length(f));
        vec3 offSmd = vec3(0.032, 0.036, 0.042);
        vec3 litSmd = col * (0.92 + 0.30 * core);
        vec3 base = mix(offSmd, litSmd, step(0.02, max(col.r, max(col.g, col.b))));
        vec3 grille = vec3(0.008, 0.009, 0.011);
        gl_FragColor = vec4(clamp(mix(grille, base, mask) * uBrightness, 0.0, 1.0), 1.0);
        return;
    }

    if (uStyle == 1) {
        vec2 q = abs(f) - vec2(0.36);
        float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0);
        float cellMask = 1.0 - smoothstep(0.0, 0.06, d);
        float edgeGlow = 1.0 - smoothstep(0.0, 0.45, length(f));
        vec3 offLed = vec3(0.045, 0.050, 0.058);
        vec3 base = mix(offLed, col * (0.90 + 0.25 * edgeGlow), step(0.02, max(col.r, max(col.g, col.b))));
        vec3 seam = vec3(0.015, 0.017, 0.020);
        gl_FragColor = vec4(mix(seam, base, cellMask) * uBrightness, 1.0);
        return;
    }

    float dist = length(f);
    float ledRadius = 0.34;
    float diode = 1.0 - smoothstep(ledRadius - 0.05, ledRadius + 0.04, dist);
    float hotCore = 1.0 - smoothstep(0.0, 0.28, dist);
    float luma = max(col.r, max(col.g, col.b));
    vec3 offDiode = vec3(0.075, 0.082, 0.095);
    vec3 pcb = vec3(0.016, 0.018, 0.022);
    vec3 litDiode = col * (0.85 + 0.45 * hotCore);
    vec3 diodeColor = mix(offDiode, litDiode, smoothstep(0.02, 0.08, luma));

    vec3 bloom = vec3(0.0);
    if (dist > ledRadius * 0.7) {
        float halo = exp(-dist * 4.2) * 0.28;
        vec3 nCol = (sampleCell(cell + vec2(1.0, 0.0)) + sampleCell(cell + vec2(-1.0, 0.0)) +
                     sampleCell(cell + vec2(0.0, 1.0)) + sampleCell(cell + vec2(0.0, -1.0))) * 0.25;
        bloom = (col * 0.75 + nCol * 0.25) * halo;
    }

    vec3 finalRgb = mix(pcb + bloom, diodeColor + bloom * 0.35, diode);
    gl_FragColor = vec4(clamp(finalRgb * uBrightness, 0.0, 1.0), 1.0);
}
"""
    


        private const val PLAIN_VERTEX_SHADER = """
attribute vec2 aPos;
attribute vec2 aUv;
varying vec2 vUv;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vUv = aUv;
}
"""

        private const val PLAIN_FRAGMENT_SHADER = """
precision mediump float;
varying vec2 vUv;
uniform sampler2D uTex;
uniform float uBrightness;
void main() {
    gl_FragColor = vec4(texture2D(uTex, vUv).rgb * uBrightness, 1.0);
}
"""
        private const val MASK_VERTEX_SHADER = """
attribute vec2 aPos;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        private const val MASK_FRAGMENT_SHADER = """
precision mediump float;
uniform sampler2D uTex;
uniform sampler2D uLookup;
uniform vec2 uGridSize;
uniform vec2 uActiveSize;
uniform vec2 uOrigin;
uniform float uBrightness;
uniform float uUnlit;
void main() {
    float px = floor(gl_FragCoord.x) - uOrigin.x;
    float pyBottom = floor(gl_FragCoord.y) - uOrigin.y;
    float pyTop = uActiveSize.y - 1.0 - pyBottom;
    vec2 luv = (vec2(px, pyTop) + vec2(0.5)) / uActiveSize;
    vec4 look = texture2D(uLookup, luv);
    float cellX = floor(look.r * 255.0 + 0.5) + floor(look.g * 255.0 + 0.5) * 256.0;
    float cellY = floor(look.b * 255.0 + 0.5);
    vec2 cell = vec2(cellX, cellY);
    vec3 col = texture2D(uTex, (cell + vec2(0.5)) / uGridSize).rgb;
    float inside = step(0.5, look.a);
    float luma = max(col.r, max(col.g, col.b));
    vec3 unlit = vec3(uUnlit * 0.9, uUnlit, uUnlit * 1.1);
    vec3 lit = mix(unlit, col, step(0.02, luma));
    vec3 gapCol = vec3(0.008, 0.009, 0.011);
    gl_FragColor = vec4(clamp(mix(gapCol, lit, inside) * uBrightness, 0.0, 1.0), 1.0);
}
"""
        private const val POINT_VERTEX_SHADER = """
attribute vec2 aPos;
attribute float aPointSize;
attribute vec3 aColor;
attribute float aDot;
varying vec3 vColor;
varying float vPointSize;
varying float vDot;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    gl_PointSize = aPointSize;
    vColor = aColor;
    vPointSize = aPointSize;
    vDot = aDot;
}
"""

        private const val POINT_FRAGMENT_SHADER = """
precision mediump float;
uniform float uBrightness;
uniform float uUnlit;
uniform int uRound;
varying vec3 vColor;
varying float vPointSize;
varying float vDot;
void main() {
    vec2 pix = gl_PointCoord * vPointSize;
    float lead = floor((vPointSize - vDot) * 0.5);
    vec2 d = pix - vec2(lead);
    float inside = step(0.0, d.x) * step(0.0, d.y) * step(d.x, vDot - 1.0) * step(d.y, vDot - 1.0);
    if (uRound == 1 && vDot >= 4.0) {
        vec2 q = d + 0.5 - vDot * 0.5;
        float r = vDot * 0.5;
        inside *= step(dot(q, q), r * r);
    }
    if (inside < 0.5) discard;
    float luma = max(vColor.r, max(vColor.g, vColor.b));
    vec3 unlit = vec3(uUnlit * 0.9, uUnlit, uUnlit * 1.1);
    vec3 lit = mix(unlit, vColor, step(0.02, luma));
    gl_FragColor = vec4(clamp(lit * uBrightness, 0.0, 1.0), 1.0);
}
"""
}
}
