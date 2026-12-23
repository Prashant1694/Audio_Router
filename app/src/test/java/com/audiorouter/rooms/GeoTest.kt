package com.audiorouter.rooms

import org.junit.Assert.assertEquals
import org.junit.Test

class GeoTest {
    @Test
    fun distanceMatchesKnownValues() {
        // One degree of latitude is about 111.2 km.
        assertEquals(111_195.0, Geo.distanceM(0.0, 0.0, 1.0, 0.0), 50.0)
        // Mumbai CST to Pune station, about 120 km as the crow flies.
        assertEquals(120_000.0, Geo.distanceM(18.9402, 72.8356, 18.5286, 73.8743), 3_000.0)
        assertEquals(0.0, Geo.distanceM(12.97, 77.59, 12.97, 77.59), 0.001)
    }

    @Test
    fun bearingPointsTheRightWay() {
        assertEquals(0.0, Geo.bearingDeg(10.0, 10.0, 11.0, 10.0), 0.01) // north
        assertEquals(90.0, Geo.bearingDeg(0.0, 10.0, 0.0, 11.0), 0.01) // east on the equator
        assertEquals(180.0, Geo.bearingDeg(10.0, 10.0, 9.0, 10.0), 0.01) // south
        assertEquals(270.0, Geo.bearingDeg(0.0, 10.0, 0.0, 9.0), 0.01) // west
    }

    @Test
    fun relativeDirectionWrapsAround() {
        assertEquals(0.0, Geo.relativeDeg(350.0, 350.0), 0.001)
        assertEquals(20.0, Geo.relativeDeg(10.0, 350.0), 0.001)
        assertEquals(-20.0, Geo.relativeDeg(330.0, 350.0), 0.001)
        assertEquals("ahead", Geo.sideText(Geo.relativeDeg(5.0, 355.0)))
        assertEquals("behind", Geo.sideText(Geo.relativeDeg(180.0, 0.0)))
        assertEquals("to your right", Geo.sideText(Geo.relativeDeg(90.0, 0.0)))
        assertEquals("to your left", Geo.sideText(Geo.relativeDeg(270.0, 0.0)))
    }

    @Test
    fun rangeFitsTheFarthestRiderWithRoom() {
        assertEquals(200.0, Geo.rangeFor(10.0), 0.0)
        assertEquals(500.0, Geo.rangeFor(180.0), 0.0) // 180 m needs more than the 200 m ring
        assertEquals(2_000.0, Geo.rangeFor(1_500.0), 0.0)
        assertEquals(250_000.0, Geo.rangeFor(9_000_000.0), 0.0)
    }

    @Test
    fun textIsShortAndRounded() {
        assertEquals("80 m", Geo.distanceText(83.0))
        assertEquals("450 m", Geo.distanceText(462.0))
        assertEquals("1.2 km", Geo.distanceText(1_234.0))
        assertEquals("37 km", Geo.distanceText(37_400.0))
        assertEquals("N", Geo.compassText(359.0))
        assertEquals("NE", Geo.compassText(44.0))
        assertEquals("W", Geo.compassText(271.0))
    }
}
