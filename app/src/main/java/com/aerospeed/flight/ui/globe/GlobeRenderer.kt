package com.aerospeed.flight.ui.globe

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import com.aerospeed.flight.data.Airport
import com.aerospeed.flight.data.TrackPoint
import com.aerospeed.flight.service.DiagnosticsLogger
import com.aerospeed.flight.service.TelemetryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Immutable snapshot of app & flight state consumed by [GlobeRenderer] on the GL thread.
 */
data class GlobeRenderSnapshot(
    val showTerminator: Boolean,
    val hasGlobePack: Boolean,
    val globePackRevision: Int,
    val assetsRevision: Int,
    val subsolarEpochMs: Long,
    val routeArc: List<Pair<Double, Double>>,
    val liveTrail: List<TrackPoint>,
    val savedTrack: List<TrackPoint>,
    val isViewingSaved: Boolean,
    val drArc: List<Pair<Double, Double>>,
    val isEstimated: Boolean,
    val hasAircraftFix: Boolean,
    val aircraftLat: Double,
    val aircraftLon: Double,
    val aircraftAltM: Double,
    val depAirport: Airport?,
    val arrAirport: Airport?,
    val accentArgb: Int,
    val amberArgb: Int,
    val greenArgb: Int,
    val redArgb: Int
)

/**
 * Native OpenGL ES 3.0 3D Globe renderer:
 * - UV sphere (`GlobeMath.generateUvSphere(96, 192)`) with vertex elevation displacement & fragment
 *   finite-difference relief normal perturbation when the NASA/GEBCO/Black Marble pack is installed.
 * - Sleek procedural deep-navy ocean + 15° graticule + Natural Earth vector fallback before download.
 * - Elevated 3D great-circle route arc, altitude-elevated flight track, dead-reckoning dashed arc,
 *   and crisp circular markers.
 */
