package com.audiorouter.world

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.asinh
import kotlin.math.cos
import kotlin.math.sinh
import kotlin.math.tan

/**
 * The map's flat world: x from 0 (180° west) to 1 (180° east), y from 0 (north) to 1 (south),
 * the way map tiles are cut.
 */
object Mercator {
    const val EARTH_M = 40_075_016.686

    fun x(lng: Double): Double = (lng + 180) / 360

    fun y(lat: Double): Double = (1 - asinh(tan(Math.toRadians(lat.coerceIn(-85.05, 85.05)))) / PI) / 2

    fun lng(x: Double): Double = x * 360 - 180

    fun lat(y: Double): Double = Math.toDegrees(atan(sinh(PI * (1 - 2 * y))))

    /** How many metres the world's width (1.0) is at the height [y]. */
    fun metres(y: Double): Double = EARTH_M * cos(Math.toRadians(lat(y)))
}

/** One square of the map. At zoom [z] the world is 2^z squares wide. */
data class TileId(val z: Int, val x: Int, val y: Int) {
    val size: Double get() = 1.0 / (1 shl z)
    val west: Double get() = x * size
    val north: Double get() = y * size
    val parent: TileId? get() = if (z == 0) null else TileId(z - 1, x shr 1, y shr 1)

    fun children(): List<TileId> =
        listOf(TileId(z + 1, x * 2, y * 2), TileId(z + 1, x * 2 + 1, y * 2), TileId(z + 1, x * 2, y * 2 + 1), TileId(z + 1, x * 2 + 1, y * 2 + 1))

    /** [other] is this tile or inside it. */
    fun contains(other: TileId): Boolean = other.z >= z && (other.x shr (other.z - z)) == x && (other.y shr (other.z - z)) == y

    companion object {
        /** Zoom 14 has everything there is. */
        const val MAX_Z = 14

        fun at(x: Double, y: Double, z: Int): TileId {
            val n = 1 shl z
            return TileId(z, (x * n).toInt().coerceIn(0, n - 1), (y * n).toInt().coerceIn(0, n - 1))
        }
    }
}
