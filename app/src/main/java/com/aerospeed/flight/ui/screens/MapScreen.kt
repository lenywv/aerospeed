package com.aerospeed.flight.ui.screens

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.*
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.components.AirportPickerSheet
import com.aerospeed.flight.ui.globe.GlobeController
import com.aerospeed.flight.ui.globe.GlobeRenderSnapshot
import com.aerospeed.flight.ui.globe.GlobeRenderer
import com.aerospeed.flight.ui.globe.GlobeView
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.*

private class ProjectedPoly(
    val coords: FloatArray,
    val minMx: Float,
    val maxMx: Float,
    val minMy: Float,
    val maxMy: Float
)

private fun wrapMercatorX(mx: Double): Double = ((mx % 1.0) + 1.0) % 1.0

private fun precomputeMercatorPolys(rings: List<FloatArray>): List<ProjectedPoly> {
    if (rings.isEmpty()) return emptyList()
    return rings.mapNotNull { ring ->
        if (ring.size < 4) return@mapNotNull null
        val out = FloatArray(ring.size)
        var minMx = Float.POSITIVE_INFINITY
        var maxMx = Float.NEGATIVE_INFINITY
        var minMy = Float.POSITIVE_INFINITY
        var maxMy = Float.NEGATIVE_INFINITY
        var idx = 0
        while (idx < ring.size - 1) {
            val mx = AviationMath.lonToMercatorX(ring[idx].toDouble()).toFloat()
            val my = AviationMath.latToMercatorY(ring[idx + 1].toDouble()).toFloat()
            out[idx] = mx
            out[idx + 1] = my
            if (mx < minMx) minMx = mx
            if (mx > maxMx) maxMx = mx
            if (my < minMy) minMy = my
            if (my > maxMy) maxMy = my
            idx += 2
        }
        ProjectedPoly(out, minMx, maxMx, minMy, maxMy)
    }
}

