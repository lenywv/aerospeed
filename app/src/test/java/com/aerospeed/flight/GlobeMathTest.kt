package com.aerospeed.flight

import com.aerospeed.flight.ui.globe.GlobeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class GlobeMathTest {

    @Test
    fun latLonToSphere_cardinalPointsAndUnitRadius() {
        val out = FloatArray(3)

        // Prime Meridian at Equator -> (0, 0, +1)
        GlobeMath.latLonToSphere(0.0, 0.0, 1f, out)
        assertEquals(0f, out[0], 1e-5f)
        assertEquals(0f, out[1], 1e-5f)
        assertEquals(1f, out[2], 1e-5f)

        // 90°E at Equator -> (+1, 0, 0)
        GlobeMath.latLonToSphere(0.0, 90.0, 1f, out)
        assertEquals(1f, out[0], 1e-5f)
        assertEquals(0f, out[1], 1e-5f)
        assertEquals(0f, out[2], 1e-5f)

        // 90°W at Equator -> (-1, 0, 0)
        GlobeMath.latLonToSphere(0.0, -90.0, 1f, out)
        assertEquals(-1f, out[0], 1e-5f)
        assertEquals(0f, out[1], 1e-5f)
        assertEquals(0f, out[2], 1e-5f)

        // North Pole -> (0, +1, 0)
        GlobeMath.latLonToSphere(90.0, 45.0, 1f, out)
        assertEquals(0f, out[0], 1e-5f)
        assertEquals(1f, out[1], 1e-5f)
        assertEquals(0f, out[2], 1e-5f)

        // South Pole -> (0, -1, 0)
        GlobeMath.latLonToSphere(-90.0, -120.0, 1f, out)
        assertEquals(0f, out[0], 1e-5f)
        assertEquals(-1f, out[1], 1e-5f)
        assertEquals(0f, out[2], 1e-5f)

        // Antimeridian continuity (+180° ≈ -180°)
        val posPlus = FloatArray(3)
        val posMinus = FloatArray(3)
        GlobeMath.latLonToSphere(35.5, 180.0, 1f, posPlus)
        GlobeMath.latLonToSphere(35.5, -180.0, 1f, posMinus)
        assertEquals(posPlus[0], posMinus[0], 1e-5f)
        assertEquals(posPlus[1], posMinus[1], 1e-5f)
        assertEquals(posPlus[2], posMinus[2], 1e-5f)

        // Arbitrary point has exact unit length
        GlobeMath.latLonToSphere(28.5562, 77.1000, 1f, out)
        val len = sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2])
        assertEquals(1f, len, 1e-5f)
    }

    @Test
    fun generateUvSphere_countsBoundsWindingAndUvRange() {
        val latSteps = 24
        val lonSteps = 48
        val mesh = GlobeMath.generateUvSphere(latSteps = latSteps, lonSteps = lonSteps)

        val expectedVerts = (latSteps + 1) * (lonSteps + 1)
        val expectedIndices = latSteps * lonSteps * 6
        assertEquals(expectedVerts, mesh.vertexCount)
        assertEquals(expectedVerts * GlobeMath.VERTEX_STRIDE_FLOATS, mesh.vertices.size)
        assertEquals(expectedIndices, mesh.indices.size)

        // All vertex attributes finite, unit length, UV in [0, 1]
        for (i in 0 until mesh.vertexCount) {
            val base = i * GlobeMath.VERTEX_STRIDE_FLOATS
            val x = mesh.vertices[base]
            val y = mesh.vertices[base + 1]
            val z = mesh.vertices[base + 2]
            val u = mesh.vertices[base + 3]
            val v = mesh.vertices[base + 4]
            assertTrue(x.isFinite() && y.isFinite() && z.isFinite() && u.isFinite() && v.isFinite())
            val len = sqrt(x * x + y * y + z * z)
            assertEquals(1f, len, 1e-4f)
            assertTrue("u out of range: $u", u in 0f..1f)
            assertTrue("v out of range: $v", v in 0f..1f)
        }

        // All indices in bounds and all non-degenerate triangles have outward-facing CCW winding
        var nonDegenerateChecked = 0
        for (t in mesh.indices.indices step 3) {
            val i0 = mesh.indices[t]
            val i1 = mesh.indices[t + 1]
            val i2 = mesh.indices[t + 2]
            assertTrue(i0 in 0 until mesh.vertexCount)
            assertTrue(i1 in 0 until mesh.vertexCount)
            assertTrue(i2 in 0 until mesh.vertexCount)

            val b0 = i0 * GlobeMath.VERTEX_STRIDE_FLOATS
            val b1 = i1 * GlobeMath.VERTEX_STRIDE_FLOATS
            val b2 = i2 * GlobeMath.VERTEX_STRIDE_FLOATS

            val x0 = mesh.vertices[b0]
            val y0 = mesh.vertices[b0 + 1]
            val z0 = mesh.vertices[b0 + 2]
            val x1 = mesh.vertices[b1]
            val y1 = mesh.vertices[b1 + 1]
            val z1 = mesh.vertices[b1 + 2]
            val x2 = mesh.vertices[b2]
            val y2 = mesh.vertices[b2 + 1]
            val z2 = mesh.vertices[b2 + 2]

            val e1x = x1 - x0
            val e1y = y1 - y0
            val e1z = z1 - z0
            val e2x = x2 - x0
            val e2y = y2 - y0
            val e2z = z2 - z0

            val nx = e1y * e2z - e1z * e2y
            val ny = e1z * e2x - e1x * e2z
            val nz = e1x * e2y - e1y * e2x
            val area2 = sqrt(nx * nx + ny * ny + nz * nz)
            if (area2 > 1e-6f) {
                val cx = (x0 + x1 + x2) / 3f
                val cy = (y0 + y1 + y2) / 3f
                val cz = (z0 + z1 + z2) / 3f
                val dot = nx * cx + ny * cy + nz * cz
                assertTrue("Triangle $t is not outward CCW (dot=$dot)", dot > 0f)
                nonDegenerateChecked++
            }
        }
        assertTrue("Expected non-degenerate triangles", nonDegenerateChecked > latSteps * lonSteps)
    }

    @Test
    fun subsolarUnitVector_isFiniteAndUnitLength() {
        val vec = GlobeMath.subsolarUnitVector(1_718_928_000_000L) // ~June solstice
        assertEquals(3, vec.size)
        assertTrue(vec.all { it.isFinite() })
        val len = sqrt(vec[0] * vec[0] + vec[1] * vec[1] + vec[2] * vec[2])
        assertEquals(1f, len, 1e-5f)
        // Near June solstice, subsolar latitude is positive (~+23.4°), so y > 0
        assertTrue("Expected northern hemisphere sun in June, got y=${vec[1]}", vec[1] > 0.3f)
    }

    @Test
    fun buildLineSegmentsFromFlatLonLat_openVsClosedCounts() {
        val ring = floatArrayOf(
            0f, 0f,
            10f, 0f,
            10f, 10f,
            0f, 10f
        )
        val openSegs = GlobeMath.buildLineSegmentsFromFlatLonLat(ring, radius = 1.01f, closed = false)
        val closedSegs = GlobeMath.buildLineSegmentsFromFlatLonLat(ring, radius = 1.01f, closed = true)

        assertEquals(3 * 6, openSegs.size)
        assertEquals(4 * 6, closedSegs.size)
        assertTrue(openSegs.all { it.isFinite() })
        assertTrue(closedSegs.all { it.isFinite() })

        // Last segment of closed ring returns to first vertex
        assertEquals(closedSegs[0], closedSegs[closedSegs.size - 3], 1e-6f)
        assertEquals(closedSegs[1], closedSegs[closedSegs.size - 2], 1e-6f)
        assertEquals(closedSegs[2], closedSegs[closedSegs.size - 1], 1e-6f)

        // Single point or empty returns empty array
        assertEquals(0, GlobeMath.buildLineSegmentsFromFlatLonLat(floatArrayOf(10f, 20f), 1f, true).size)
        assertEquals(0, GlobeMath.buildLineSegmentsFromLatLonPairs(emptyList(), 1f).size)
    }

    @Test
    fun clampCameraLatDeg_andWrapLonDeg_andAltitudeRadius() {
        assertEquals(85.0, GlobeMath.clampCameraLatDeg(95.0), 1e-9)
        assertEquals(-85.0, GlobeMath.clampCameraLatDeg(-90.0), 1e-9)
        assertEquals(28.5, GlobeMath.clampCameraLatDeg(28.5), 1e-9)
        assertEquals(0.0, GlobeMath.clampCameraLatDeg(Double.NaN), 1e-9)

        assertEquals(0.0, GlobeMath.wrapLonDeg(0.0), 1e-9)
        assertEquals(-180.0, GlobeMath.wrapLonDeg(180.0), 1e-9)
        assertEquals(-180.0, GlobeMath.wrapLonDeg(-180.0), 1e-9)
        assertEquals(-179.0, GlobeMath.wrapLonDeg(181.0), 1e-9)
        assertEquals(179.0, GlobeMath.wrapLonDeg(-181.0), 1e-9)
        assertTrue(abs(GlobeMath.wrapLonDeg(360.0)) < 1e-9)
        assertEquals(0.0, GlobeMath.wrapLonDeg(Double.POSITIVE_INFINITY), 1e-9)

        val rGround = GlobeMath.altitudeMetersToGlobeRadius(0.0)
        val rCruise = GlobeMath.altitudeMetersToGlobeRadius(11_000.0)
        assertTrue("Ground radius should clear unit sphere: $rGround", rGround > 1.0f)
        assertTrue("Cruise radius ($rCruise) should exceed ground ($rGround)", rCruise > rGround + 0.02f)
    }
}
