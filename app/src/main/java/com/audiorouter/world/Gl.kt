package com.audiorouter.world

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The graphics chip refused something. The picture then stays away, the app goes on. */
internal class GlError(message: String) : RuntimeException(message)

/** A program on the graphics chip. */
internal class Program(private val name: String, vertex: String, fragment: String) {
    private val id = GLES30.glCreateProgram()
    private val places = HashMap<String, Int>()

    init {
        val shaders = listOf(shader(GLES30.GL_VERTEX_SHADER, vertex), shader(GLES30.GL_FRAGMENT_SHADER, fragment))
        shaders.forEach { GLES30.glAttachShader(id, it) }
        GLES30.glLinkProgram(id)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw GlError("$name: ${GLES30.glGetProgramInfoLog(id)}")
        shaders.forEach { GLES30.glDeleteShader(it) }
        use()
        val block = GLES30.glGetUniformBlockIndex(id, "Scene")
        if (block != GLES30.GL_INVALID_INDEX) GLES30.glUniformBlockBinding(id, block, 0)
        // Every picture has its fixed place, so none is ever read as another kind.
        for ((sampler, unit) in Slot.entries.associateBy({ it.sampler }, { it.ordinal })) {
            val at = GLES30.glGetUniformLocation(id, sampler)
            if (at >= 0) GLES30.glUniform1i(at, unit)
        }
    }

    enum class Slot(val sampler: String) {
        NOISE("uNoise"), NEAR_SHADOW("uNearMap"), FAR_SHADOW("uFarMap"), URBAN("uUrban"), LEAVES("uLeaves"), PICTURE("uPicture")
    }

    private fun shader(kind: Int, source: String): Int {
        val s = GLES30.glCreateShader(kind)
        GLES30.glShaderSource(s, source)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw GlError("$name: ${GLES30.glGetShaderInfoLog(s)}")
        return s
    }

    fun use() = GLES30.glUseProgram(id)

    private fun at(name: String) = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    fun set(name: String, x: Float) = GLES30.glUniform1f(at(name), x)
    fun set(name: String, x: Float, y: Float) = GLES30.glUniform2f(at(name), x, y)
    fun set(name: String, x: Float, y: Float, z: Float) = GLES30.glUniform3f(at(name), x, y, z)
    fun set(name: String, x: Float, y: Float, z: Float, w: Float) = GLES30.glUniform4f(at(name), x, y, z, w)
    fun vectors(name: String, v: FloatArray) = GLES30.glUniform4fv(at(name), v.size / 4, v, 0)
    fun matrices(name: String, m: FloatArray) = GLES30.glUniformMatrix4fv(at(name), m.size / 16, false, m, 0)

    fun delete() = GLES30.glDeleteProgram(id)
}

/** How the bytes of a vertex are read. */
internal class Attribute(val place: Int, val size: Int, val type: Int, val offset: Int, val whole: Boolean = false)

/** Vertices and triangles in the graphics chip's memory. */
internal class GpuMesh(vertices: ByteBuffer, indices: ByteBuffer?, val count: Int, stride: Int, attributes: List<Attribute>, dynamic: Boolean = false) {
    private val array = IntArray(1)
    private val buffers = IntArray(2)

    init {
        val use = if (dynamic) GLES30.GL_DYNAMIC_DRAW else GLES30.GL_STATIC_DRAW
        GLES30.glGenVertexArrays(1, array, 0)
        GLES30.glGenBuffers(2, buffers, 0)
        GLES30.glBindVertexArray(array[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.remaining(), vertices, use)
        if (indices != null) {
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, buffers[1])
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.remaining(), indices, use)
        }
        attributes.forEach { read(it, stride, 0) }
        GLES30.glBindVertexArray(0)
    }

    fun bind() = GLES30.glBindVertexArray(array[0])

    /** Draws triangles [from]..[to] (counted in indices). The mesh must be bound. */
    fun draw(from: Int = 0, to: Int = count) {
        if (to > from) GLES30.glDrawElements(GLES30.GL_TRIANGLES, to - from, GLES30.GL_UNSIGNED_INT, from * 4)
    }

    fun drawMany(copies: Int) {
        if (copies > 0) GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, count, GLES30.GL_UNSIGNED_INT, 0, copies)
    }

    /** New vertices in place of the old ones. */
    fun update(vertices: ByteBuffer) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.remaining(), vertices, GLES30.GL_DYNAMIC_DRAW)
    }

    fun delete() {
        GLES30.glDeleteVertexArrays(1, array, 0)
        GLES30.glDeleteBuffers(2, buffers, 0)
    }

    companion object {
        fun read(a: Attribute, stride: Int, from: Int) {
            GLES30.glEnableVertexAttribArray(a.place)
            if (a.whole) {
                GLES30.glVertexAttribIPointer(a.place, a.size, a.type, stride, from + a.offset)
            } else {
                GLES30.glVertexAttribPointer(a.place, a.size, a.type, false, stride, from + a.offset)
            }
        }

        fun of(mesh: Mesh, stride: Int, attributes: List<Attribute>) = GpuMesh(mesh.vertices, mesh.indices, mesh.indexCount, stride, attributes)
    }
}

