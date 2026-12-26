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
    var ledStyle: LedStyle = LedStyle.ROUND_LED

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

        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(uTexLoc, 0)
        GLES20.glUniform2f(uGridSizeLoc, texW.toFloat(), texH.toFloat())

        // Integer-pixel, centred, aspect-fit active area: every LED cell edge lands on a whole screen pixel.
        val rect = DotGeometry.activeRect(viewportW, viewportH, texW, texH)
        val shift = currentShiftPx()
        GLES20.glViewport(rect[0] + shift.first.toInt(), rect[1] + shift.second.toInt(), rect[2], rect[3])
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
    }
}