/**
 * Full-screen true Web Mercator Offline Moving Map:
 * - Density-aware scaling with dynamic minZoom (no awkward blank bands on wide displays)
 * - Unified multi-touch gesture loop (centroid-locked pinch zoom, fling inertia, double-tap zoom in,
 *   2-finger tap zoom out) running in smooth local state
 * - Built-in 110m vector base + optional downloaded 50m HD vector pack & per-layer Dark/Satellite tiles
 *   with bilinear filtering and parent-tile fallback (zero flicker during zoom)
 * - Screen-space label collision culling with subtle dark text halo on Satellite imagery
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(telemetry: TelemetryState) {
    val colors = LocalCockpitColors.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val mapStatus by TelemetryStore.maps.status.collectAsState()
    val tileRevision by TelemetryStore.maps.tileRevision.collectAsState()
    val globePackRevision by TelemetryStore.maps.globePackRevision.collectAsState()
    val assetsRevision by TelemetryStore.assets.assetsRevision.collectAsState()
    val uiState by TelemetryStore.mapUiState.collectAsState()
    val viewingSaved by TelemetryStore.viewingSavedFlight.collectAsState()

    var showDownloadSheet by remember { mutableStateOf(false) }
    var confirmClearGlobePack by remember { mutableStateOf(false) }
    var confirmClearHdPack by remember { mutableStateOf(false) }
    var confirmClearTiles by remember { mutableStateOf(false) }
    var pendingClearTileLayer by remember { mutableStateOf<MapLayerMode?>(null) }
    var routePickerStep by remember { mutableStateOf<String?>(null) }
    var pendingDepAirport by remember { mutableStateOf<Airport?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var lastFittedSavedFlightId by remember { mutableStateOf<Long?>(null) }
    var wasViewingSaved by remember { mutableStateOf(false) }
    var readyDismissed by remember { mutableStateOf(false) }
    var transientToast by remember { mutableStateOf<String?>(null) }
    var lastSeenStatusMessage by remember { mutableStateOf(mapStatus.lastMessage) }

    val savedRouteArc = remember(
        viewingSaved?.flight?.id,
        viewingSaved?.depAirport?.code,
        viewingSaved?.arrAirport?.code
    ) {
        val s = viewingSaved
        if (s?.depAirport != null && s.arrAirport != null && s.depAirport.code != s.arrAirport.code) {
            AviationMath.greatCircleArc(s.depAirport.lat, s.depAirport.lon, s.arrAirport.lat, s.arrAirport.lon, 96)
        } else {
            emptyList()
        }
    }
    val drArc = remember(
        telemetry.isEstimated,
        telemetry.estimatedAnchorLat,
        telemetry.estimatedAnchorLon,
        telemetry.lat,
        telemetry.lon
    ) {
        val aLat = telemetry.estimatedAnchorLat
        val aLon = telemetry.estimatedAnchorLon
        if (telemetry.isEstimated && aLat != null && aLon != null) {
            AviationMath.greatCircleArc(aLat, aLon, telemetry.lat, telemetry.lon, 24)
        } else {
            emptyList()
        }
    }

    val layerMode = uiState.layerMode
    val showTerminator = uiState.showTerminator

    val tileBasePx = 256.0 * density.density.coerceIn(1f, 2.0f)
    val minZoom = if (canvasSize.width > 0) {
        max(1.0, ln(canvasSize.width / tileBasePx) / ln(2.0))
    } else {
        1.2
    }
    val maxZoom = 12.0

    // Local Double-precision camera state driven by Animatables for 60fps gestures & animations
    var localCenterX by remember { mutableDoubleStateOf(uiState.centerX) }
    var localCenterY by remember { mutableDoubleStateOf(uiState.centerY) }
    var localZoom by remember { mutableDoubleStateOf(uiState.zoomLevel) }
    var localFollowPlane by remember { mutableStateOf(uiState.followPlane) }

    val globeController = remember {
        GlobeController(
            initialLatDeg = AviationMath.mercatorYToLat(uiState.centerY),
            initialLonDeg = AviationMath.mercatorXToLon(wrapMercatorX(uiState.centerX))
        )
    }

    LaunchedEffect(layerMode) {
        if (layerMode == MapLayerMode.GLOBE) {
            globeController.centerOn(
                latDeg = AviationMath.mercatorYToLat(localCenterY),
                lonDeg = AviationMath.mercatorXToLon(wrapMercatorX(localCenterX))
            )
        }
    }

    val zoomAnim = remember { Animatable(uiState.zoomLevel.toFloat()) }
    val transitionAnim = remember { Animatable(0f) }
    val flingXAnim = remember { Animatable(0f) }
    val flingYAnim = remember { Animatable(0f) }
    var activeAnimJob by remember { mutableStateOf<Job?>(null) }
    var activeZoomTarget by remember { mutableStateOf<Double?>(null) }

    val currentCanvasSize by rememberUpdatedState(canvasSize)
    val currentTileBasePx by rememberUpdatedState(tileBasePx)
    val currentMinZoom by rememberUpdatedState(minZoom)
    val currentDensity by rememberUpdatedState(density)

    fun syncCameraToStore() {
        val cx = wrapMercatorX(localCenterX)
        val cy = localCenterY.coerceIn(0.05, 0.95)
        val z = localZoom.coerceIn(currentMinZoom, maxZoom)
        val follow = localFollowPlane
        TelemetryStore.updateMapUiState {
            it.copy(
                centerX = cx,
                centerY = cy,
                zoomLevel = z,
                followPlane = follow
            )
        }
    }

    fun cancelActiveAnimations() {
        activeAnimJob?.cancel()
        activeAnimJob = null
        activeZoomTarget = null
    }

    fun animateZoomAnchored(
        delta: Double,
        anchorX: Float,
        anchorY: Float,
        durationMs: Int,
        easing: Easing,
        keepAnchor: Boolean,
        stackOnActiveTarget: Boolean = false
    ) {
        val baseZoom = if (stackOnActiveTarget) activeZoomTarget ?: localZoom else localZoom
        val targetZoom = (baseZoom + delta).coerceIn(currentMinZoom, maxZoom)
        val startZoom = localZoom
        if (abs(targetZoom - startZoom) < 1e-4) return

        val startCx = localCenterX
        val startCy = localCenterY
        val w = currentCanvasSize.width.toDouble()
        val h = currentCanvasSize.height.toDouble()
        val basePx = currentTileBasePx
        val startWorldPx = basePx * 2.0.pow(startZoom)
        val targetMx = startCx + (anchorX - w / 2.0) / startWorldPx
        val targetMy = startCy + (anchorY - h / 2.0) / startWorldPx

        cancelActiveAnimations()
        activeZoomTarget = targetZoom
        val job = scope.launch {
            try {
                zoomAnim.snapTo(startZoom.toFloat())
                zoomAnim.animateTo(
                    targetValue = targetZoom.toFloat(),
                    animationSpec = tween(durationMillis = durationMs, easing = easing)
                ) {
                    val z = value.toDouble()
                    localZoom = z
                    if (keepAnchor && w > 0.0 && h > 0.0) {
                        val curWorldPx = basePx * 2.0.pow(z)
                        localCenterX = wrapMercatorX(targetMx - (anchorX - w / 2.0) / curWorldPx)
                        localCenterY = (targetMy - (anchorY - h / 2.0) / curWorldPx).coerceIn(0.05, 0.95)
                    }
                }
                syncCameraToStore()
            } catch (_: CancellationException) {
                // Superseded by new gesture or animation
            } finally {
                if (activeZoomTarget == targetZoom) activeZoomTarget = null
            }
        }
        activeAnimJob = job
        job.invokeOnCompletion { if (activeAnimJob === job) activeAnimJob = null }
    }

    fun animatePanAndZoom(targetCx: Double, targetCy: Double, targetZoom: Double, durationMs: Int = 360) {
        val startCx = localCenterX
        val startCy = localCenterY
        val startZoom = localZoom
        val clampedZoom = targetZoom.coerceIn(currentMinZoom, maxZoom)
        val clampedCy = targetCy.coerceIn(0.05, 0.95)
        var dx = wrapMercatorX(targetCx) - startCx
        while (dx > 0.5) dx -= 1.0
        while (dx < -0.5) dx += 1.0

        cancelActiveAnimations()
        val job = scope.launch {
            try {
                transitionAnim.snapTo(0f)
                transitionAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing)
                ) {
                    val t = value.toDouble()
                    localCenterX = wrapMercatorX(startCx + dx * t)
                    localCenterY = (startCy + (clampedCy - startCy) * t).coerceIn(0.05, 0.95)
                    localZoom = (startZoom + (clampedZoom - startZoom) * t).coerceIn(currentMinZoom, maxZoom)
                }
                syncCameraToStore()
            } catch (_: CancellationException) {
                // Superseded
            }
        }
        activeAnimJob = job
        job.invokeOnCompletion { if (activeAnimJob === job) activeAnimJob = null }
    }

    fun startFling(vx: Float, vy: Float) {
        val maxVel = 4500f
        val cvx = vx.coerceIn(-maxVel, maxVel)
        val cvy = vy.coerceIn(-maxVel, maxVel)
        val startCx = localCenterX
        val startCy = localCenterY
        val worldPx = currentTileBasePx * 2.0.pow(localZoom)
        val decaySpec = exponentialDecay<Float>(frictionMultiplier = 1.15f)

        cancelActiveAnimations()
        val job = scope.launch {
            try {
                flingXAnim.snapTo(0f)
                flingYAnim.snapTo(0f)
                val jx = launch {
                    flingXAnim.animateDecay(cvx, decaySpec) {
                        localCenterX = wrapMercatorX(startCx - value.toDouble() / worldPx)
                    }
                }
                val jy = launch {
                    flingYAnim.animateDecay(cvy, decaySpec) {
                        localCenterY = (startCy - value.toDouble() / worldPx).coerceIn(0.05, 0.95)
                    }
                }
                jx.join()
                jy.join()
                syncCameraToStore()
            } catch (_: CancellationException) {
                // Superseded by touch down
            }
        }
        activeAnimJob = job
        job.invokeOnCompletion { if (activeAnimJob === job) activeAnimJob = null }
    }

    fun fitLatLonPointsToCamera(points: List<Pair<Double, Double>>, durationMs: Int = 420) {
        val w = currentCanvasSize.width.toDouble()
        val h = currentCanvasSize.height.toDouble()
        if (points.isEmpty() || w <= 0.0 || h <= 0.0) return
        if (points.size == 1) {
            val (lat, lon) = points[0]
            localFollowPlane = false
            animatePanAndZoom(
                targetCx = AviationMath.lonToMercatorX(lon),
                targetCy = AviationMath.latToMercatorY(lat),
                targetZoom = 7.0.coerceIn(currentMinZoom, maxZoom),
                durationMs = durationMs
            )
            return
        }
        val firstMx = AviationMath.lonToMercatorX(points.first().second)
        var prevUnwrapped = firstMx
        var minMx = firstMx
        var maxMx = firstMx
        var minMy = AviationMath.latToMercatorY(points.first().first)
        var maxMy = minMy
        for (i in 1 until points.size) {
            val rawMx = AviationMath.lonToMercatorX(points[i].second)
            var d = rawMx - prevUnwrapped
            while (d > 0.5) d -= 1.0
            while (d < -0.5) d += 1.0
            val unwrapped = prevUnwrapped + d
            prevUnwrapped = unwrapped
            if (unwrapped < minMx) minMx = unwrapped
            if (unwrapped > maxMx) maxMx = unwrapped
            val my = AviationMath.latToMercatorY(points[i].first)
            if (my < minMy) minMy = my
            if (my > maxMy) maxMy = my
        }
        val spanMx = (maxMx - minMx).coerceAtLeast(0.002)
        val spanMy = (maxMy - minMy).coerceAtLeast(0.002)
        val padX = with(currentDensity) { 48.dp.toPx() }.toDouble()
        val padTop = with(currentDensity) { 120.dp.toPx() }.toDouble()
        val padBottom = with(currentDensity) { 128.dp.toPx() }.toDouble()
        val availW = (w - 2.0 * padX).coerceAtLeast(100.0)
        val availH = (h - padTop - padBottom).coerceAtLeast(100.0)
        val fitWorldPx = min(availW / spanMx, availH / spanMy)
        val targetZoom = (ln(fitWorldPx / currentTileBasePx) / ln(2.0)).coerceIn(currentMinZoom, maxZoom)
        val targetWorldPx = currentTileBasePx * 2.0.pow(targetZoom)
        val midMx = wrapMercatorX((minMx + maxMx) / 2.0)
        val midMy = ((minMy + maxMy) / 2.0 + (padBottom - padTop) / (2.0 * targetWorldPx))
            .coerceIn(0.05, 0.95)
        localFollowPlane = false
        animatePanAndZoom(midMx, midMy, targetZoom, durationMs = durationMs)
    }

    fun triggerViewportDownload(layer: MapLayerMode) {
        val w = currentCanvasSize.width.toDouble().coerceAtLeast(360.0)
        val h = currentCanvasSize.height.toDouble().coerceAtLeast(640.0)
        val worldPx = currentTileBasePx * 2.0.pow(localZoom)
        val centerLat = AviationMath.mercatorYToLat(localCenterY)
        val centerLon = AviationMath.mercatorXToLon(wrapMercatorX(localCenterX))
        val halfMy = (h / 2.0) / worldPx
        val topLat = AviationMath.mercatorYToLat((localCenterY - halfMy).coerceIn(0.0, 1.0))
        val botLat = AviationMath.mercatorYToLat((localCenterY + halfMy).coerceIn(0.0, 1.0))
        val spanLatDeg = abs(topLat - botLat).coerceIn(0.5, 160.0)
        val spanLonDeg = ((w / worldPx) * 360.0).coerceIn(0.5, 360.0)
        TelemetryStore.updateMapUiState { it.copy(layerMode = layer) }
        TelemetryStore.maps.startViewportDownload(
            layer = layer,
            centerLat = centerLat,
            centerLon = centerLon,
            zoomLevel = localZoom,
            spanLatDeg = spanLatDeg,
            spanLonDeg = spanLonDeg
        )
    }

    // Clamp zoom cleanly if viewport widens (e.g., rotation / split-screen)
    LaunchedEffect(minZoom) {
        if (localZoom < minZoom) {
            localZoom = minZoom
            zoomAnim.snapTo(minZoom.toFloat())
            syncCameraToStore()
        }
    }

    // Persist camera state when leaving Map tab
    DisposableEffect(Unit) {
        onDispose {
            val cx = wrapMercatorX(localCenterX)
            val cy = localCenterY.coerceIn(0.05, 0.95)
            val z = localZoom.coerceIn(currentMinZoom, maxZoom)
            val follow = localFollowPlane
            activeAnimJob?.cancel()
            activeAnimJob = null
            TelemetryStore.updateMapUiState {
                it.copy(
                    centerX = cx,
                    centerY = cy,
                    zoomLevel = z,
                    followPlane = follow
                )
            }
        }
    }

    // Precompute normalized Mercator projections + bounding boxes once when vector assets load
    val projectedLand = remember(assetsRevision, mapStatus.hasHdVectorPack) {
        precomputeMercatorPolys(TelemetryStore.assets.activeLandPolygons)
    }
    val projectedLakes = remember(assetsRevision, mapStatus.hasHdVectorPack) {
        precomputeMercatorPolys(TelemetryStore.assets.hdLakePolygons)
    }
    val projectedBorders = remember(assetsRevision, mapStatus.hasHdVectorPack) {
        precomputeMercatorPolys(TelemetryStore.assets.hdBorderLines)
    }
    val sortedHdCities = remember(assetsRevision, mapStatus.hasHdVectorPack) {
        TelemetryStore.assets.hdCities.sortedBy { it.rank }
    }

    // Hoisted reusable drawing objects (zero per-frame Path/Paint/Rect/TileDrawMatch allocations)
    val reusablePath = remember { Path() }
    val dstRect = remember { RectF() }
    val srcRect = remember { Rect() }
    val tileMatch = remember { MapDownloadManager.TileDrawMatch() }
    val tilePaint = remember { Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(12f, 8f)) }
    val drRingDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 5f)) }
    val labelPaint = remember {
        Paint().apply {
            isAntiAlias = true
            typeface = Typeface.MONOSPACE
            isFakeBoldText = true
        }
    }
    val labelHaloPaint = remember {
        Paint().apply {
            isAntiAlias = true
            typeface = Typeface.MONOSPACE
            isFakeBoldText = true
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
        }
    }
    val placedLabels = remember { ArrayList<RectF>(64) }
    val labelRectPool = remember { Array(64) { RectF() } }

    // Refresh astronomical subsolar point once per minute rather than per-frame
    val subsolarState by produceState(
        initialValue = System.currentTimeMillis() to AviationMath.subsolarPoint(System.currentTimeMillis())
    ) {
        while (true) {
            val now = System.currentTimeMillis()
            value = now to AviationMath.subsolarPoint(now)
            delay(60_000L)
        }
    }
    val subsolarEpochMs = subsolarState.first
    val subsolar = subsolarState.second

    LaunchedEffect(viewingSaved?.flight?.id, canvasSize, layerMode) {
        val saved = viewingSaved
        if (saved == null) {
            lastFittedSavedFlightId = null
            if (wasViewingSaved) {
                wasViewingSaved = false
                localFollowPlane = true
            }
            return@LaunchedEffect
        }
        wasViewingSaved = true
        localFollowPlane = false
        if (canvasSize.width > 0 && canvasSize.height > 0 && lastFittedSavedFlightId != saved.flight.id) {
            lastFittedSavedFlightId = saved.flight.id
            val fitPts = when {
                saved.points.isNotEmpty() -> saved.points.map { it.lat to it.lon }
                savedRouteArc.size >= 2 -> savedRouteArc
                saved.depAirport != null -> listOf(saved.depAirport.lat to saved.depAirport.lon)
                saved.arrAirport != null -> listOf(saved.arrAirport.lat to saved.arrAirport.lon)
                else -> emptyList()
            }
            if (fitPts.isNotEmpty()) {
                if (layerMode == MapLayerMode.GLOBE) {
                    globeController.fitPoints(fitPts)
                } else {
                    fitLatLonPointsToCamera(fitPts, durationMs = 380)
                }
            }
        }
    }

    LaunchedEffect(
        telemetry.lat,
        telemetry.lon,
        telemetry.hasFix,
        telemetry.isSimulating,
        telemetry.depAirport,
        localFollowPlane,
        viewingSaved,
        layerMode
    ) {
        if (!localFollowPlane || viewingSaved != null) return@LaunchedEffect
        val target = when {
            telemetry.hasFix || telemetry.isSimulating -> telemetry.lon to telemetry.lat
            telemetry.depAirport != null -> telemetry.depAirport.lon to telemetry.depAirport.lat
            else -> null
        }
        if (target != null && activeAnimJob == null) {
            localCenterX = wrapMercatorX(AviationMath.lonToMercatorX(target.first))
            localCenterY = AviationMath.latToMercatorY(target.second).coerceIn(0.05, 0.95)
            if (layerMode == MapLayerMode.GLOBE) {
                globeController.centerOn(target.second, target.first)
            }
            syncCameraToStore()
        }
    }

    val activeLayerTileCount = when (layerMode) {
        MapLayerMode.VECTOR, MapLayerMode.GLOBE -> 0
        MapLayerMode.DARK_TILES -> mapStatus.darkTileCount
        MapLayerMode.SATELLITE -> mapStatus.satTileCount
    }
    val hasRoute = telemetry.depAirport != null && telemetry.arrAirport != null
    val corridorLayer = if (layerMode == MapLayerMode.SATELLITE) MapLayerMode.SATELLITE else MapLayerMode.DARK_TILES
    val isPreFlight = telemetry.flightPhase in setOf(
        FlightPhase.STANDBY,
        FlightPhase.GROUND,
        FlightPhase.TAXI
    ) && telemetry.groundSpeedMs < 50.0

    LaunchedEffect(
        telemetry.depAirport?.code,
        telemetry.arrAirport?.code,
        corridorLayer,
        tileRevision
    ) {
        TelemetryStore.maps.inspectRouteCorridorAsync(
            telemetry.depAirport,
            telemetry.arrAirport,
            corridorLayer
        )
    }

    val expectedCorridorKey = if (hasRoute) {
        "${telemetry.depAirport!!.code}-${telemetry.arrAirport!!.code}-${corridorLayer.name}"
    } else {
        ""
    }
    val corridorMatches = hasRoute &&
        mapStatus.corridorRouteKey == expectedCorridorKey &&
        mapStatus.corridorTotalTiles > 0
    val corridorReady = corridorMatches && mapStatus.corridorCachedTiles >= mapStatus.corridorTotalTiles
    val corridorPartialPct = if (corridorMatches && mapStatus.corridorCachedTiles > 0 && !corridorReady) {
        ((mapStatus.corridorCachedTiles * 100f) / mapStatus.corridorTotalTiles).roundToInt().coerceIn(1, 99)
    } else {
        0
    }
    val allPreFlightReady = hasRoute && mapStatus.hasGlobePack && mapStatus.hasHdVectorPack && corridorReady

    LaunchedEffect(allPreFlightReady) {
        if (!allPreFlightReady) readyDismissed = false
    }

    LaunchedEffect(mapStatus.lastMessage, showDownloadSheet, mapStatus.isDownloading) {
        if (mapStatus.isDownloading || showDownloadSheet) {
            transientToast = null
            if (mapStatus.lastMessage.isNotBlank()) {
                lastSeenStatusMessage = mapStatus.lastMessage
            }
            return@LaunchedEffect
        }
        val msg = mapStatus.lastMessage
        if (msg.isNotBlank() && msg != lastSeenStatusMessage) {
            lastSeenStatusMessage = msg
            transientToast = msg
            delay(4_000L)
            if (transientToast == msg) {
                transientToast = null
            }
        }
    }

    val globeSnapshot = if (layerMode == MapLayerMode.GLOBE) {
        GlobeRenderSnapshot(
            showTerminator = showTerminator,
            hasGlobePack = mapStatus.hasGlobePack,
            globePackRevision = globePackRevision,
            assetsRevision = assetsRevision,
            subsolarEpochMs = subsolarEpochMs,
            routeArc = if (viewingSaved != null) savedRouteArc else telemetry.routeArc,
            liveTrail = telemetry.liveTrail,
            savedTrack = viewingSaved?.points ?: emptyList(),
            isViewingSaved = viewingSaved != null,
            drArc = drArc,
            isEstimated = telemetry.isEstimated,
            hasAircraftFix = telemetry.hasFix || telemetry.isSimulating,
            aircraftLat = telemetry.lat,
            aircraftLon = telemetry.lon,
            aircraftAltM = if (telemetry.hasAltitude) telemetry.activeAltM else 0.0,
            depAirport = if (viewingSaved != null) viewingSaved?.depAirport else telemetry.depAirport,
            arrAirport = if (viewingSaved != null) viewingSaved?.arrAirport else telemetry.arrAirport,
            accentArgb = colors.accent.toArgb(),
            amberArgb = colors.amber.toArgb(),
            greenArgb = colors.green.toArgb(),
            redArgb = colors.red.toArgb()
        )
    } else {
        null
    }

    Box(modifier = Modifier.fillMaxSize().background(colors.ocean)) {
        if (layerMode == MapLayerMode.GLOBE && globeSnapshot != null) {
            GlobeView(
                snapshot = globeSnapshot,
                controller = globeController,
                onManualPan = { localFollowPlane = false },
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { canvasSize = it }
            )
        } else {
        // Main Web Mercator Canvas
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { canvasSize = it }
                .pointerInput(Unit) {
                    val doubleTapTimeoutMs = viewConfiguration.doubleTapTimeoutMillis
                    val touchSlopPx = viewConfiguration.touchSlop
                    val doubleTapSlopPx = with(currentDensity) { 40.dp.toPx() }
                    var lastTapUpTimeMs = 0L
                    var lastTapUpPos = Offset.Zero

                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        cancelActiveAnimations()

                        val downTimeMs = firstDown.uptimeMillis
                        val downPos = firstDown.position
                        val isPotentialDoubleTap =
                            lastTapUpTimeMs > 0L &&
                                (downTimeMs - lastTapUpTimeMs) <= doubleTapTimeoutMs &&
                                (downPos - lastTapUpPos).getDistance() <= doubleTapSlopPx

                        val velocityTracker = VelocityTracker()
                        velocityTracker.addPosition(downTimeMs, downPos)

                        var maxPointers = 1
                        var hadMultiTouch = false
                        var pastTouchSlop = false
                        var pastMultiSlop = false
                        var prevCentroidSize = 0f
                        var multiZoomAccum = 1f
                        var multiPanAccum = Offset.Zero
                        var singlePanAccum = Offset.Zero
                        var lastMultiMidpoint = Offset.Unspecified
                        var lastUpTimeMs = downTimeMs

                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size > maxPointers) maxPointers = pressed.size
                            val eventTime = event.changes.maxOfOrNull { it.uptimeMillis } ?: lastUpTimeMs
                            lastUpTimeMs = eventTime

                            if (pressed.size >= 2) {
                                hadMultiTouch = true
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = true)
                                if (centroid != Offset.Unspecified) {
                                    lastMultiMidpoint = centroid
                                }

                                multiPanAccum += panChange
                                if (!pastMultiSlop) {
                                    val centroidSize = event.calculateCentroidSize(useCurrent = true)
                                    if (prevCentroidSize == 0f) prevCentroidSize = centroidSize
                                    if (zoomChange.isFinite() && zoomChange > 0f) {
                                        multiZoomAccum *= zoomChange
                                    }
                                    val zoomMotion = abs(1f - multiZoomAccum) * centroidSize
                                    val panMotion = multiPanAccum.getDistance()
                                    if (zoomMotion > touchSlopPx || panMotion > touchSlopPx) {
                                        pastMultiSlop = true
                                        if (panMotion > touchSlopPx) {
                                            pastTouchSlop = true
                                        }
                                    }
                                }

                                if (pastMultiSlop) {
                                    // Only break follow-plane when actual pan exceeds drag slop; pure zoom stays locked
                                    if (multiPanAccum.getDistance() > touchSlopPx * 1.5f) {
                                        localFollowPlane = false
                                    }
                                    val w = currentCanvasSize.width.toDouble()
                                    val h = currentCanvasSize.height.toDouble()
                                    val basePx = currentTileBasePx
                                    val oldZoom = localZoom
                                    val oldWorldPx = basePx * 2.0.pow(oldZoom)
                                    val newZoom = if (zoomChange != 1f && zoomChange.isFinite() && zoomChange > 0f) {
                                        (oldZoom + ln(zoomChange.toDouble()) / ln(2.0))
                                            .coerceIn(currentMinZoom, maxZoom)
                                    } else oldZoom
                                    val newWorldPx = basePx * 2.0.pow(newZoom)

                                    val (nextCx, nextCy) = if (w > 0.0 && h > 0.0 && centroid != Offset.Unspecified) {
                                        val prevCentroid = centroid - panChange
                                        val targetMx = localCenterX + (prevCentroid.x - w / 2.0) / oldWorldPx
                                        val targetMy = localCenterY + (prevCentroid.y - h / 2.0) / oldWorldPx
                                        val nx = targetMx - (centroid.x - w / 2.0) / newWorldPx
                                        val ny = targetMy - (centroid.y - h / 2.0) / newWorldPx
                                        nx to ny
                                    } else {
                                        (localCenterX - panChange.x / newWorldPx) to
                                            (localCenterY - panChange.y / newWorldPx)
                                    }
                                    localZoom = newZoom
                                    localCenterX = wrapMercatorX(nextCx)
                                    localCenterY = nextCy.coerceIn(0.05, 0.95)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            } else if (pressed.size == 1) {
                                val c = pressed[0]
                                val panChange = if (c.previousPressed) c.position - c.previousPosition else Offset.Zero
                                if (!hadMultiTouch) {
                                    velocityTracker.addPosition(c.uptimeMillis, c.position)
                                    singlePanAccum += panChange
                                    if (!pastTouchSlop && singlePanAccum.getDistance() > touchSlopPx) {
                                        pastTouchSlop = true
                                        localFollowPlane = false
                                    }
                                    if (pastTouchSlop) {
                                        val worldPx = currentTileBasePx * 2.0.pow(localZoom)
                                        localCenterX = wrapMercatorX(localCenterX - panChange.x.toDouble() / worldPx)
                                        localCenterY = (localCenterY - panChange.y.toDouble() / worldPx)
                                            .coerceIn(0.05, 0.95)
                                        if (c.positionChanged()) c.consume()
                                    }
                                } else if (pastMultiSlop) {
                                    // Smooth post-pinch single-finger pan (no fling on lift)
                                    localFollowPlane = false
                                    val worldPx = currentTileBasePx * 2.0.pow(localZoom)
                                    localCenterX = wrapMercatorX(localCenterX - panChange.x.toDouble() / worldPx)
                                    localCenterY = (localCenterY - panChange.y.toDouble() / worldPx)
                                        .coerceIn(0.05, 0.95)
                                    if (c.positionChanged()) c.consume()
                                }
                            } else if (hadMultiTouch && lastMultiMidpoint == Offset.Unspecified) {
                                val prevMid = event.calculateCentroid(useCurrent = false)
                                if (prevMid != Offset.Unspecified) lastMultiMidpoint = prevMid
                            }
                        } while (event.changes.any { it.pressed })

                        val gestureDurationMs = lastUpTimeMs - downTimeMs
                        when {
                            maxPointers == 2 && !pastMultiSlop && gestureDurationMs <= doubleTapTimeoutMs + 60L -> {
                                val anchor = if (lastMultiMidpoint != Offset.Unspecified) {
                                    lastMultiMidpoint
                                } else {
                                    Offset(currentCanvasSize.width / 2f, currentCanvasSize.height / 2f)
                                }
                                localFollowPlane = false
                                animateZoomAnchored(
                                    delta = -1.2,
                                    anchorX = anchor.x,
                                    anchorY = anchor.y,
                                    durationMs = 240,
                                    easing = FastOutSlowInEasing,
                                    keepAnchor = true
                                )
                                lastTapUpTimeMs = 0L
                            }
                            maxPointers == 1 && !hadMultiTouch && !pastTouchSlop &&
                                isPotentialDoubleTap && gestureDurationMs <= doubleTapTimeoutMs -> {
                                localFollowPlane = false
                                animateZoomAnchored(
                                    delta = 1.2,
                                    anchorX = downPos.x,
                                    anchorY = downPos.y,
                                    durationMs = 240,
                                    easing = FastOutSlowInEasing,
                                    keepAnchor = true
                                )
                                lastTapUpTimeMs = 0L
                            }
                            maxPointers == 1 && !hadMultiTouch && !pastTouchSlop && gestureDurationMs <= doubleTapTimeoutMs -> {
                                lastTapUpTimeMs = lastUpTimeMs
                                lastTapUpPos = downPos
                                syncCameraToStore()
                            }
                            maxPointers == 1 && !hadMultiTouch && pastTouchSlop -> {
                                lastTapUpTimeMs = 0L
                                val vel = velocityTracker.calculateVelocity()
                                if (hypot(vel.x, vel.y) > 150f) {
                                    startFling(vel.x, vel.y)
                                } else {
                                    syncCameraToStore()
                                }
                            }
                            else -> {
                                lastTapUpTimeMs = 0L
                                syncCameraToStore()
                            }
                        }
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val cx = localCenterX
            val cy = localCenterY
            val zLevel = localZoom
            val worldPx = tileBasePx * 2.0.pow(zLevel)

            fun mercToScreenX(mx: Double): Float {
                var dx = mx - cx
                while (dx > 0.5) dx -= 1.0
                while (dx < -0.5) dx += 1.0
                return (w / 2.0 + dx * worldPx).toFloat()
            }

            fun mercToScreenY(my: Double): Float = (h / 2.0 + (my - cy) * worldPx).toFloat()

            fun lonLatToScreen(lon: Double, lat: Double): Offset =
                Offset(
                    mercToScreenX(AviationMath.lonToMercatorX(lon)),
                    mercToScreenY(AviationMath.latToMercatorY(lat))
                )

            // 1. Ocean background
            drawRect(color = colors.ocean)

            // 2. Graticule lines
            val gridStep = if (zLevel >= 5.0) 10 else if (zLevel >= 3.0) 20 else 30
            for (lon in -180..180 step gridStep) {
                val sx = mercToScreenX(AviationMath.lonToMercatorX(lon.toDouble()))
                if (sx in 0f..w) {
                    drawLine(colors.border.copy(alpha = 0.25f), Offset(sx, 0f), Offset(sx, h), 1f)
                }
            }
            for (lat in -75..75 step gridStep) {
                val sy = mercToScreenY(AviationMath.latToMercatorY(lat.toDouble()))
                if (sy in 0f..h) {
                    val isEq = lat == 0
                    drawLine(
                        if (isEq) colors.accent.copy(alpha = 0.22f) else colors.border.copy(alpha = 0.25f),
                        Offset(0f, sy),
                        Offset(w, sy),
                        if (isEq) 1.5f else 1f
                    )
                }
            }

            // 3. Vector Base Layer (always drawn underneath so any missing tile falls back seamlessly)
            val visMinMx = cx - (w / 2.0) / worldPx
            val visMaxMx = cx + (w / 2.0) / worldPx
            val visMinMy = cy - (h / 2.0) / worldPx
            val visMaxMy = cy + (h / 2.0) / worldPx
            val maxShift = ceil(w / (2.0 * worldPx)).toInt().coerceAtLeast(1)

            for (shift in -maxShift..maxShift) {
                val leftEdge = (w / 2.0 + (shift - cx) * worldPx).toFloat()
                val rightEdge = (w / 2.0 + (shift + 1.0 - cx) * worldPx).toFloat()
                if (rightEdge < 0f || leftEdge > w) continue

                for (poly in projectedLand) {
                    if ((poly.maxMx + shift) < visMinMx || (poly.minMx + shift) > visMaxMx ||
                        poly.maxMy < visMinMy || poly.minMy > visMaxMy
                    ) continue
                    reusablePath.rewind()
                    val ring = poly.coords
                    var idx = 0
                    while (idx < ring.size - 1) {
                        val sx = (w / 2.0 + (ring[idx] + shift - cx) * worldPx).toFloat()
                        val sy = mercToScreenY(ring[idx + 1].toDouble())
                        if (idx == 0) reusablePath.moveTo(sx, sy) else reusablePath.lineTo(sx, sy)
                        idx += 2
                    }
                    reusablePath.close()
                    drawPath(reusablePath, color = colors.landFill)
                    drawPath(reusablePath, color = colors.landStroke, style = Stroke(width = 1.2f))
                }

                // HD Lakes (if 50m pack downloaded)
                for (poly in projectedLakes) {
                    if ((poly.maxMx + shift) < visMinMx || (poly.minMx + shift) > visMaxMx ||
                        poly.maxMy < visMinMy || poly.minMy > visMaxMy
                    ) continue
                    reusablePath.rewind()
                    val ring = poly.coords
                    var idx = 0
                    while (idx < ring.size - 1) {
                        val sx = (w / 2.0 + (ring[idx] + shift - cx) * worldPx).toFloat()
                        val sy = mercToScreenY(ring[idx + 1].toDouble())
                        if (idx == 0) reusablePath.moveTo(sx, sy) else reusablePath.lineTo(sx, sy)
                        idx += 2
                    }
                    reusablePath.close()
                    drawPath(reusablePath, color = colors.lakeFill)
                }

                // HD Country Borders (if 50m pack downloaded)
                for (poly in projectedBorders) {
                    if ((poly.maxMx + shift) < visMinMx || (poly.minMx + shift) > visMaxMx ||
                        poly.maxMy < visMinMy || poly.minMy > visMaxMy
                    ) continue
                    reusablePath.rewind()
                    val line = poly.coords
                    var idx = 0
                    while (idx < line.size - 1) {
                        val sx = (w / 2.0 + (line[idx] + shift - cx) * worldPx).toFloat()
                        val sy = mercToScreenY(line[idx + 1].toDouble())
                        if (idx == 0) reusablePath.moveTo(sx, sy) else reusablePath.lineTo(sx, sy)
                        idx += 2
                    }
                    drawPath(reusablePath, color = colors.borderLine, style = Stroke(width = 1f))
                }
            }

            // 4. Offline Cached Raster Tile Overlay with bilinear filtering & parent-tile fallback
            val nativeCanvas = drawContext.canvas.nativeCanvas
            if (layerMode == MapLayerMode.DARK_TILES || layerMode == MapLayerMode.SATELLITE) {
                @Suppress("UNUSED_EXPRESSION")
                tileRevision // Trigger redraw as background tile decodes complete
                val z = zLevel.roundToInt().coerceIn(3, 7)
                val n = 1 shl z
                val tileSizePx = (worldPx / n).toFloat()
                val minTx = floor(((cx - (w / 2.0) / worldPx) * n)).toInt() - 1
                val maxTx = ceil(((cx + (w / 2.0) / worldPx) * n)).toInt() + 1
                val minTy = floor(((cy - (h / 2.0) / worldPx) * n)).toInt().coerceIn(0, n - 1)
                val maxTy = ceil(((cy + (h / 2.0) / worldPx) * n)).toInt().coerceIn(0, n - 1)

                for (txRaw in minTx..maxTx) {
                    val tx = ((txRaw % n) + n) % n
                    val screenLeft = (w / 2.0 + (txRaw.toDouble() / n - cx) * worldPx).toFloat()
                    for (ty in minTy..maxTy) {
                        if (!TelemetryStore.maps.getBestCachedTile(layerMode, z, tx, ty, tileMatch)) continue
                        val bmp = tileMatch.bitmap ?: continue
                        val screenTop = (h / 2.0 + (ty.toDouble() / n - cy) * worldPx).toFloat()
                        srcRect.set(tileMatch.srcLeft, tileMatch.srcTop, tileMatch.srcRight, tileMatch.srcBottom)
                        dstRect.set(screenLeft, screenTop, screenLeft + tileSizePx + 0.5f, screenTop + tileSizePx + 0.5f)
                        nativeCanvas.drawBitmap(bmp, srcRect, dstRect, tilePaint)
                    }
                }
            }

            // 5. Real-Time Day/Night Solar Terminator Overlay (pure astronomical math)
            if (showTerminator) {
                val (declDeg, subLonDeg) = subsolar
                reusablePath.rewind()
                val steps = 72
                val northNight = declDeg < 0
                val poleY = if (northNight) 0f else h
                var started = false
                for (i in 0..steps) {
                    val sx = (i.toFloat() / steps) * w
                    val mx = wrapMercatorX(cx + (sx - w / 2.0) / worldPx)
                    val lon = AviationMath.mercatorXToLon(mx)
                    val termLat = AviationMath.terminatorLatForLon(lon, declDeg, subLonDeg)
                    val sy = mercToScreenY(AviationMath.latToMercatorY(termLat)).coerceIn(0f, h)
                    if (!started) {
                        reusablePath.moveTo(sx, sy)
                        started = true
                    } else {
                        reusablePath.lineTo(sx, sy)
                    }
                }
                reusablePath.lineTo(w, poleY)
                reusablePath.lineTo(0f, poleY)
                reusablePath.close()
                drawPath(reusablePath, color = Color(0x5500030A))
            }

            // 6. Planned Great Circle Route Arc (antimeridian & wrap-seam safe)
            val wrapJumpThreshold = (worldPx * 0.45).toFloat()
            val activeRouteArc = if (viewingSaved != null) savedRouteArc else telemetry.routeArc
            if (activeRouteArc.size >= 2) {
                reusablePath.rewind()
                var prevX = Float.NaN
                for (i in activeRouteArc.indices) {
                    val (lat, lon) = activeRouteArc[i]
                    val pt = lonLatToScreen(lon, lat)
                    if (i == 0 || (!prevX.isNaN() && abs(pt.x - prevX) > wrapJumpThreshold)) {
                        reusablePath.moveTo(pt.x, pt.y)
                    } else {
                        reusablePath.lineTo(pt.x, pt.y)
                    }
                    prevX = pt.x
                }
                drawPath(
                    path = reusablePath,
                    color = colors.amber.copy(alpha = 0.85f),
                    style = Stroke(
                        width = 2.2.dp.toPx(),
                        pathEffect = dashEffect
                    )
                )
            }

            // 7. Priority-ordered Labels with zero-allocation screen-space collision culling
            placedLabels.clear()
            val labelPadPx = 3.dp.toPx()
            val haloColorArgb = Color(0xD9000000).toArgb()
            val drawHalo = layerMode == MapLayerMode.SATELLITE
            val haloStrokePx = 2.6.dp.toPx()

            fun tryDrawLabel(
                text: String,
                x: Float,
                y: Float,
                textSizePx: Float,
                colorArgb: Int,
                forceDraw: Boolean = false
            ) {
                labelPaint.textSize = textSizePx
                val textW = labelPaint.measureText(text)
                val left = x - labelPadPx
                val top = y - textSizePx - labelPadPx
                val right = x + textW + labelPadPx
                val bottom = y + textSizePx * 0.28f + labelPadPx
                if (right < 0f || left > w || bottom < 0f || top > h) return
                if (!forceDraw) {
                    for (i in 0 until placedLabels.size) {
                        val r = placedLabels[i]
                        if (left < r.right && right > r.left && top < r.bottom && bottom > r.top) {
                            return
                        }
                    }
                }
                val idx = placedLabels.size
                if (idx < labelRectPool.size) {
                    val slot = labelRectPool[idx]
                    slot.set(left, top, right, bottom)
                    placedLabels.add(slot)
                }
                if (drawHalo) {
                    labelHaloPaint.textSize = textSizePx
                    labelHaloPaint.strokeWidth = haloStrokePx
                    labelHaloPaint.color = haloColorArgb
                    nativeCanvas.drawText(text, x, y, labelHaloPaint)
                }
                labelPaint.color = colorArgb
                nativeCanvas.drawText(text, x, y, labelPaint)
            }

            val activeDepAirport = if (viewingSaved != null) viewingSaved?.depAirport else telemetry.depAirport
            val activeArrAirport = if (viewingSaved != null) viewingSaved?.arrAirport else telemetry.arrAirport
            val depCode = activeDepAirport?.code
            val arrCode = activeArrAirport?.code
            val routeLabelSize = 11.dp.toPx()
            val routeLabelColor = colors.amber.toArgb()
            val routeDotRadius = 4.5.dp.toPx()
            val routeLabelOffsetX = 6.dp.toPx()
            val labelOffsetY = 3.dp.toPx()

            // Pass 1: Route endpoints (highest priority)
            activeDepAirport?.let { apt ->
                val pt = lonLatToScreen(apt.lon, apt.lat)
                if (pt.x in -40f..(w + 40f) && pt.y in -20f..(h + 20f)) {
                    drawCircle(color = colors.amber, radius = routeDotRadius, center = pt)
                    tryDrawLabel(
                        text = "${apt.code} ${apt.name}",
                        x = pt.x + routeLabelOffsetX,
                        y = pt.y + labelOffsetY,
                        textSizePx = routeLabelSize,
                        colorArgb = routeLabelColor,
                        forceDraw = true
                    )
                }
            }
            activeArrAirport?.let { apt ->
                if (apt.code != depCode) {
                    val pt = lonLatToScreen(apt.lon, apt.lat)
                    if (pt.x in -40f..(w + 40f) && pt.y in -20f..(h + 20f)) {
                        drawCircle(color = colors.amber, radius = routeDotRadius, center = pt)
                        tryDrawLabel(
                            text = "${apt.code} ${apt.name}",
                            x = pt.x + routeLabelOffsetX,
                            y = pt.y + labelOffsetY,
                            textSizePx = routeLabelSize,
                            colorArgb = routeLabelColor,
                            forceDraw = true
                        )
                    }
                }
            }

            // Pass 2: Visible non-route airports
            if (zLevel >= 3.6) {
                val aptDotColor = colors.accent.copy(alpha = 0.72f)
                val aptDotRadius = 2.3.dp.toPx()
                val aptLabelSize = 9.dp.toPx()
                val aptLabelColor = colors.accent.copy(alpha = 0.9f).toArgb()
                for (apt in TelemetryStore.assets.airports) {
                    if (apt.code == depCode || apt.code == arrCode) continue
                    val pt = lonLatToScreen(apt.lon, apt.lat)
                    if (pt.x < -40f || pt.x > w + 40f || pt.y < -20f || pt.y > h + 20f) continue
                    drawCircle(color = aptDotColor, radius = aptDotRadius, center = pt)
                    if (zLevel >= 4.4) {
                        val txt = if (zLevel >= 6.2) "${apt.code} ${apt.name}" else apt.code
                        tryDrawLabel(txt, pt.x + routeLabelOffsetX, pt.y + labelOffsetY, aptLabelSize, aptLabelColor)
                    }
                }
            }

            // Pass 3: Ranked HD cities (sorted once on load so major cities win collisions)
            if (zLevel >= 3.8 && sortedHdCities.isNotEmpty()) {
                val maxRank = when {
                    zLevel >= 7.0 -> 10
                    zLevel >= 5.5 -> 6
                    else -> 3
                }
                val cityDotColor = if (drawHalo) Color(0xCCFFFFFF) else colors.textMuted.copy(alpha = 0.65f)
                val cityDotRadius = 2.dp.toPx()
                val cityLabelSize = 9.dp.toPx()
                val cityLabelColor = if (drawHalo) Color(0xFFF1F5F9).toArgb() else colors.textMuted.toArgb()
                val cityOffsetX = 5.dp.toPx()
                for (city in sortedHdCities) {
                    if (city.rank > maxRank) break
                    val pt = lonLatToScreen(city.lon, city.lat)
                    if (pt.x < -30f || pt.x > w + 30f || pt.y < -20f || pt.y > h + 20f) continue
                    drawCircle(cityDotColor, cityDotRadius, pt)
                    if (zLevel >= 4.6 || city.rank <= 2) {
                        tryDrawLabel(city.name, pt.x + cityOffsetX, pt.y + labelOffsetY, cityLabelSize, cityLabelColor)
                    }
                }
            }

            // 8. Saved Flight Replay Track OR Live Recorded Flight Trail (antimeridian & wrap-seam safe)
            val savedSnapshot = viewingSaved
            if (savedSnapshot != null) {
                val pts = savedSnapshot.points
                if (pts.size >= 2) {
                    reusablePath.rewind()
                    var prevX = Float.NaN
                    for (i in pts.indices) {
                        val p = pts[i]
                        val pt = lonLatToScreen(p.lon, p.lat)
                        if (i == 0 || (!prevX.isNaN() && abs(pt.x - prevX) > wrapJumpThreshold)) {
                            reusablePath.moveTo(pt.x, pt.y)
                        } else {
                            reusablePath.lineTo(pt.x, pt.y)
                        }
                        prevX = pt.x
                    }
                    drawPath(reusablePath, color = colors.accent, style = Stroke(width = 3.2.dp.toPx()))
                }
                if (pts.isNotEmpty()) {
                    val startScreen = lonLatToScreen(pts.first().lon, pts.first().lat)
                    drawCircle(color = Color.Black, radius = 7.dp.toPx(), center = startScreen)
                    drawCircle(color = colors.green, radius = 5.dp.toPx(), center = startScreen)
                    if (pts.size >= 2) {
                        val endScreen = lonLatToScreen(pts.last().lon, pts.last().lat)
                        drawCircle(color = Color.Black, radius = 7.dp.toPx(), center = endScreen)
                        drawCircle(color = colors.red, radius = 5.dp.toPx(), center = endScreen)
                    }
                }
            } else {
                if (telemetry.liveTrail.size >= 2) {
                    reusablePath.rewind()
                    var prevX = Float.NaN
                    for (i in telemetry.liveTrail.indices) {
                        val p = telemetry.liveTrail[i]
                        val pt = lonLatToScreen(p.lon, p.lat)
                        if (i == 0 || (!prevX.isNaN() && abs(pt.x - prevX) > wrapJumpThreshold)) {
                            reusablePath.moveTo(pt.x, pt.y)
                        } else {
                            reusablePath.lineTo(pt.x, pt.y)
                        }
                        prevX = pt.x
                    }
                    drawPath(reusablePath, color = colors.accent, style = Stroke(width = 3.dp.toPx()))
                }

                // 8b. Dead-reckoning dashed projection arc & last real GPS fix anchor
                if (telemetry.isEstimated && drArc.size >= 2) {
                    reusablePath.rewind()
                    var prevX = Float.NaN
                    for (i in drArc.indices) {
                        val (lat, lon) = drArc[i]
                        val pt = lonLatToScreen(lon, lat)
                        if (i == 0 || (!prevX.isNaN() && abs(pt.x - prevX) > wrapJumpThreshold)) {
                            reusablePath.moveTo(pt.x, pt.y)
                        } else {
                            reusablePath.lineTo(pt.x, pt.y)
                        }
                        prevX = pt.x
                    }
                    drawPath(
                        path = reusablePath,
                        color = colors.amber.copy(alpha = 0.9f),
                        style = Stroke(width = 2.4.dp.toPx(), pathEffect = dashEffect)
                    )
                    val anchorPt = lonLatToScreen(drArc.first().second, drArc.first().first)
                    drawCircle(color = colors.accent, radius = 4.dp.toPx(), center = anchorPt)
                }

                // 9. Aircraft Icon + Range Ring
                if (telemetry.hasFix || telemetry.isSimulating) {
                    val pos = lonLatToScreen(telemetry.lon, telemetry.lat)
                    drawCircle(
                        color = if (telemetry.isEstimated) colors.amber.copy(alpha = 0.7f) else colors.accent.copy(alpha = 0.25f),
                        radius = 22.dp.toPx(),
                        center = pos,
                        style = Stroke(
                            width = if (telemetry.isEstimated) 1.6.dp.toPx() else 1.2.dp.toPx(),
                            pathEffect = if (telemetry.isEstimated) drRingDashEffect else null
                        )
                    )
                    rotate(degrees = (telemetry.trackDeg ?: 0.0).toFloat(), pivot = pos) {
                        val s = 1.15.dp.toPx()
                        reusablePath.rewind()
                        reusablePath.apply {
                            moveTo(pos.x, pos.y - 11 * s)
                            lineTo(pos.x + 2 * s, pos.y - 3 * s)
                            lineTo(pos.x + 11 * s, pos.y + 2 * s)
                            lineTo(pos.x + 11 * s, pos.y + 5 * s)
                            lineTo(pos.x + 2 * s, pos.y + 3 * s)
                            lineTo(pos.x + 2 * s, pos.y + 8 * s)
                            lineTo(pos.x + 5 * s, pos.y + 11 * s)
                            lineTo(pos.x + 5 * s, pos.y + 13 * s)
                            lineTo(pos.x, pos.y + 11.5f * s)
                            lineTo(pos.x - 5 * s, pos.y + 13 * s)
                            lineTo(pos.x - 5 * s, pos.y + 11 * s)
                            lineTo(pos.x - 2 * s, pos.y + 8 * s)
                            lineTo(pos.x - 2 * s, pos.y + 3 * s)
                            lineTo(pos.x - 11 * s, pos.y + 5 * s)
                            lineTo(pos.x - 11 * s, pos.y + 2 * s)
                            lineTo(pos.x - 2 * s, pos.y - 3 * s)
                            close()
                        }
                        drawPath(reusablePath, color = if (telemetry.isEstimated) colors.amber else colors.textPrimary)
                    }
                    if (telemetry.isEstimated) {
                        tryDrawLabel(
                            text = "EST",
                            x = pos.x + 15.dp.toPx(),
                            y = pos.y + 4.dp.toPx(),
                            textSizePx = 10.dp.toPx(),
                            colorArgb = colors.amber.toArgb(),
                            forceDraw = true
                        )
                    }
                }
            }
        }
        }

        // Top Floating Map Controls Bar + Optional Saved Flight Banner (>= 44.dp touch targets, clean on 360dp widths)
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
            // Layer Selector with per-layer readiness badge
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier
                        .height(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surface.copy(alpha = 0.92f))
                        .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MapLayerMode.entries.forEach { m ->
                        val active = layerMode == m
                        val hasTiles = when (m) {
                            MapLayerMode.VECTOR -> true
                            MapLayerMode.DARK_TILES -> mapStatus.darkTileCount > 0
                            MapLayerMode.SATELLITE -> mapStatus.satTileCount > 0
                            MapLayerMode.GLOBE -> mapStatus.hasGlobePack
                        }
                        val textColor = when {
                            active -> Color.Black
                            !hasTiles -> colors.textMuted.copy(alpha = 0.6f)
                            else -> colors.textMuted
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (active) colors.accent else Color.Transparent)
                                .clickable { TelemetryStore.updateMapUiState { it.copy(layerMode = m) } }
                                .padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = m.label,
                                style = monoStyle(9.sp, FontWeight.ExtraBold, textColor),
                                maxLines = 1,
                                softWrap = false
                            )
                            if (!hasTiles) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = "Not cached offline",
                                    tint = if (active) Color.Black.copy(alpha = 0.72f) else colors.amber.copy(alpha = 0.85f),
                                    modifier = Modifier.size(10.dp)
                                )
                            }
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                // Day/Night Terminator toggle
                IconButton(
                    onClick = { TelemetryStore.updateMapUiState { it.copy(showTerminator = !it.showTerminator) } },
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surface.copy(alpha = 0.92f))
                        .border(1.dp, if (showTerminator) colors.accent else colors.border, RoundedCornerShape(8.dp))
                ) {
                    Icon(
                        Icons.Default.Brightness6,
                        contentDescription = "Day/Night Terminator",
                        tint = if (showTerminator) colors.accent else colors.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // Offline Map Packs button
                val packsTint = if (allPreFlightReady) colors.green else colors.accent
                Row(
                    modifier = Modifier
                        .height(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surface.copy(alpha = 0.92f))
                        .border(1.dp, packsTint.copy(alpha = 0.75f), RoundedCornerShape(8.dp))
                        .clickable {
                            TelemetryStore.maps.refreshStatusAsync()
                            showDownloadSheet = true
                        }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.CloudDownload,
                        contentDescription = null,
                        tint = packsTint,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "PACKS",
                        style = monoStyle(9.sp, FontWeight.ExtraBold, packsTint),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            }

            viewingSaved?.let { saved ->
                val routeTitle = if (!saved.flight.depCode.isNullOrBlank() && !saved.flight.arrCode.isNullOrBlank()) {
                    "${saved.flight.depCode} → ${saved.flight.arrCode}"
                } else {
                    "Flight #${saved.flight.id}"
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(colors.surface.copy(alpha = 0.96f))
                        .border(1.dp, colors.amber.copy(alpha = 0.8f), RoundedCornerShape(22.dp))
                        .clickable {
                            TelemetryStore.clearViewingSavedFlight()
                        }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Default.History,
                        contentDescription = null,
                        tint = colors.amber,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "VIEWING: $routeTitle • BACK TO LIVE",
                        style = monoStyle(10.sp, FontWeight.ExtraBold, colors.textPrimary),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Right-Side Floating Zoom, Fit Route & Recenter Controls
        val canZoomIn = if (layerMode == MapLayerMode.GLOBE) {
            globeController.distance > GlobeRenderer.MIN_CAM_DIST + 0.02f
        } else {
            localZoom < maxZoom - 0.01
        }
        val canZoomOut = if (layerMode == MapLayerMode.GLOBE) {
            globeController.distance < GlobeRenderer.MAX_CAM_DIST - 0.02f
        } else {
            localZoom > minZoom + 0.01
        }
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 10.dp, bottom = 56.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MapFab(icon = Icons.Default.Add, desc = "Zoom in", enabled = canZoomIn) {
                if (layerMode == MapLayerMode.GLOBE) {
                    globeController.zoomStep(1f)
                } else {
                    animateZoomAnchored(
                        delta = 1.0,
                        anchorX = currentCanvasSize.width / 2f,
                        anchorY = currentCanvasSize.height / 2f,
                        durationMs = 220,
                        easing = LinearOutSlowInEasing,
                        keepAnchor = false,
                        stackOnActiveTarget = true
                    )
                }
            }
            MapFab(icon = Icons.Default.Remove, desc = "Zoom out", enabled = canZoomOut) {
                if (layerMode == MapLayerMode.GLOBE) {
                    globeController.zoomStep(-1f)
                } else {
                    animateZoomAnchored(
                        delta = -1.0,
                        anchorX = currentCanvasSize.width / 2f,
                        anchorY = currentCanvasSize.height / 2f,
                        durationMs = 220,
                        easing = LinearOutSlowInEasing,
                        keepAnchor = false,
                        stackOnActiveTarget = true
                    )
                }
            }
            val fitTargets: List<Pair<Double, Double>> = viewingSaved?.let { saved ->
                when {
                    saved.points.isNotEmpty() -> saved.points.map { it.lat to it.lon }
                    savedRouteArc.size >= 2 -> savedRouteArc
                    else -> emptyList()
                }
            } ?: telemetry.routeArc
            val canFit = if (viewingSaved != null) fitTargets.isNotEmpty() else fitTargets.size >= 2
            if (canFit) {
                MapFab(icon = Icons.Default.ZoomOutMap, desc = "Fit route") {
                    if (layerMode == MapLayerMode.GLOBE) {
                        localFollowPlane = false
                        globeController.fitPoints(fitTargets)
                    } else {
                        fitLatLonPointsToCamera(fitTargets, durationMs = 420)
                    }
                }
            }
            if (viewingSaved == null) {
                MapFab(
                    icon = Icons.Default.MyLocation,
                    desc = "Recenter",
                    highlighted = localFollowPlane
                ) {
                    localFollowPlane = true
                    val target = when {
                        telemetry.hasFix || telemetry.isSimulating -> telemetry.lon to telemetry.lat
                        telemetry.depAirport != null -> telemetry.depAirport.lon to telemetry.depAirport.lat
                        else -> null
                    }
                    if (target != null) {
                        if (layerMode == MapLayerMode.GLOBE) {
                            globeController.centerOn(target.second, target.first)
                            syncCameraToStore()
                        } else {
                            animatePanAndZoom(
                                targetCx = AviationMath.lonToMercatorX(target.first),
                                targetCy = AviationMath.latToMercatorY(target.second),
                                targetZoom = localZoom,
                                durationMs = 300
                            )
                        }
                    } else {
                        syncCameraToStore()
                    }
                }
            }
        }

        // Bottom Overlay Stack: Priority 1 Progress / Priority 2 Toast / Priority 3 Pre-Flight Strip + Status HUD
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when {
                mapStatus.isDownloading -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surface.copy(alpha = 0.96f))
                            .border(1.dp, colors.accent.copy(alpha = 0.75f), RoundedCornerShape(10.dp))
                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = mapStatus.downloadLabel.ifBlank { "Downloading map pack..." },
                                style = monoStyle(10.sp, FontWeight.Bold, colors.accent),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { showDownloadSheet = true }
                            )
                            Text(
                                text = "${(mapStatus.downloadProgress * 100f).roundToInt()}%",
                                style = monoStyle(10.sp, FontWeight.ExtraBold, colors.green),
                                maxLines = 1,
                                softWrap = false
                            )
                            IconButton(
                                onClick = { TelemetryStore.maps.cancelDownloads() },
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Cancel download",
                                    tint = colors.amber,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        LinearProgressIndicator(
                            progress = { mapStatus.downloadProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = 8.dp)
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = colors.green,
                            trackColor = colors.bg
                        )
                    }
                }

                transientToast != null -> {
                    val toastMsg = transientToast!!
                    val toastLower = toastMsg.lowercase(Locale.US)
                    val toastColor = when {
                        toastLower.contains("failed") || toastLower.contains("error") -> colors.red
                        toastLower.contains("cancel") || toastLower.contains("paused") ||
                            toastLower.contains("lost") || toastLower.contains("rate-limit") ||
                            toastLower.contains("cleared") -> colors.amber
                        else -> colors.green
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surface.copy(alpha = 0.96f))
                            .border(1.dp, toastColor.copy(alpha = 0.75f), RoundedCornerShape(10.dp))
                            .clickable { transientToast = null }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = toastMsg,
                            style = monoStyle(10.sp, FontWeight.Bold, toastColor),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                isPreFlight && viewingSaved == null -> {
                    if (!allPreFlightReady) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val routeChipLabel = if (hasRoute) {
                                "✓ ${telemetry.depAirport!!.code}→${telemetry.arrAirport!!.code}"
                            } else {
                                "✗ ROUTE"
                            }
                            PreFlightChip(
                                label = routeChipLabel,
                                ready = hasRoute,
                                onClick = {
                                    pendingDepAirport = null
                                    routePickerStep = "DEP"
                                }
                            )

                            PreFlightChip(
                                label = if (mapStatus.hasGlobePack) "✓ 3D GLOBE" else "✗ 3D GLOBE",
                                ready = mapStatus.hasGlobePack,
                                onClick = {
                                    if (mapStatus.hasGlobePack) {
                                        TelemetryStore.updateMapUiState { it.copy(layerMode = MapLayerMode.GLOBE) }
                                    } else {
                                        TelemetryStore.maps.startGlobePackDownload()
                                    }
                                }
                            )

                            PreFlightChip(
                                label = if (mapStatus.hasHdVectorPack) "✓ HD MAP" else "✗ HD MAP",
                                ready = mapStatus.hasHdVectorPack,
                                onClick = {
                                    if (mapStatus.hasHdVectorPack) {
                                        TelemetryStore.updateMapUiState { it.copy(layerMode = MapLayerMode.VECTOR) }
                                    } else {
                                        TelemetryStore.maps.startHdWorldVectorDownload()
                                    }
                                }
                            )

                            val corridorLabel = when {
                                corridorReady -> "✓ CORRIDOR"
                                corridorPartialPct > 0 -> "↻ CORRIDOR ${corridorPartialPct}%"
                                else -> "✗ CORRIDOR"
                            }
                            PreFlightChip(
                                label = corridorLabel,
                                ready = corridorReady,
                                onClick = {
                                    when {
                                        !hasRoute -> {
                                            pendingDepAirport = null
                                            routePickerStep = "DEP"
                                        }
                                        corridorReady -> {
                                            TelemetryStore.updateMapUiState { it.copy(layerMode = corridorLayer) }
                                        }
                                        else -> {
                                            TelemetryStore.maps.startRouteCorridorDownload(
                                                telemetry.depAirport!!,
                                                telemetry.arrAirport!!,
                                                corridorLayer
                                            )
                                        }
                                    }
                                }
                            )
                        }
                    } else if (!readyDismissed) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(colors.surface.copy(alpha = 0.95f))
                                .border(1.dp, colors.green.copy(alpha = 0.8f), RoundedCornerShape(22.dp))
                                .padding(start = 14.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "✓ READY FOR FLIGHT",
                                style = monoStyle(10.sp, FontWeight.ExtraBold, colors.green),
                                maxLines = 1,
                                softWrap = false
                            )
                            IconButton(
                                onClick = { readyDismissed = true },
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss readiness pill",
                                    tint = colors.textMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Bottom Map Status HUD Strip + Live Telemetry + Attribution
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surface.copy(alpha = 0.90f))
                    .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val baseStr = if (mapStatus.hasHdVectorPack) "HD 50M VECTOR" else "LITE 110M VECTOR"
                    val hudLeft = when (layerMode) {
                        MapLayerMode.VECTOR -> "$baseStr • Z${String.format(Locale.US, "%.1f", localZoom)}"
                        MapLayerMode.GLOBE -> {
                            val globeStr = if (mapStatus.hasGlobePack) "3D GLOBE HD" else "3D GLOBE"
                            "$globeStr • ${String.format(Locale.US, "%.1fx", GlobeRenderer.MAX_CAM_DIST / globeController.distance)}"
                        }
                        MapLayerMode.DARK_TILES, MapLayerMode.SATELLITE ->
                            "${layerMode.label} ($activeLayerTileCount TILES) • Z${String.format(Locale.US, "%.1f", localZoom)}"
                    }
                    Text(
                        text = hudLeft,
                        style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (viewingSaved != null) "REPLAY" else if (localFollowPlane) "LOCKED" else "FREE PAN",
                        style = monoStyle(
                            10.sp,
                            FontWeight.ExtraBold,
                            if (viewingSaved != null) colors.amber else if (localFollowPlane) colors.green else colors.amber
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }

                val savedHud = viewingSaved
                if (savedHud != null) {
                    val f = savedHud.flight
                    val distStr = AviationMath.formatDistance(f.totalDistM, telemetry.speedUnit, 1)
                    val durStr = AviationMath.formatDurationHms(f.elapsedSeconds)
                    Text(
                        text = "$distStr • $durStr • ${savedHud.points.size} PTS",
                        style = monoStyle(10.sp, FontWeight.Bold, colors.amber),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                } else if (telemetry.hasFix || telemetry.isSimulating) {
                    val speedAltM = if (telemetry.hasAltitude) telemetry.activeAltM else 0.0
                    val speedVal = AviationMath.formatSpeed(telemetry.groundSpeedMs, telemetry.speedUnit, speedAltM)
                    val speedText = if (telemetry.speedUnit == SpeedUnit.MACH) {
                        "M$speedVal"
                    } else {
                        "$speedVal ${telemetry.speedUnit.label}"
                    }
                    val (altVal, altUnit) = AviationMath.formatAltitude(
                        telemetry.activeAltM,
                        telemetry.altUnit,
                        telemetry.hasAltitude
                    )
                    val altText = if (altUnit.isEmpty()) altVal else "$altVal $altUnit"
                    val etaText = remember(
                        telemetry.arrAirport,
                        telemetry.lat,
                        telemetry.lon,
                        telemetry.smoothedEtaSpeedMs,
                        telemetry.groundSpeedMs
                    ) {
                        val arr = telemetry.arrAirport
                        val spd = max(
                            telemetry.smoothedEtaSpeedMs,
                            if (telemetry.groundSpeedMs * AviationMath.KTS_PER_MS > 60.0) telemetry.groundSpeedMs else 0.0
                        )
                        if (arr != null && spd > 25.0) {
                            val remM = AviationMath.haversineMeters(telemetry.lat, telemetry.lon, arr.lat, arr.lon)
                            "ETA ${AviationMath.formatRemainingHm((remM / spd).toLong())}"
                        } else null
                    }
                    val baseTeleLine = if (etaText != null) "$speedText • $altText • $etaText" else "$speedText • $altText"
                    val teleLine = if (telemetry.isEstimated) "EST • $baseTeleLine" else baseTeleLine
                    Text(
                        text = teleLine,
                        style = monoStyle(10.sp, FontWeight.Bold, if (telemetry.isEstimated) colors.amber else colors.accent),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val attribution = when {
                    layerMode == MapLayerMode.GLOBE && mapStatus.hasGlobePack ->
                        "NASA Blue Marble • GEBCO • Black Marble • Natural Earth"
                    layerMode == MapLayerMode.GLOBE ->
                        "Natural Earth 3D Vector Globe"
                    layerMode == MapLayerMode.DARK_TILES && mapStatus.darkTileCount > 0 ->
                        "Tiles © Esri, HERE, Garmin, OpenStreetMap contributors"
                    layerMode == MapLayerMode.SATELLITE && mapStatus.satTileCount > 0 ->
                        "Imagery © Esri, Maxar, Earthstar Geographics"
                    else -> "Vector base • Natural Earth"
                }
                Text(
                    text = attribution,
                    style = monoStyle(9.sp, FontWeight.Normal, colors.textMuted.copy(alpha = 0.8f)),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    // On-Demand Offline Map Pack Manager Sheet (keeps APK tiny!)
    if (showDownloadSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDownloadSheet = false },
            containerColor = colors.surface,
            contentColor = colors.textPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "OFFLINE MAP PACKS",
                    style = monoStyle(12.sp, FontWeight.ExtraBold, colors.accent),
                    letterSpacing = 1.sp
                )
                Text(
                    "Download once on Wi-Fi for permanent 100% offline flight maps.",
                    fontSize = 12.sp,
                    color = colors.textMuted
                )

                if (mapStatus.isDownloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                mapStatus.downloadLabel,
                                style = monoStyle(11.sp, FontWeight.Bold, colors.accent),
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            TextButton(onClick = { TelemetryStore.maps.cancelDownloads() }) {
                                Text("CANCEL", style = monoStyle(11.sp, FontWeight.Bold, colors.amber))
                            }
                        }
                        LinearProgressIndicator(
                            progress = { mapStatus.downloadProgress },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = colors.green,
                            trackColor = colors.bg
                        )
                    }
                } else if (mapStatus.lastMessage.isNotBlank()) {
                    val msgLower = mapStatus.lastMessage.lowercase(Locale.US)
                    val msgColor = when {
                        msgLower.contains("failed") || msgLower.contains("error") -> colors.red
                        msgLower.contains("cancel") || msgLower.contains("rate-limit") || msgLower.contains("cleared") -> colors.amber
                        else -> colors.green
                    }
                    Text(mapStatus.lastMessage, style = monoStyle(11.sp, FontWeight.Bold, msgColor))
                }

                // 1. 3D Globe Pack (~3.5 MB) — right at the top!
                CockpitCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("3D Globe Pack (~3.5 MB)", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                "NASA Blue Marble + GEBCO 3D Elevation + Black Marble Night Lights",
                                fontSize = 11.sp,
                                color = colors.textMuted
                            )
                        }
                        if (mapStatus.hasGlobePack) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    "READY",
                                    style = monoStyle(9.sp, FontWeight.ExtraBold, Color.Black),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(colors.green)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                                Text(
                                    String.format(Locale.US, "%.1f MB", mapStatus.globePackSizeMb),
                                    style = monoStyle(10.sp, FontWeight.Bold, colors.green)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                TelemetryStore.updateMapUiState { it.copy(layerMode = MapLayerMode.GLOBE) }
                                TelemetryStore.maps.startGlobePackDownload()
                            },
                            enabled = !mapStatus.isDownloading,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.Black)
                        ) {
                            Text(
                                if (mapStatus.hasGlobePack) "RE-DOWNLOAD 3D GLOBE" else "DOWNLOAD",
                                style = monoStyle(11.sp, FontWeight.ExtraBold)
                            )
                        }
                        if (mapStatus.hasGlobePack) {
                            OutlinedButton(
                                onClick = { confirmClearGlobePack = true },
                                enabled = !mapStatus.isDownloading
                            ) {
                                Text("CLEAR", style = monoStyle(11.sp, FontWeight.Bold, colors.red))
                            }
                        }
                    }
                }

                // 2. HD World Borders & Cities (~4.5 MB)
                CockpitCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("HD World Borders & Cities (~4.5 MB)", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                "50m coastlines, country borders, lakes & 1,200+ world cities",
                                fontSize = 11.sp,
                                color = colors.textMuted
                            )
                        }
                        if (mapStatus.hasHdVectorPack) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    "READY",
                                    style = monoStyle(9.sp, FontWeight.ExtraBold, Color.Black),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(colors.green)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                                Text(
                                    String.format(Locale.US, "%.1f MB", mapStatus.hdVectorSizeMb),
                                    style = monoStyle(10.sp, FontWeight.Bold, colors.green)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { TelemetryStore.maps.startHdWorldVectorDownload() },
                            enabled = !mapStatus.isDownloading,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.Black)
                        ) {
                            Text(
                                if (mapStatus.hasHdVectorPack) "RE-DOWNLOAD HD PACK" else "DOWNLOAD",
                                style = monoStyle(11.sp, FontWeight.ExtraBold)
                            )
                        }
                        if (mapStatus.hasHdVectorPack) {
                            OutlinedButton(
                                onClick = { confirmClearHdPack = true },
                                enabled = !mapStatus.isDownloading
                            ) {
                                Text("CLEAR", style = monoStyle(11.sp, FontWeight.Bold, colors.red))
                            }
                        }
                    }
                }

                // 3. Route Corridor & Current View Tiles (Dark Map / Satellite)
                CockpitCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Route Corridor & View Tiles (Z3–Z7)", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                if (hasRoute) {
                                    "Route ${telemetry.depAirport!!.code} → ${telemetry.arrAirport!!.code} or current map view"
                                } else {
                                    "Cache Dark Map or Satellite tiles for the current view or a flight route"
                                },
                                fontSize = 11.sp,
                                color = colors.textMuted
                            )
                        }
                        TextButton(
                            onClick = {
                                showDownloadSheet = false
                                pendingDepAirport = null
                                routePickerStep = "DEP"
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                if (hasRoute) "CHANGE ROUTE" else "SET ROUTE",
                                style = monoStyle(10.sp, FontWeight.ExtraBold, colors.accent)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (hasRoute) {
                                    TelemetryStore.updateMapUiState { it.copy(layerMode = MapLayerMode.DARK_TILES) }
                                    TelemetryStore.maps.startRouteCorridorDownload(
                                        telemetry.depAirport!!, telemetry.arrAirport!!, MapLayerMode.DARK_TILES
                                    )
                                }
                            },
                            enabled = hasRoute && !mapStatus.isDownloading,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accentSoft, contentColor = colors.accent)
                        ) {
                            Text("DARK ROUTE", style = monoStyle(10.sp, FontWeight.ExtraBold))
                        }
                        Button(
                            onClick = {
                                if (hasRoute) {
                                    TelemetryStore.updateMapUiState { it.copy(layerMode = MapLayerMode.SATELLITE) }
                                    TelemetryStore.maps.startRouteCorridorDownload(
                                        telemetry.depAirport!!, telemetry.arrAirport!!, MapLayerMode.SATELLITE
                                    )
                                }
                            },
                            enabled = hasRoute && !mapStatus.isDownloading,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accentSoft, contentColor = colors.accent)
                        ) {
                            Text("SAT ROUTE", style = monoStyle(10.sp, FontWeight.ExtraBold))
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { triggerViewportDownload(MapLayerMode.DARK_TILES) },
                            enabled = !mapStatus.isDownloading,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("DARK VIEW", style = monoStyle(10.sp, FontWeight.ExtraBold, colors.accent))
                        }
                        OutlinedButton(
                            onClick = { triggerViewportDownload(MapLayerMode.SATELLITE) },
                            enabled = !mapStatus.isDownloading,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("SAT VIEW", style = monoStyle(10.sp, FontWeight.ExtraBold, colors.accent))
                        }
                    }
                }

                // 4. Storage Summary & Clear Actions
                CockpitCard {
                    Text("Offline Storage Summary", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Dark Map: ${mapStatus.darkTileCount} tiles (${String.format(Locale.US, "%.1f", mapStatus.darkTileSizeMb)} MB)",
                            style = monoStyle(11.sp, FontWeight.Bold, if (mapStatus.darkTileCount > 0) colors.accent else colors.textMuted),
                            modifier = Modifier.weight(1f)
                        )
                        if (mapStatus.darkTileCount > 0) {
                            TextButton(
                                onClick = {
                                    pendingClearTileLayer = MapLayerMode.DARK_TILES
                                    confirmClearTiles = true
                                },
                                enabled = !mapStatus.isDownloading,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("CLEAR", style = monoStyle(10.sp, FontWeight.Bold, colors.red))
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Satellite: ${mapStatus.satTileCount} tiles (${String.format(Locale.US, "%.1f", mapStatus.satTileSizeMb)} MB)",
                            style = monoStyle(11.sp, FontWeight.Bold, if (mapStatus.satTileCount > 0) colors.accent else colors.textMuted),
                            modifier = Modifier.weight(1f)
                        )
                        if (mapStatus.satTileCount > 0) {
                            TextButton(
                                onClick = {
                                    pendingClearTileLayer = MapLayerMode.SATELLITE
                                    confirmClearTiles = true
                                },
                                enabled = !mapStatus.isDownloading,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("CLEAR", style = monoStyle(10.sp, FontWeight.Bold, colors.red))
                            }
                        }
                    }
                    if (mapStatus.darkTileCount > 0 && mapStatus.satTileCount > 0) {
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedButton(
                            onClick = {
                                pendingClearTileLayer = null
                                confirmClearTiles = true
                            },
                            enabled = !mapStatus.isDownloading,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "CLEAR ALL TILES (${mapStatus.cachedTileCount} • ${String.format(Locale.US, "%.1f", mapStatus.cachedTileSizeMb)} MB)",
                                style = monoStyle(10.sp, FontWeight.Bold, colors.red)
                            )
                        }
                    }
                }

                Text(
                    text = "Map sources: NASA Blue Marble, GEBCO & Black Marble (3D Globe), Natural Earth (vector base), Esri Dark Gray Canvas © Esri, HERE, Garmin, OpenStreetMap contributors (Dark tiles), Imagery © Esri, Maxar, Earthstar Geographics (Satellite tiles).",
                    fontSize = 10.sp,
                    color = colors.textMuted.copy(alpha = 0.85f)
                )
            }
        }
    }

    if (routePickerStep == "DEP") {
        AirportPickerSheet(
            title = "SELECT DEPARTURE AIRPORT",
            onSelect = { apt ->
                pendingDepAirport = apt
                TelemetryStore.setRoute(apt, telemetry.arrAirport)
                routePickerStep = "ARR"
            },
            onDismiss = {
                pendingDepAirport = null
                routePickerStep = null
            },
            onClear = if (telemetry.depAirport != null) {
                {
                    pendingDepAirport = null
                    TelemetryStore.setRoute(null, telemetry.arrAirport)
                    routePickerStep = null
                }
            } else null
        )
    } else if (routePickerStep == "ARR") {
        AirportPickerSheet(
            title = "SELECT ARRIVAL AIRPORT",
            onSelect = { apt ->
                TelemetryStore.setRoute(pendingDepAirport ?: telemetry.depAirport, apt)
                pendingDepAirport = null
                routePickerStep = null
            },
            onDismiss = {
                pendingDepAirport = null
                routePickerStep = null
            },
            onClear = if (telemetry.arrAirport != null) {
                {
                    TelemetryStore.setRoute(pendingDepAirport ?: telemetry.depAirport, null)
                    pendingDepAirport = null
                    routePickerStep = null
                }
            } else null
        )
    }

    if (confirmClearGlobePack) {
        AlertDialog(
            onDismissRequest = { confirmClearGlobePack = false },
            containerColor = colors.surface,
            title = { Text("Clear 3D Globe Pack?", color = colors.textPrimary) },
            text = {
                Text(
                    "Remove the downloaded NASA Blue Marble, GEBCO 3D Elevation, and Black Marble textures and fall back to the offline vector globe?",
                    color = colors.textMuted
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearGlobePack = false
                    TelemetryStore.maps.clearGlobePackAsync()
                }) { Text("CLEAR", color = colors.red) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearGlobePack = false }) { Text("CANCEL", color = colors.textMuted) }
            }
        )
    }

    if (confirmClearHdPack) {
        AlertDialog(
            onDismissRequest = { confirmClearHdPack = false },
            containerColor = colors.surface,
            title = { Text("Clear HD World Map?", color = colors.textPrimary) },
            text = {
                Text(
                    "Remove the downloaded 50m HD vector pack and fall back to the built-in 110m base map?",
                    color = colors.textMuted
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearHdPack = false
                    TelemetryStore.maps.clearHdVectorPackAsync()
                }) { Text("CLEAR", color = colors.red) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHdPack = false }) { Text("CANCEL", color = colors.textMuted) }
            }
        )
    }

    if (confirmClearTiles) {
        val layerToClear = pendingClearTileLayer
        val (dialogTitle, dialogText) = when (layerToClear) {
            MapLayerMode.DARK_TILES -> "Clear Dark Map Tiles?" to
                "Permanently delete all ${mapStatus.darkTileCount} cached offline Dark Map tiles (${String.format(Locale.US, "%.1f", mapStatus.darkTileSizeMb)} MB)?"
            MapLayerMode.SATELLITE -> "Clear Satellite Tiles?" to
                "Permanently delete all ${mapStatus.satTileCount} cached offline Satellite tiles (${String.format(Locale.US, "%.1f", mapStatus.satTileSizeMb)} MB)?"
            null, MapLayerMode.VECTOR, MapLayerMode.GLOBE -> "Clear All Cached Map Tiles?" to
                "Permanently delete all ${mapStatus.cachedTileCount} cached offline Dark and Satellite map tiles (${String.format(Locale.US, "%.1f", mapStatus.cachedTileSizeMb)} MB)?"
        }
        AlertDialog(
            onDismissRequest = {
                confirmClearTiles = false
                pendingClearTileLayer = null
            },
            containerColor = colors.surface,
            title = { Text(dialogTitle, color = colors.textPrimary) },
            text = { Text(dialogText, color = colors.textMuted) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearTiles = false
                    pendingClearTileLayer = null
                    TelemetryStore.maps.clearTileCacheAsync(layerToClear)
                }) { Text("CLEAR", color = colors.red) }
            },
            dismissButton = {
                TextButton(onClick = {
                    confirmClearTiles = false
                    pendingClearTileLayer = null
                }) { Text("CANCEL", color = colors.textMuted) }
            }
        )
    }
}

@Composable
private fun PreFlightChip(
    label: String,
    ready: Boolean,
    onClick: () -> Unit
) {
    val colors = LocalCockpitColors.current
    val tint = if (ready) colors.green else colors.amber
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surface.copy(alpha = 0.94f))
            .border(1.dp, tint.copy(alpha = 0.78f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = monoStyle(10.sp, FontWeight.ExtraBold, tint),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun MapFab(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    highlighted: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val colors = LocalCockpitColors.current
    val borderColor = when {
        !enabled -> colors.border.copy(alpha = 0.4f)
        highlighted -> colors.accent
        else -> colors.border
    }
    val tintColor = when {
        !enabled -> colors.textMuted.copy(alpha = 0.35f)
        highlighted -> colors.accent
        else -> colors.textPrimary
    }
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surface.copy(alpha = if (enabled) 0.92f else 0.65f))
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
    ) {
        Icon(icon, contentDescription = desc, tint = tintColor)
    }
}
