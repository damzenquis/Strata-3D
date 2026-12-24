package app.strata3d.render

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Draws a set of line segments as a thick outline: red with a white rim, the same width on screen from every distance
 * and angle, and paler where the model hides it. GL lines can't do this, since most GPUs draw them 1 pixel wide; here
 * the vertex shader widens each segment to a rectangle. GL thread only, except [set].
 */
internal class OutlineRenderer {
    private val lock = Any()
    private var pending: FloatArray? = null
    private var dirty = false

    private var program = 0
    private var uMvp = 0
    private var uViewport = 0
    private var uWidth = 0
    private var uBias = 0
    private var uColor = 0
    private var vao = 0
    private var vbo = 0
    private var vertices = 0

    /** Two points (x, y, z each) per segment, or null for no outline. Any thread. */
    fun set(lines: FloatArray?) = synchronized(lock) {
        if (pending !== lines) { pending = lines; dirty = true }
    }

    /** A new GL context has none of the earlier objects. */
    fun onContextCreated() {
        program = 0; vao = 0; vbo = 0; vertices = 0
        synchronized(lock) { dirty = true }
    }

    /** Draws over the scene that is there. [scale] is the size of a dp in pixels. */
    fun draw(mvp: FloatArray, width: Int, height: Int, scale: Float) {
        upload()
        if (vertices == 0) return
        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniform2f(uViewport, width.toFloat(), height.toFloat())
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)
        GLES30.glBindVertexArray(vao)
        // Behind the model: a thinner, pale line, so that the place can still be found.
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        pass(HIDDEN, LINE_DP * 0.6f * scale, 0f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        pass(RIM, (LINE_DP + 2 * RIM_DP) * scale, DEPTH_BIAS)
        pass(LINE, LINE_DP * scale, DEPTH_BIAS * 1.5f)
        GLES30.glBindVertexArray(0)
        GLES30.glDepthMask(true)
    }

    private fun pass(color: FloatArray, widthPx: Float, bias: Float) {
        GLES30.glUniform4f(uColor, color[0], color[1], color[2], 1f)
        GLES30.glUniform1f(uWidth, widthPx)
        GLES30.glUniform1f(uBias, bias)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, vertices)
    }

    private fun upload() {
        val lines = synchronized(lock) {
            if (!dirty) return
            dirty = false
            pending
        }
        if (vbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        vao = 0; vbo = 0; vertices = 0
        if (lines == null || lines.isEmpty()) return
        if (program == 0) {
            program = GlUtil.createProgram(Shaders.OUTLINE_VERTEX, Shaders.LINE_FRAGMENT)
            uMvp = GLES30.glGetUniformLocation(program, "uMvp")
            uViewport = GLES30.glGetUniformLocation(program, "uViewport")
            uWidth = GLES30.glGetUniformLocation(program, "uWidth")
            uBias = GLES30.glGetUniformLocation(program, "uBias")
            uColor = GLES30.glGetUniformLocation(program, "uColor")
        }
        val segments = lines.size / 6
        val data = ByteBuffer.allocateDirect(segments * 6 * STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (s in 0 until segments) for (corner in CORNERS) data.put(lines, s * 6, 6).put(corner)
        data.position(0)
        val id = IntArray(1)
        GLES30.glGenVertexArrays(1, id, 0); vao = id[0]
        GLES30.glGenBuffers(1, id, 0); vbo = id[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, segments * 6 * STRIDE, data, GLES30.GL_STATIC_DRAW)
        for ((index, size, offset) in listOf(Triple(0, 3, 0), Triple(1, 3, 12), Triple(2, 2, 24))) {
            GLES30.glEnableVertexAttribArray(index)
            GLES30.glVertexAttribPointer(index, size, GLES30.GL_FLOAT, false, STRIDE, offset)
        }
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        vertices = segments * 6
    }

    private companion object {
        /** From x, y, z, to x, y, z, and which corner of the rectangle. */
        const val STRIDE = 8 * 4
        /** (which end, which side) of the two triangles of a rectangle. */
        val CORNERS = listOf(
            floatArrayOf(0f, -1f), floatArrayOf(1f, -1f), floatArrayOf(1f, 1f),
            floatArrayOf(0f, -1f), floatArrayOf(1f, 1f), floatArrayOf(0f, 1f),
        )
        const val LINE_DP = 3.5f
        const val RIM_DP = 1.25f
        /** Towards the viewer, so the surface next to the line doesn't cover half of it. */
        const val DEPTH_BIAS = 0.004f
        val LINE = floatArrayOf(1f, 0.176f, 0.333f)
        val RIM = floatArrayOf(1f, 1f, 1f)
        val HIDDEN = floatArrayOf(0.89f, 0.58f, 0.65f)
    }
}