/** A buffer of its own: where the copies of a model stand. */
internal class GpuBuffer(data: ByteBuffer? = null) {
    private val id = IntArray(1).also { GLES30.glGenBuffers(1, it, 0) }

    init {
        if (data != null) fill(data, GLES30.GL_STATIC_DRAW)
    }

    fun bind() = GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, id[0])

    /** Its numbers say which corners make the triangles of the mesh being set up. */
    fun bindIndices() = GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, id[0])

    fun fill(data: ByteBuffer, use: Int = GLES30.GL_STREAM_DRAW) {
        bind()
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.remaining(), data, use)
    }

    fun delete() = GLES30.glDeleteBuffers(1, id, 0)
}

internal class Texture(private val target: Int = GLES30.GL_TEXTURE_2D) {
    private val id = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }
    val name: Int get() = id[0]

    fun bind(unit: Program.Slot) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit.ordinal)
        GLES30.glBindTexture(target, id[0])
    }

    fun look(small: Int, large: Int, wrap: Int) {
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, small)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, large)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, wrap)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, wrap)
    }

    fun delete() = GLES30.glDeleteTextures(1, id, 0)

    companion object {
        /** A picture of [size] × [size] with smaller versions of itself in [levels]. */
        fun picture(size: Int, levels: List<ByteArray>, wrap: Int): Texture = Texture().apply {
            bind(Program.Slot.PICTURE)
            levels.forEachIndexed { i, bytes ->
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, i, GLES30.GL_RGBA8, size shr i, size shr i, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, direct(bytes),
                )
            }
            if (levels.size == 1) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            else GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, levels.size - 1)
            look(GLES30.GL_LINEAR_MIPMAP_LINEAR, GLES30.GL_LINEAR, wrap)
        }

        /** [size] × [size] bytes of one value each, softly drawn. */
        fun values(size: Int, data: ByteBuffer): Texture = Texture().apply {
            bind(Program.Slot.URBAN)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, size, size, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, data)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
            look(GLES30.GL_LINEAR, GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
        }
    }
}

/** What the sun sees: how far away things are from it. Where something else is nearer, there's shadow. */
internal class ShadowMap(val size: Int, unit: Program.Slot) {
    private val depth = Texture()
    private val frame = IntArray(1)

    init {
        depth.bind(unit)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_DEPTH_COMPONENT24, size, size)
        depth.look(GLES30.GL_LINEAR, GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_FUNC, GLES30.GL_LEQUAL)
        GLES30.glGenFramebuffers(1, frame, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, depth.name, 0)
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)
        val state = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (state != GLES30.GL_FRAMEBUFFER_COMPLETE) throw GlError("shadow map: $state")
    }

    /** What's drawn from now on goes into the map. */
    fun begin() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame[0])
        GLES30.glViewport(0, 0, size, size)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
    }

    fun bind(unit: Program.Slot) = depth.bind(unit)

    fun delete() {
        GLES30.glDeleteFramebuffers(1, frame, 0)
        depth.delete()
    }
}

internal fun direct(bytes: ByteArray, size: Int = bytes.size): ByteBuffer =
    ByteBuffer.allocateDirect(size.coerceAtLeast(1)).order(ByteOrder.nativeOrder()).also {
        it.put(bytes, 0, size)
        it.position(0)
    }

internal fun direct(floats: FloatArray): ByteBuffer = ByteBuffer.allocateDirect(floats.size * 4).order(ByteOrder.nativeOrder()).also {
    it.asFloatBuffer().put(floats)
}
