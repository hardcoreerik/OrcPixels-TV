package com.oregonradiocompany.orcpixelstv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Mali-400/450/470 (this TV is Mali-470) have no highp in fragment shaders, so the fragment shader
 * compiles as mediump while the vertex shader keeps its default highp. A uniform declared in both
 * stages then fails to link, and the LED picture stays black. v0.4.0 made the fragment shader use
 * uViewport (LED dots), which the vertex shader already declared, and that is what went black.
 */
class ShaderLinkTests {
    private fun rendererSource(): String {
        val candidates = listOf(
            File("src/main/java/com/oregonradiocompany/orcpixelstv/gl/LedMatrixRenderer.kt"),
            File("app/src/main/java/com/oregonradiocompany/orcpixelstv/gl/LedMatrixRenderer.kt"),
        )
        val f = candidates.firstOrNull { it.isFile }
        assertTrue("renderer source not found from " + File(".").absolutePath, f != null)
        return f!!.readText()
    }

    private fun shader(src: String, name: String): String {
        val start = src.indexOf("private const val " + name)
        assertTrue(name, start >= 0)
        val open = src.indexOf("\"\"\"", start)
        val close = src.indexOf("\"\"\"", open + 3)
        return src.substring(open + 3, close)
    }

    private fun uniforms(shader: String): Set<String> =
        Regex("""uniform\s+(?:(?:lowp|mediump|highp)\s+)?\w+\s+(\w+)""")
            .findAll(shader).map { it.groupValues[1] }.toSet()

    @Test
    fun fragmentAndVertexShadersShareNoUniformNames() {
        val src = rendererSource()
        val vs = uniforms(shader(src, "VERTEX_SHADER"))
        val fs = uniforms(shader(src, "FRAGMENT_SHADER"))
        val shared = vs.intersect(fs)
        assertTrue("shared uniforms would fail to link on Mali-470 when fragment is mediump: " + shared, shared.isEmpty())
        assertTrue(fs.contains("uActiveSize"))
        assertFalse(fs.contains("uViewport"))
    }
}
