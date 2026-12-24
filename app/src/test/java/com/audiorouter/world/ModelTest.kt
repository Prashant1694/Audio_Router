package com.audiorouter.world

import java.io.File
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test

/** The motorcycle on the map is all there and has the right size. (With -Pscreenshots=true: pictures of it.) */
class ModelTest {
    private val bike = BikeModel.build()

    @Test
    fun theBikeHasTheSizeOfABike() {
        val b = bike.vertices.duplicate().order(ByteOrder.nativeOrder())
        val s = ModelBuilder.STRIDE
        val x = (0 until bike.vertexCount).map { b.getFloat(it * s) }
        val y = (0 until bike.vertexCount).map { b.getFloat(it * s + 4) }
        val z = (0 until bike.vertexCount).map { b.getFloat(it * s + 8) }
        assertTrue("length ${x.max() - x.min()}", x.max() - x.min() in 1.9f..2.2f)
        assertTrue("height ${z.max()}", z.max() in 1.7f..1.85f)
        assertTrue("stands on the ground: ${z.min()}", abs(z.min()) < 0.02f)
        assertTrue("about the same on both sides", abs(y.max() + y.min()) < 0.05f)
        val parts = (0 until bike.vertexCount).map { b.get(it * s + 15).toInt() }.toSet()
        assertTrue("$parts", parts == (0 until BikeModel.PARTS).toSet())
        assertTrue("${bike.indexCount / 3} triangles", bike.indexCount / 3 in 5_000..40_000)
        for (i in 0 until bike.vertexCount) {
            val n = (0..2).sumOf { k -> (b.get(i * s + 12 + k) / 127.0).let { it * it } }
            assertTrue("normal of $i is $n", n in 0.9..1.1)
        }
    }

    @Test
    fun pictures() {
        if (System.getProperty("screenshots") != "true") return
        val out = SoftRender(1800, 1300)
        val views = listOf(v(-3.1, 1.7, 1.75), v(0.1, 3.6, 1.0), v(3.0, 1.9, 1.3), v(0.0, -3.6, 1.0))
        views.take(2).forEachIndexed { i, eye -> out.draw(bike, eye, v(0, 0, 0.82), 1.15f, 0xD6321F, setOf(BikeModel.LEG_DOWN), i * 900, 900) }
        out.save(File("build/outputs/models/bike1.png"))
        val more = SoftRender(1800, 1300)
        views.drop(2).forEachIndexed { i, eye -> more.draw(bike, eye, v(0, 0, 0.82), 1.15f, 0x1F6FD6, setOf(if (i == 0) BikeModel.LEG_DOWN else BikeModel.LEG_UP), i * 900, 900) }
        more.save(File("build/outputs/models/bike2.png"))
    }
}
