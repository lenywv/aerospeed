package com.aerospeed.flight.ui.globe

import com.aerospeed.flight.data.AviationMath
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure Kotlin spherical geometry and 3D globe math (zero Android/GLES imports so JVM tests run fast).
 *
 * Coordinate convention (right-handed Y-up unit sphere):
 * - `+Y` = North Pole (`lat = +90°`), `-Y` = South Pole (`lat = -90°`)
 * - `(0, 0, +R)` = Equator at Prime Meridian (`lat = 0°, lon = 0°`), facing a `+Z` camera
 * - `(+R, 0, 0)` = Equator at `90°E` (East is to the right when viewed from `+Z` with `+Y` up)
 * - `(-R, 0, 0)` = Equator at `90°W` (West is to the left)
 * - `(0, 0, -R)` = Equator at antimeridian (`lon = ±180°`)
 *
 * Equirectangular UV convention (matches NASA Blue Marble / GEBCO / Black Marble without mirroring):
 * - `u = (lonDeg + 180) / 360` in `[0, 1]` (`0` at `-180°`, `0.5` at `0°`, `1` at `+180°`)
 * - `v = (90 - latDeg) / 180` in `[0, 1]` (`0` at North Pole top of JPEG, `1` at South Pole bottom)
 */
object GlobeMath {

    /** Floats per interleaved sphere vertex: x, y, z, u, v (unit-sphere normal == (x, y, z)). */
    const val VERTEX_STRIDE_FLOATS = 5

    private const val BASE_ALTITUDE_CLEARANCE_RADIUS = 1.004f
    private const val ALTITUDE_SCALE_METERS = 300_000f