class GlobeRenderer(
    initialLatDeg: Double = 22.0,
    initialLonDeg: Double = 77.1,
    initialDistance: Float = 2.55f,
    private val onRequestRender: () -> Unit,
    private val onCameraUpdated: ((Double, Double, Float) -> Unit)? = null
) : GLSurfaceView.Renderer {

    companion object {
        const val MIN_CAM_DIST = 1.35f
        const val MAX_CAM_DIST = 4.20f
        private const val ELEV_DISPLACEMENT_SCALE = 0.028f
        private const val FIELD_OF_VIEW_DEG = 42f
        private const val COASTLINE_RADIUS_NO_PACK = 1.006f
        private const val COASTLINE_RADIUS_WITH_PACK = 1.016f
        private const val BORDER_RADIUS_NO_PACK = 1.007f
        private const val BORDER_RADIUS_WITH_PACK = 1.017f
        private const val ROUTE_PEAK_LIFT = 0.045f
    }

    private data class DecodedGlobePack(
        val revision: Int,
        val day: Bitmap,
        val elev: Bitmap,
        val night: Bitmap
    ) {
        fun recycleAll() {
            if (!day.isRecycled) day.recycle()
            if (!elev.isRecycled) elev.recycle()
            if (!night.isRecycled) night.recycle()
        }
    }

    private data class VectorGeometryData(
        val assetsRevision: Int,
        val hasPack: Boolean,
        val coastlines: FloatArray,
        val borders: FloatArray
    )

    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var textureDecodeJob: Job? = null
    private var vectorBuildJob: Job? = null

    private val snapshotRef = AtomicReference<GlobeRenderSnapshot?>(null)
    private val pendingPackRef = AtomicReference<DecodedGlobePack?>(null)
    private val pendingVectorRef = AtomicReference<VectorGeometryData?>(null)

    private val camLock = Any()
    private var camLatDeg: Double = GlobeMath.clampCameraLatDeg(initialLatDeg)
    private var camLonDeg: Double = GlobeMath.wrapLonDeg(initialLonDeg)
    private var camDistance: Float = initialDistance.coerceIn(MIN_CAM_DIST, MAX_CAM_DIST)
    @Volatile private var viewportWidth: Int = 1080
    @Volatile private var viewportHeight: Int = 1920

    // GL handles (strictly touched on GL thread; reset in onSurfaceCreated)
    private var globeProgram = 0
    private var lineProgram = 0
    private var sphereVbo = 0
    private var sphereIbo = 0
    private var sphereIndexCount = 0
    private var coastlineVbo = 0
    private var coastlineVertexCount = 0
    private var borderVbo = 0
    private var borderVertexCount = 0
    private var dynamicLineVbo = 0

    private var dayTexId = 0
    private var elevTexId = 0
    private var nightTexId = 0
    private var maxTexSize = 2048

    private var texturesUploaded = false
    private var uploadedPackRevision = -1
    private var requestedPackRevision = -1

    private var uploadedVectorRevision = -1
    private var uploadedVectorHasPack: Boolean? = null
    private var requestedVectorRevision = -1
    private var requestedVectorHasPack: Boolean? = null

    // Uniform locations (globe)
    private var uGlobeMvp = -1
    private var uGlobeHasPack = -1
    private var uGlobeElevScale = -1
    private var uGlobeShowTerminator = -1
    private var uGlobeSunDir = -1
    private var uGlobeCamPos = -1
    private var uGlobeDayTex = -1
    private var uGlobeElevTex = -1
    private var uGlobeNightTex = -1

    // Uniform locations (line/point)
    private var uLineMvp = -1
    private var uLineColor = -1
    private var uLinePointSize = -1
    private var uLineIsPoint = -1

    // Reusable matrices & scratch arrays (zero per-frame allocations on GL thread)
    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val eyePos = FloatArray(3)
    private val pointScratch = FloatArray(3)
    private val colorScratch = FloatArray(4)

    fun updateState(snapshot: GlobeRenderSnapshot) {
        snapshotRef.set(snapshot)
        onRequestRender()
    }

    fun panByPixels(dx: Float, dy: Float) {
        if (!dx.isFinite() || !dy.isFinite()) return
        val w = viewportWidth.coerceAtLeast(1).toFloat()
        val h = viewportHeight.coerceAtLeast(1).toFloat()
        val lat: Double
        val lon: Double
        val dist: Float
        synchronized(camLock) {
            val scale = ((camDistance - 1.0f) / 1.8f).coerceIn(0.14f, 2.0f)
            val degPerScreen = 115.0 * scale
            camLonDeg = GlobeMath.wrapLonDeg(camLonDeg - (dx / w) * degPerScreen)
            camLatDeg = GlobeMath.clampCameraLatDeg(camLatDeg + (dy / h) * degPerScreen * (h / w).coerceIn(0.6f, 1.6f))
            lat = camLatDeg
            lon = camLonDeg
            dist = camDistance
        }
        onCameraUpdated?.invoke(lat, lon, dist)
        onRequestRender()
    }

    fun zoomByFactor(scaleFactor: Float) {
        if (!scaleFactor.isFinite() || scaleFactor <= 0.01f) return
        val lat: Double
        val lon: Double
        val dist: Float
        synchronized(camLock) {
            camDistance = (camDistance / scaleFactor).coerceIn(MIN_CAM_DIST, MAX_CAM_DIST)
            lat = camLatDeg
            lon = camLonDeg
            dist = camDistance
        }
        onCameraUpdated?.invoke(lat, lon, dist)
        onRequestRender()
    }

    fun zoomStep(delta: Float) {
        if (!delta.isFinite() || delta == 0f) return
        val factor = if (delta > 0f) 1.28f else (1f / 1.28f)
        zoomByFactor(factor)
    }

    fun centerOn(latDeg: Double, lonDeg: Double) {
        val lat: Double
        val lon: Double
        val dist: Float
        synchronized(camLock) {
            camLatDeg = GlobeMath.clampCameraLatDeg(latDeg)
            camLonDeg = GlobeMath.wrapLonDeg(lonDeg)
            lat = camLatDeg
            lon = camLonDeg
            dist = camDistance
        }
        onCameraUpdated?.invoke(lat, lon, dist)
        onRequestRender()
    }

    fun fitRoute(depLat: Double, depLon: Double, arrLat: Double, arrLon: Double) {
        fitPoints(listOf(depLat to depLon, arrLat to arrLon))
    }

    fun fitPoints(points: List<Pair<Double, Double>>) {
        if (points.isEmpty()) return
        if (points.size == 1) {
            val (lat, lon) = points[0]
            val cLat: Double
            val cLon: Double
            val dist: Float
            synchronized(camLock) {
                camLatDeg = GlobeMath.clampCameraLatDeg(lat)
                camLonDeg = GlobeMath.wrapLonDeg(lon)
                camDistance = 1.95f.coerceIn(MIN_CAM_DIST, MAX_CAM_DIST)
                cLat = camLatDeg
                cLon = camLonDeg
                dist = camDistance
            }
            onCameraUpdated?.invoke(cLat, cLon, dist)
            onRequestRender()
            return
        }

        // Antimeridian-safe spherical centroid via unit-vector average
        var sx = 0.0
        var sy = 0.0
        var sz = 0.0
        val tmp = FloatArray(3)
        for ((lat, lon) in points) {
            GlobeMath.latLonToSphere(lat, lon, 1f, tmp, 0)
            sx += tmp[0]
            sy += tmp[1]
            sz += tmp[2]
        }
        val mag = sqrt(sx * sx + sy * sy + sz * sz)
        val midX: Double
        val midY: Double
        val midZ: Double
        if (mag > 1e-6) {
            midX = sx / mag
            midY = sy / mag
            midZ = sz / mag
        } else {
            GlobeMath.latLonToSphere(points[0].first, points[0].second, 1f, tmp, 0)
            midX = tmp[0].toDouble()
            midY = tmp[1].toDouble()
            midZ = tmp[2].toDouble()
        }

        val midLatDeg = Math.toDegrees(atan2(midY, sqrt(midX * midX + midZ * midZ)))
        val midLonDeg = Math.toDegrees(atan2(midX, midZ))

        var maxAngleRad = 0.0
        for ((lat, lon) in points) {
            GlobeMath.latLonToSphere(lat, lon, 1f, tmp, 0)
            val dot = (midX * tmp[0] + midY * tmp[1] + midZ * tmp[2]).coerceIn(-1.0, 1.0)
            val ang = acos(dot)
            if (ang > maxAngleRad) maxAngleRad = ang
        }

        val desiredDist = (1.35f + (maxAngleRad.toFloat() * 1.65f)).coerceIn(1.55f, 3.85f)
        val cLat: Double
        val cLon: Double
        val dist: Float
        synchronized(camLock) {
            camLatDeg = GlobeMath.clampCameraLatDeg(midLatDeg)
            camLonDeg = GlobeMath.wrapLonDeg(midLonDeg)
            camDistance = desiredDist
            cLat = camLatDeg
            cLon = camLonDeg
            dist = camDistance
        }
        onCameraUpdated?.invoke(cLat, cLon, dist)
        onRequestRender()
    }

    fun release() {
        textureDecodeJob?.cancel()
        vectorBuildJob?.cancel()
        pendingPackRef.getAndSet(null)?.recycleAll()
        pendingVectorRef.set(null)
        loaderScope.cancel()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // Reset all GL handles cleanly for fresh or recreated EGL contexts
        globeProgram = 0
        lineProgram = 0
        sphereVbo = 0
        sphereIbo = 0
        sphereIndexCount = 0
        coastlineVbo = 0
        coastlineVertexCount = 0
        borderVbo = 0
        borderVertexCount = 0
        dynamicLineVbo = 0
        dayTexId = 0
        elevTexId = 0
        nightTexId = 0
        texturesUploaded = false
        uploadedPackRevision = -1
        requestedPackRevision = -1
        uploadedVectorRevision = -1
        uploadedVectorHasPack = null
        requestedVectorRevision = -1
        requestedVectorHasPack = null

        GLES30.glClearColor(0.016f, 0.032f, 0.068f, 1.0f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        val maxTexArr = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTexArr, 0)
        maxTexSize = if (maxTexArr[0] > 0) maxTexArr[0] else 2048

        globeProgram = GlobeShaders.linkProgram(
            GlobeShaders.GLOBE_VERTEX_SHADER,
            GlobeShaders.GLOBE_FRAGMENT_SHADER,
            "globe"
        )
        lineProgram = GlobeShaders.linkProgram(
            GlobeShaders.LINE_VERTEX_SHADER,
            GlobeShaders.LINE_FRAGMENT_SHADER,
            "line"
        )

        if (globeProgram != 0) {
            uGlobeMvp = GLES30.glGetUniformLocation(globeProgram, "uMvp")
            uGlobeHasPack = GLES30.glGetUniformLocation(globeProgram, "uHasPack")
            uGlobeElevScale = GLES30.glGetUniformLocation(globeProgram, "uElevScale")
            uGlobeShowTerminator = GLES30.glGetUniformLocation(globeProgram, "uShowTerminator")
            uGlobeSunDir = GLES30.glGetUniformLocation(globeProgram, "uSunDir")
            uGlobeCamPos = GLES30.glGetUniformLocation(globeProgram, "uCamPos")
            uGlobeDayTex = GLES30.glGetUniformLocation(globeProgram, "uDayTex")
            uGlobeElevTex = GLES30.glGetUniformLocation(globeProgram, "uElevTex")
            uGlobeNightTex = GLES30.glGetUniformLocation(globeProgram, "uNightTex")
        }
        if (lineProgram != 0) {
            uLineMvp = GLES30.glGetUniformLocation(lineProgram, "uMvp")
            uLineColor = GLES30.glGetUniformLocation(lineProgram, "uColor")
            uLinePointSize = GLES30.glGetUniformLocation(lineProgram, "uPointSize")
            uLineIsPoint = GLES30.glGetUniformLocation(lineProgram, "uIsPoint")
        }

        uploadSphereMesh()

        val dynBuf = IntArray(1)
        GLES30.glGenBuffers(1, dynBuf, 0)
        dynamicLineVbo = dynBuf[0]

        val texIds = IntArray(3)
        GLES30.glGenTextures(3, texIds, 0)
        dayTexId = texIds[0]
        elevTexId = texIds[1]
        nightTexId = texIds[2]
        configureTextureParams(dayTexId)
        configureTextureParams(elevTexId)
        configureTextureParams(nightTexId)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        viewportWidth = safeW
        viewportHeight = safeH
        GLES30.glViewport(0, 0, safeW, safeH)
        val aspect = safeW.toFloat() / safeH.toFloat()
        Matrix.perspectiveM(projMatrix, 0, FIELD_OF_VIEW_DEG, aspect, 0.1f, 20.0f)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (globeProgram == 0 || lineProgram == 0 || sphereVbo == 0 || sphereIbo == 0) return

        val snap = snapshotRef.get()
        processPendingResources(snap)

        val lat: Double
        val lon: Double
        val dist: Float
        synchronized(camLock) {
            lat = camLatDeg
            lon = camLonDeg
            dist = camDistance
        }

        GlobeMath.latLonToSphere(lat, lon, dist, eyePos, 0)
        Matrix.setLookAtM(
            viewMatrix, 0,
            eyePos[0], eyePos[1], eyePos[2],
            0f, 0f, 0f,
            0f, 1f, 0f
        )
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, viewMatrix, 0)

        val packActive = (snap?.hasGlobePack == true) && texturesUploaded
        val showTerminator = snap?.showTerminator ?: true
        val sunDir = GlobeMath.subsolarUnitVector(snap?.subsolarEpochMs ?: System.currentTimeMillis())

        // 1. Draw Earth sphere
        drawSphere(packActive, showTerminator, sunDir)

        // 2. Draw 3D vector overlays (coastlines, borders, route, tracks, DR arc, markers)
        drawOverlays(snap, packActive)
    }

    private fun processPendingResources(snap: GlobeRenderSnapshot?) {
        if (snap == null) return

        // Handle Globe Pack textures
        if (!snap.hasGlobePack) {
            texturesUploaded = false
            uploadedPackRevision = -1
            requestedPackRevision = -1
            pendingPackRef.getAndSet(null)?.recycleAll()
        } else {
            val decoded = pendingPackRef.getAndSet(null)
            if (decoded != null) {
                try {
                    if (decoded.revision == snap.globePackRevision) {
                        uploadTextureBitmap(dayTexId, decoded.day)
                        uploadTextureBitmap(elevTexId, decoded.elev)
                        uploadTextureBitmap(nightTexId, decoded.night)
                        texturesUploaded = true
                        uploadedPackRevision = decoded.revision
                    }
                } finally {
                    decoded.recycleAll()
                }
            }
            if ((!texturesUploaded || uploadedPackRevision != snap.globePackRevision) &&
                requestedPackRevision != snap.globePackRevision
            ) {
                requestedPackRevision = snap.globePackRevision
                scheduleGlobeTextureDecode(snap.globePackRevision, maxTexSize)
            }
        }

        // Handle Natural Earth coastline & border VBOs
        val pendingVec = pendingVectorRef.getAndSet(null)
        if (pendingVec != null) {
            uploadVectorVbos(pendingVec)
        }
        val needVectorRebuild =
            (uploadedVectorRevision != snap.assetsRevision || uploadedVectorHasPack != snap.hasGlobePack) &&
                (requestedVectorRevision != snap.assetsRevision || requestedVectorHasPack != snap.hasGlobePack)
        if (needVectorRebuild) {
            requestedVectorRevision = snap.assetsRevision
            requestedVectorHasPack = snap.hasGlobePack
            scheduleVectorRebuild(snap.assetsRevision, snap.hasGlobePack)
        }
    }

    private fun scheduleGlobeTextureDecode(revision: Int, maxGlTex: Int) {
        textureDecodeJob?.cancel()
        textureDecodeJob = loaderScope.launch {
            val targetW = min(4096, maxGlTex).coerceAtLeast(512)
            val targetH = min(2048, maxGlTex / 2).coerceAtLeast(256)
            val maps = TelemetryStore.maps
            val dayBmp = decodeScaledBitmap(maps.globeDayFile, targetW, targetH)
            val elevBmp = if (dayBmp != null && isActive) decodeScaledBitmap(maps.globeElevFile, targetW, targetH) else null
            val nightBmp = if (elevBmp != null && isActive) decodeScaledBitmap(maps.globeNightFile, targetW, targetH) else null

            if (dayBmp != null && elevBmp != null && nightBmp != null && isActive) {
                val pack = DecodedGlobePack(revision, dayBmp, elevBmp, nightBmp)
                pendingPackRef.getAndSet(pack)?.recycleAll()
                onRequestRender()
            } else {
                dayBmp?.takeIf { !it.isRecycled }?.recycle()
                elevBmp?.takeIf { !it.isRecycled }?.recycle()
                nightBmp?.takeIf { !it.isRecycled }?.recycle()
            }
        }
    }

    private fun decodeScaledBitmap(file: File, maxW: Int, maxH: Int): Bitmap? {
        if (!file.exists() || file.length() <= 0L) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while ((bounds.outWidth / (sample * 2)) >= maxW && (bounds.outHeight / (sample * 2)) >= maxH) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            if (decoded.width > maxW || decoded.height > maxH) {
                val scaled = Bitmap.createScaledBitmap(decoded, maxW, maxH, true)
                if (scaled !== decoded) decoded.recycle()
                scaled
            } else {
                decoded
            }
        } catch (e: OutOfMemoryError) {
            DiagnosticsLogger.log("GLOBE", "OOM decoding ${file.name}: ${e.message}")
            null
        } catch (e: Exception) {
            DiagnosticsLogger.log("GLOBE", "Error decoding ${file.name}: ${e.message}")
            null
        }
    }

    private fun scheduleVectorRebuild(assetsRevision: Int, hasPack: Boolean) {
        vectorBuildJob?.cancel()
        vectorBuildJob = loaderScope.launch {
            val landPolys = TelemetryStore.assets.activeLandPolygons
            val borderLines = TelemetryStore.assets.hdBorderLines
            val coastRadius = if (hasPack) COASTLINE_RADIUS_WITH_PACK else COASTLINE_RADIUS_NO_PACK
            val borderRadius = if (hasPack) BORDER_RADIUS_WITH_PACK else BORDER_RADIUS_NO_PACK

            val coastChunks = ArrayList<FloatArray>(landPolys.size)
            var totalCoastFloats = 0
            for (ring in landPolys) {
                if (!isActive) return@launch
                val segs = GlobeMath.buildLineSegmentsFromFlatLonLat(ring, coastRadius, closed = true)
                if (segs.isNotEmpty()) {
                    coastChunks.add(segs)
                    totalCoastFloats += segs.size
                }
            }
            val combinedCoast = FloatArray(totalCoastFloats)
            var offset = 0
            for (chunk in coastChunks) {
                System.arraycopy(chunk, 0, combinedCoast, offset, chunk.size)
                offset += chunk.size
            }

            val borderChunks = ArrayList<FloatArray>(borderLines.size)
            var totalBorderFloats = 0
            for (line in borderLines) {
                if (!isActive) return@launch
                val segs = GlobeMath.buildLineSegmentsFromFlatLonLat(line, borderRadius, closed = false)
                if (segs.isNotEmpty()) {
                    borderChunks.add(segs)
                    totalBorderFloats += segs.size
                }
            }
            val combinedBorders = FloatArray(totalBorderFloats)
            offset = 0
            for (chunk in borderChunks) {
                System.arraycopy(chunk, 0, combinedBorders, offset, chunk.size)
                offset += chunk.size
            }

            if (isActive) {
                pendingVectorRef.set(
                    VectorGeometryData(
                        assetsRevision = assetsRevision,
                        hasPack = hasPack,
                        coastlines = combinedCoast,
                        borders = combinedBorders
                    )
                )
                onRequestRender()
            }
        }
    }

    private fun uploadSphereMesh() {
        val mesh = GlobeMath.generateUvSphere(96, 192)
        sphereIndexCount = mesh.indices.size

        val vBuf = ByteBuffer.allocateDirect(mesh.vertices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(mesh.vertices)
        vBuf.position(0)

        val iBuf = ByteBuffer.allocateDirect(mesh.indices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asIntBuffer()
            .put(mesh.indices)
        iBuf.position(0)

        val buffers = IntArray(2)
        GLES30.glGenBuffers(2, buffers, 0)
        sphereVbo = buffers[0]
        sphereIbo = buffers[1]

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, sphereVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.vertices.size * 4, vBuf, GLES30.GL_STATIC_DRAW)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, sphereIbo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 4, iBuf, GLES30.GL_STATIC_DRAW)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun uploadVectorVbos(data: VectorGeometryData) {
        if (coastlineVbo == 0) {
            val ids = IntArray(2)
            GLES30.glGenBuffers(2, ids, 0)
            coastlineVbo = ids[0]
            borderVbo = ids[1]
        }

        coastlineVertexCount = data.coastlines.size / 3
        if (data.coastlines.isNotEmpty()) {
            val buf = floatArrayToDirectBuffer(data.coastlines)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, coastlineVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.coastlines.size * 4, buf, GLES30.GL_STATIC_DRAW)
        }

        borderVertexCount = data.borders.size / 3
        if (data.borders.isNotEmpty()) {
            val buf = floatArrayToDirectBuffer(data.borders)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, borderVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.borders.size * 4, buf, GLES30.GL_STATIC_DRAW)
        }

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        uploadedVectorRevision = data.assetsRevision
        uploadedVectorHasPack = data.hasPack
    }

    private fun configureTextureParams(texId: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun uploadTextureBitmap(texId: Int, bitmap: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun drawSphere(packActive: Boolean, showTerminator: Boolean, sunDir: FloatArray) {
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_BACK)

        GLES30.glUseProgram(globeProgram)
        GLES30.glUniformMatrix4fv(uGlobeMvp, 1, false, mvpMatrix, 0)
        GLES30.glUniform1i(uGlobeHasPack, if (packActive) 1 else 0)
        GLES30.glUniform1f(uGlobeElevScale, ELEV_DISPLACEMENT_SCALE)
        GLES30.glUniform1i(uGlobeShowTerminator, if (showTerminator) 1 else 0)
        GLES30.glUniform3f(uGlobeSunDir, sunDir[0], sunDir[1], sunDir[2])
        GLES30.glUniform3f(uGlobeCamPos, eyePos[0], eyePos[1], eyePos[2])

        if (packActive) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, dayTexId)
            GLES30.glUniform1i(uGlobeDayTex, 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, elevTexId)
            GLES30.glUniform1i(uGlobeElevTex, 1)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, nightTexId)
            GLES30.glUniform1i(uGlobeNightTex, 2)
        }

        val strideBytes = GlobeMath.VERTEX_STRIDE_FLOATS * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, sphereVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, strideBytes, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, strideBytes, 3 * 4)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, sphereIbo)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, sphereIndexCount, GLES30.GL_UNSIGNED_INT, 0)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
    }

    private fun drawOverlays(snap: GlobeRenderSnapshot?, packActive: Boolean) {
        GLES30.glUseProgram(lineProgram)
        GLES30.glUniformMatrix4fv(uLineMvp, 1, false, mvpMatrix, 0)
        GLES30.glUniform1f(uLinePointSize, 1f)
        GLES30.glUniform1i(uLineIsPoint, 0)

        // 1. Natural Earth coastlines
        if (coastlineVbo != 0 && coastlineVertexCount >= 2) {
            GLES30.glLineWidth(if (packActive) 1.4f else 2.0f)
            if (packActive) {
                GLES30.glUniform4f(uLineColor, 0.72f, 0.88f, 1.0f, 0.28f)
            } else {
                GLES30.glUniform4f(uLineColor, 0.30f, 0.76f, 0.94f, 0.82f)
            }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, coastlineVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, coastlineVertexCount)
            GLES30.glDisableVertexAttribArray(0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        }

        // 2. Natural Earth country borders (when 50m HD pack is installed)
        if (borderVbo != 0 && borderVertexCount >= 2) {
            GLES30.glLineWidth(1.2f)
            if (packActive) {
                GLES30.glUniform4f(uLineColor, 0.86f, 0.92f, 1.0f, 0.26f)
            } else {
                GLES30.glUniform4f(uLineColor, 0.45f, 0.64f, 0.80f, 0.45f)
            }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, borderVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, borderVertexCount)
            GLES30.glDisableVertexAttribArray(0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        }

        if (snap == null || dynamicLineVbo == 0) return

        val baseOverlayR = if (packActive) 1.018f else 1.010f

        // 3. Elevated 3D great-circle route arc
        if (snap.routeArc.size >= 2) {
            val n = snap.routeArc.size
            val verts = FloatArray(n * 3)
            for (i in 0 until n) {
                val (lat, lon) = snap.routeArc[i]
                val t = i.toFloat() / (n - 1).toFloat()
                val r = baseOverlayR + sin(PI * t).toFloat() * ROUTE_PEAK_LIFT
                GlobeMath.latLonToSphere(lat, lon, r, verts, i * 3)
            }
            argbToRgba(snap.amberArgb, 0.92f, colorScratch)
            drawDynamicPrimitives(verts, GLES30.GL_LINE_STRIP, lineWidth = 4.0f, pointSize = 1f, isPoint = false)
        }

        // 4. Saved flight replay track OR live recorded flight trail (altitude-elevated)
        val activeTrack = if (snap.isViewingSaved) snap.savedTrack else snap.liveTrail
        if (activeTrack.size >= 2) {
            val verts = FloatArray(activeTrack.size * 3)
            for (i in activeTrack.indices) {
                val pt = activeTrack[i]
                val r = max(baseOverlayR, GlobeMath.altitudeMetersToGlobeRadius(pt.mslAltM))
                GlobeMath.latLonToSphere(pt.lat, pt.lon, r, verts, i * 3)
            }
            argbToRgba(snap.accentArgb, 0.95f, colorScratch)
            drawDynamicPrimitives(verts, GLES30.GL_LINE_STRIP, lineWidth = 5.0f, pointSize = 1f, isPoint = false)
        }

        // 5. Dead-reckoning dashed amber projection arc + anchor point
        if (!snap.isViewingSaved && snap.isEstimated && snap.drArc.size >= 2) {
            val drBaseR = max(baseOverlayR + 0.004f, GlobeMath.altitudeMetersToGlobeRadius(snap.aircraftAltM))
            val segPairs = (snap.drArc.size - 1 + 1) / 2
            val dashedVerts = FloatArray(segPairs * 6)
            var cursor = 0
            var i = 0
            while (i < snap.drArc.size - 1) {
                val (lat0, lon0) = snap.drArc[i]
                val (lat1, lon1) = snap.drArc[i + 1]
                GlobeMath.latLonToSphere(lat0, lon0, drBaseR, dashedVerts, cursor)
                cursor += 3
                GlobeMath.latLonToSphere(lat1, lon1, drBaseR, dashedVerts, cursor)
                cursor += 3
                i += 2
            }
            if (cursor >= 6) {
                argbToRgba(snap.amberArgb, 0.95f, colorScratch)
                drawDynamicPrimitives(
                    dashedVerts.copyOf(cursor),
                    GLES30.GL_LINES,
                    lineWidth = 4.2f,
                    pointSize = 1f,
                    isPoint = false
                )
            }
            // Anchor dot at last real GPS fix
            val anchor = snap.drArc.first()
            GlobeMath.latLonToSphere(anchor.first, anchor.second, drBaseR + 0.003f, pointScratch, 0)
            argbToRgba(snap.accentArgb, 1.0f, colorScratch)
            drawDynamicPrimitives(pointScratch, GLES30.GL_POINTS, lineWidth = 1f, pointSize = 16f, isPoint = true)
        }

        // 6. Departure & Arrival airport pins
        val pinRadius = baseOverlayR + 0.004f
        snap.depAirport?.let { dep ->
            GlobeMath.latLonToSphere(dep.lat, dep.lon, pinRadius, pointScratch, 0)
            argbToRgba(snap.amberArgb, 1.0f, colorScratch)
            drawDynamicPrimitives(pointScratch, GLES30.GL_POINTS, lineWidth = 1f, pointSize = 20f, isPoint = true)
        }
        snap.arrAirport?.let { arr ->
            if (arr.code != snap.depAirport?.code) {
                GlobeMath.latLonToSphere(arr.lat, arr.lon, pinRadius, pointScratch, 0)
                argbToRgba(snap.amberArgb, 1.0f, colorScratch)
                drawDynamicPrimitives(pointScratch, GLES30.GL_POINTS, lineWidth = 1f, pointSize = 20f, isPoint = true)
            }
        }

        // 7. Saved flight start/end markers OR live aircraft marker
        if (snap.isViewingSaved) {
            if (snap.savedTrack.isNotEmpty()) {
                val first = snap.savedTrack.first()
                val rFirst = max(pinRadius, GlobeMath.altitudeMetersToGlobeRadius(first.mslAltM) + 0.003f)
                GlobeMath.latLonToSphere(first.lat, first.lon, rFirst, pointScratch, 0)
                argbToRgba(snap.greenArgb, 1.0f, colorScratch)
                drawDynamicPrimitives(pointScratch, GLES30.GL_POINTS, lineWidth = 1f, pointSize = 22f, isPoint = true)

                if (snap.savedTrack.size >= 2) {
                    val last = snap.savedTrack.last()
                    val rLast = max(pinRadius, GlobeMath.altitudeMetersToGlobeRadius(last.mslAltM) + 0.003f)
                    GlobeMath.latLonToSphere(last.lat, last.lon, rLast, pointScratch, 0)
                    argbToRgba(snap.redArgb, 1.0f, colorScratch)
                    drawDynamicPrimitives(pointScratch, GLES30.GL_POINTS, lineWidth = 1f, pointSize = 22f, isPoint = true)
                }
            }
        } else if (snap.hasAircraftFix) {
            val acRadius = max(pinRadius + 0.004f, GlobeMath.altitudeMetersToGlobeRadius(snap.aircraftAltM) + 0.005f)
            GlobeMath.latLonToSphere(snap.aircraftLat, snap.aircraftLon, acRadius, pointScratch, 0)
            // Outer halo
            val markerArgb = if (snap.isEstimated) snap.amberArgb else snap.accentArgb
            argbToRgba(markerArgb, 0.35f, colorScratch)
            drawDynamicPrimitives(pointScratch, GLES30.GL_POINTS, lineWidth = 1f, pointSize = 40f, isPoint = true)
            // Core aircraft dot
            argbToRgba(if (snap.isEstimated) snap.amberArgb else snap.greenArgb, 1.0f, colorScratch)
            drawDynamicPrimitives(pointScratch, GLES30.GL_POINTS, lineWidth = 1f, pointSize = 22f, isPoint = true)
        }
    }

    private fun drawDynamicPrimitives(
        verts: FloatArray,
        mode: Int,
        lineWidth: Float,
        pointSize: Float,
        isPoint: Boolean
    ) {
        if (verts.size < 3) return
        val buf = floatArrayToDirectBuffer(verts)
        GLES30.glLineWidth(lineWidth)
        GLES30.glUniform1f(uLinePointSize, pointSize)
        GLES30.glUniform1i(uLineIsPoint, if (isPoint) 1 else 0)
        GLES30.glUniform4f(uLineColor, colorScratch[0], colorScratch[1], colorScratch[2], colorScratch[3])

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, dynamicLineVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, buf, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawArrays(mode, 0, verts.size / 3)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun floatArrayToDirectBuffer(arr: FloatArray): FloatBuffer {
        val buf = ByteBuffer.allocateDirect(arr.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(arr)
        buf.position(0)
        return buf
    }

    private fun argbToRgba(argb: Int, alphaOverride: Float, out: FloatArray) {
        out[0] = ((argb ushr 16) and 0xFF) / 255f
        out[1] = ((argb ushr 8) and 0xFF) / 255f
        out[2] = (argb and 0xFF) / 255f
        out[3] = alphaOverride
    }
}