    data class SphereMesh(
        val vertices: FloatArray,
        val indices: IntArray,
        val vertexCount: Int
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SphereMesh) return false
            return vertexCount == other.vertexCount &&
                vertices.contentEquals(other.vertices) &&
                indices.contentEquals(other.indices)
        }

        override fun hashCode(): Int {
            var result = vertices.contentHashCode()
            result = 31 * result + indices.contentHashCode()
            result = 31 * result + vertexCount
            return result
        }
    }

    /**
     * Converts geographic `(latDeg, lonDeg)` to right-handed Y-up Cartesian `(x, y, z)` at [radius]
     * and writes 3 floats into [out] starting at [offset].
     */
    fun latLonToSphere(
        latDeg: Double,
        lonDeg: Double,
        radius: Float = 1f,
        out: FloatArray,
        offset: Int = 0
    ) {
        val safeLat = if (latDeg.isFinite()) latDeg.coerceIn(-90.0, 90.0) else 0.0
        val safeLon = if (lonDeg.isFinite()) lonDeg else 0.0
        val safeR = if (radius.isFinite()) radius.toDouble() else 1.0

        val latRad = Math.toRadians(safeLat)
        val lonRad = Math.toRadians(safeLon)
        val cosLat = cos(latRad)

        out[offset] = (safeR * cosLat * sin(lonRad)).toFloat()
        out[offset + 1] = (safeR * sin(latRad)).toFloat()
        out[offset + 2] = (safeR * cosLat * cos(lonRad)).toFloat()
    }

    /**
     * Returns the astronomical unit sun direction vector `[x, y, z]` in globe space for [epochMs].
     */
    fun subsolarUnitVector(epochMs: Long): FloatArray {
        val (declDeg, subLonDeg) = AviationMath.subsolarPoint(epochMs)
        val out = FloatArray(3)
        latLonToSphere(declDeg, subLonDeg, radius = 1f, out = out, offset = 0)
        return out
    }

    /**
     * Generates a unit UV sphere with interleaved `[x, y, z, u, v]` vertices and outward-facing CCW
     * triangle indices, seam-free across the antimeridian (`±180°`).
     */
    fun generateUvSphere(latSteps: Int = 96, lonSteps: Int = 192): SphereMesh {
        val safeLatSteps = latSteps.coerceAtLeast(4)
        val safeLonSteps = lonSteps.coerceAtLeast(8)

        val rows = safeLatSteps + 1
        val cols = safeLonSteps + 1
        val vertexCount = rows * cols
        val vertices = FloatArray(vertexCount * VERTEX_STRIDE_FLOATS)
        val pos = FloatArray(3)

        var vIdx = 0
        for (r in 0..safeLatSteps) {
            val v = r.toDouble() / safeLatSteps.toDouble()
            val latDeg = 90.0 - v * 180.0
            for (c in 0..safeLonSteps) {
                val u = c.toDouble() / safeLonSteps.toDouble()
                // Force exact -180.0 / +180.0 seam symmetry on first and last columns
                val lonDeg = when (c) {
                    0 -> -180.0
                    safeLonSteps -> 180.0
                    else -> -180.0 + u * 360.0
                }
                latLonToSphere(latDeg, lonDeg, radius = 1f, out = pos, offset = 0)
                // Eliminate tiny IEEE-754 sin(±pi) residual at seam so seam vertices match bit-for-bit
                val x = if (c == 0 || c == safeLonSteps) 0f else pos[0]
                vertices[vIdx++] = x
                vertices[vIdx++] = pos[1]
                vertices[vIdx++] = pos[2]
                vertices[vIdx++] = u.toFloat()
                vertices[vIdx++] = v.toFloat()
            }
        }

        val indices = IntArray(safeLatSteps * safeLonSteps * 6)
        var iIdx = 0
        for (r in 0 until safeLatSteps) {
            val rowStart = r * cols
            val nextRowStart = (r + 1) * cols
            for (c in 0 until safeLonSteps) {
                val i00 = rowStart + c
                val i01 = i00 + 1
                val i10 = nextRowStart + c
                val i11 = i10 + 1

                // Outward-facing CCW triangles: (NW, SW, SE) and (NW, SE, NE)
                indices[iIdx++] = i00
                indices[iIdx++] = i10
                indices[iIdx++] = i11

                indices[iIdx++] = i00
                indices[iIdx++] = i11
                indices[iIdx++] = i01
            }
        }

        return SphereMesh(vertices = vertices, indices = indices, vertexCount = vertexCount)
    }

    /**
     * Converts a polyline of `(latDeg, lonDeg)` pairs into paired 3D line-segment vertices
     * (`[x0,y0,z0, x1,y1,z1, ...]`) suitable for `GL_LINES`.
     */
    fun buildLineSegmentsFromLatLonPairs(
        points: List<Pair<Double, Double>>,
        radius: Float
    ): FloatArray {
        if (points.size < 2) return FloatArray(0)
        val segmentCount = points.size - 1
        val out = FloatArray(segmentCount * 6)
        var cursor = 0
        for (i in 0 until segmentCount) {
            val (lat0, lon0) = points[i]
            val (lat1, lon1) = points[i + 1]
            latLonToSphere(lat0, lon0, radius = radius, out = out, offset = cursor)
            cursor += 3
            latLonToSphere(lat1, lon1, radius = radius, out = out, offset = cursor)
            cursor += 3
        }
        return out
    }

    /**
     * Converts a Natural Earth flat `[lon0, lat0, lon1, lat1, ...]` array into paired 3D line-segment
     * vertices (`[x0,y0,z0, x1,y1,z1, ...]`) suitable for `GL_LINES`.
     */
    fun buildLineSegmentsFromFlatLonLat(
        flatLonLat: FloatArray,
        radius: Float,
        closed: Boolean
    ): FloatArray {
        val pointCount = flatLonLat.size / 2
        if (pointCount < 2) return FloatArray(0)
        val segmentCount = if (closed) pointCount else pointCount - 1
        val out = FloatArray(segmentCount * 6)
        var cursor = 0
        for (i in 0 until segmentCount) {
            val j = (i + 1) % pointCount
            val lon0 = flatLonLat[i * 2].toDouble()
            val lat0 = flatLonLat[i * 2 + 1].toDouble()
            val lon1 = flatLonLat[j * 2].toDouble()
            val lat1 = flatLonLat[j * 2 + 1].toDouble()
            latLonToSphere(lat0, lon0, radius = radius, out = out, offset = cursor)
            cursor += 3
            latLonToSphere(lat1, lon1, radius = radius, out = out, offset = cursor)
            cursor += 3
        }
        return out
    }

    /** Clamps orbit camera latitude to `[-85°, +85°]` to avoid gimbal lock at the poles. */
    fun clampCameraLatDeg(latDeg: Double): Double {
        if (!latDeg.isFinite()) return 0.0
        return latDeg.coerceIn(-85.0, 85.0)
    }

    /** Normalizes any longitude angle to `[-180.0, 180.0)`. */
    fun wrapLonDeg(lonDeg: Double): Double {
        if (!lonDeg.isFinite()) return 0.0
        val wrapped = ((((lonDeg + 180.0) % 360.0) + 360.0) % 360.0) - 180.0
        return if (wrapped >= 180.0) -180.0 else wrapped
    }

    /**
     * Maps altitude in meters to a 3D globe radius above displaced terrain so flight arcs and
     * cruise tracks (~10-12 km) float visibly above mountain relief without clipping.
     */
    fun altitudeMetersToGlobeRadius(altitudeMeters: Double, exaggeration: Float = 1f): Float {
        val safeAltM = if (altitudeMeters.isFinite()) altitudeMeters.coerceIn(0.0, 100_000.0) else 0.0
        val safeExag = if (exaggeration.isFinite()) exaggeration.coerceIn(0f, 10f) else 1f
        return BASE_ALTITUDE_CLEARANCE_RADIUS + (safeAltM.toFloat() / ALTITUDE_SCALE_METERS) * safeExag
    }
}
