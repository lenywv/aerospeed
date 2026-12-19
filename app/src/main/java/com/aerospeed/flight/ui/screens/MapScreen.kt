package com.aerospeed.flight.ui.screens

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.*
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle
import kotlinx.coroutines.launch
import kotlin.math.*

/**
 * Full-screen true Web Mercator Offline Moving Map:
 * - Zero aspect-ratio distortion (unlike equirectangular)
 * - Uses tiny built-in 110m vector base out-of-the-box OR on-demand downloaded 50m HD pack
 *   (coastlines, country borders, lakes, 1,200+ world cities)
 * - Seamlessly overlays offline cached Dark / Satellite tiles underneath when downloaded,
 *   automatically falling back to crisp vector rendering wherever tiles are absent
 * - Renders live astronomical Day/Night Solar Terminator, Great Circle arc, and flight trail
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(telemetry: TelemetryState) {
    val colors = LocalCockpitColors.current
    val mapStatus by TelemetryStore.maps.status.collectAsState()
    val tileRevision by TelemetryStore.maps.tileRevision.collectAsState()
    val scope = rememberCoroutineScope()

    var layerMode by remember { mutableStateOf(MapLayerMode.VECTOR) }
    var showTerminator by remember { mutableStateOf(true) }
    var showDownloadSheet by remember { mutableStateOf(false) }

    // Camera state in normalized Web Mercator coordinates [0..1]
    var centerX by remember { mutableDoubleStateOf(AviationMath.lonToMercatorX(77.1)) }
    var centerY by remember { mutableDoubleStateOf(AviationMath.latToMercatorY(22.0)) }
    var zoomLevel by remember { mutableDoubleStateOf(3.2) } // Web Mercator zoom (1.0 .. 11.0)
    var followPlane by remember { mutableStateOf(true) }

    LaunchedEffect(telemetry.lat, telemetry.lon, telemetry.hasFix, telemetry.isSimulating, followPlane) {
        if (followPlane && (telemetry.hasFix || telemetry.isSimulating)) {
            centerX = AviationMath.lonToMercatorX(telemetry.lon)
            centerY = AviationMath.latToMercatorY(telemetry.lat)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(colors.ocean)) {
        // Main Web Mercator Canvas
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        followPlane = false
                        if (zoom != 1f) {
                            zoomLevel = (zoomLevel + ln(zoom.toDouble()) / ln(2.0)).coerceIn(1.2, 11.0)
                        }
                        val worldPx = 256.0 * 2.0.pow(zoomLevel)
                        centerX = ((centerX - pan.x / worldPx) % 1.0 + 1.0) % 1.0
                        centerY = (centerY - pan.y / worldPx).coerceIn(0.05, 0.95)
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val worldPx = 256.0 * 2.0.pow(zoomLevel)

            fun mercToScreenX(mx: Double): Float {
                var dx = mx - centerX
                while (dx > 0.5) dx -= 1.0
                while (dx < -0.5) dx += 1.0
                return (w / 2.0 + dx * worldPx).toFloat()
            }

            fun mercToScreenY(my: Double): Float = (h / 2.0 + (my - centerY) * worldPx).toFloat()

            fun lonLatToScreen(lon: Double, lat: Double): Offset =
                Offset(mercToScreenX(AviationMath.lonToMercatorX(lon)), mercToScreenY(AviationMath.latToMercatorY(lat)))

            // 1. Ocean background
            drawRect(color = colors.ocean)

            // 2. Graticule lines
            val gridStep = if (zoomLevel >= 5.0) 10 else if (zoomLevel >= 3.0) 20 else 30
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

            // 3. Vector Base Layer (always drawn underneath so any missing tile falls back seamlessly!)
            val landPolys = TelemetryStore.assets.activeLandPolygons
            val shifts = floatArrayOf(-1f, 0f, 1f)
            for (shift in shifts) {
                val leftEdge = (w / 2.0 + (shift - centerX) * worldPx).toFloat()
                val rightEdge = (w / 2.0 + (shift + 1.0 - centerX) * worldPx).toFloat()
                if (rightEdge < 0f || leftEdge > w) continue

                for (ring in landPolys) {
                    val path = Path()
                    var idx = 0
                    while (idx < ring.size - 1) {
                        val lon = ring[idx].toDouble()
                        val lat = ring[idx + 1].toDouble()
                        val mx = AviationMath.lonToMercatorX(lon) + shift
                        val sx = (w / 2.0 + (mx - centerX) * worldPx).toFloat()
                        val sy = mercToScreenY(AviationMath.latToMercatorY(lat))
                        if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
                        idx += 2
                    }
                    path.close()
                    drawPath(path, color = colors.landFill)
                    drawPath(path, color = colors.landStroke, style = Stroke(width = 1.2f))
                }

                // HD Lakes (if 50m pack downloaded)
                for (ring in TelemetryStore.assets.hdLakePolygons) {
                    val path = Path()
                    var idx = 0
                    while (idx < ring.size - 1) {
                        val mx = AviationMath.lonToMercatorX(ring[idx].toDouble()) + shift
                        val sx = (w / 2.0 + (mx - centerX) * worldPx).toFloat()
                        val sy = mercToScreenY(AviationMath.latToMercatorY(ring[idx + 1].toDouble()))
                        if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
                        idx += 2
                    }
                    path.close()
                    drawPath(path, color = colors.lakeFill)
                }

                // HD Country Borders (if 50m pack downloaded)
                for (line in TelemetryStore.assets.hdBorderLines) {
                    val path = Path()
                    var idx = 0
                    while (idx < line.size - 1) {
                        val mx = AviationMath.lonToMercatorX(line[idx].toDouble()) + shift
                        val sx = (w / 2.0 + (mx - centerX) * worldPx).toFloat()
                        val sy = mercToScreenY(AviationMath.latToMercatorY(line[idx + 1].toDouble()))
                        if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
                        idx += 2
                    }
                    drawPath(path, color = colors.borderLine, style = Stroke(width = 1f))
                }
            }

            // 4. Optional Offline Cached Raster Tile Overlay (zero network calls!)
            if (layerMode != MapLayerMode.VECTOR) {
                @Suppress("UNUSED_EXPRESSION")
                tileRevision // Trigger redraw as background tile decodes complete
                val z = zoomLevel.roundToInt().coerceIn(2, 9)
                val n = 1 shl z
                val tileSizePx = (worldPx / n).toFloat()
                val minTx = floor(((centerX - (w / 2.0) / worldPx) * n)).toInt() - 1
                val maxTx = ceil(((centerX + (w / 2.0) / worldPx) * n)).toInt() + 1
                val minTy = floor(((centerY - (h / 2.0) / worldPx) * n)).toInt().coerceIn(0, n - 1)
                val maxTy = ceil(((centerY + (h / 2.0) / worldPx) * n)).toInt().coerceIn(0, n - 1)

                val dstRect = RectF()
                val srcRect = Rect()
                for (txRaw in minTx..maxTx) {
                    val tx = ((txRaw % n) + n) % n
                    val screenLeft = (w / 2.0 + (txRaw.toDouble() / n - centerX) * worldPx).toFloat()
                    for (ty in minTy..maxTy) {
                        val bmp = TelemetryStore.maps.getCachedTileBitmap(layerMode, z, tx, ty) ?: continue
                        val screenTop = (h / 2.0 + (ty.toDouble() / n - centerY) * worldPx).toFloat()
                        srcRect.set(0, 0, bmp.width, bmp.height)
                        dstRect.set(screenLeft, screenTop, screenLeft + tileSizePx + 0.5f, screenTop + tileSizePx + 0.5f)
                        drawContext.canvas.nativeCanvas.drawBitmap(bmp, srcRect, dstRect, null)
                    }
                }
            }

            // 5. Real-Time Day/Night Solar Terminator Overlay (pure astronomical math!)
            if (showTerminator) {
                val (declDeg, subLonDeg) = AviationMath.subsolarPoint(System.currentTimeMillis())
                val nightPath = Path()
                val steps = 72
                val northNight = declDeg < 0
                val poleY = if (northNight) 0f else h
                var started = false
                for (i in 0..steps) {
                    val sx = (i.toFloat() / steps) * w
                    val mx = ((centerX + (sx - w / 2.0) / worldPx) % 1.0 + 1.0) % 1.0
                    val lon = AviationMath.mercatorXToLon(mx)
                    val termLat = AviationMath.terminatorLatForLon(lon, declDeg, subLonDeg)
                    val sy = mercToScreenY(AviationMath.latToMercatorY(termLat)).coerceIn(0f, h)
                    if (!started) {
                        nightPath.moveTo(sx, sy)
                        started = true
                    } else {
                        nightPath.lineTo(sx, sy)
                    }
                }
                nightPath.lineTo(w, poleY)
                nightPath.lineTo(0f, poleY)
                nightPath.close()
                drawPath(nightPath, color = Color(0x5500030A))
            }

            // 6. Planned Great Circle Route Arc (antimeridian-safe!)
            if (telemetry.routeArc.size >= 2) {
                val arcPath = Path()
                var prevX = Float.NaN
                for (i in telemetry.routeArc.indices) {
                    val (lat, lon) = telemetry.routeArc[i]
                    val pt = lonLatToScreen(lon, lat)
                    if (i == 0 || (!prevX.isNaN() && abs(pt.x - prevX) > w * 0.45f)) {
                        arcPath.moveTo(pt.x, pt.y)
                    } else {
                        arcPath.lineTo(pt.x, pt.y)
                    }
                    prevX = pt.x
                }
                drawPath(
                    path = arcPath,
                    color = colors.amber.copy(alpha = 0.85f),
                    style = Stroke(
                        width = 2.2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                    )
                )
            }

            // 7. World Cities (from HD 50m pack when zoomed in) & Major Airports
            val labelPaint = Paint().apply {
                isAntiAlias = true
                typeface = Typeface.MONOSPACE
                isFakeBoldText = true
            }

            if (zoomLevel >= 3.8 && TelemetryStore.assets.hdCities.isNotEmpty()) {
                val maxRank = when {
                    zoomLevel >= 7.0 -> 10
                    zoomLevel >= 5.5 -> 6
                    else -> 3
                }
                labelPaint.textSize = 9.dp.toPx()
                labelPaint.color = colors.textMuted.toArgb()
                for (city in TelemetryStore.assets.hdCities) {
                    if (city.rank > maxRank) continue
                    val pt = lonLatToScreen(city.lon, city.lat)
                    if (pt.x < -30f || pt.x > w + 30f || pt.y < -20f || pt.y > h + 20f) continue
                    drawCircle(colors.textMuted.copy(alpha = 0.65f), 2.dp.toPx(), pt)
                    if (zoomLevel >= 4.6 || city.rank <= 2) {
                        drawContext.canvas.nativeCanvas.drawText(city.name, pt.x + 5.dp.toPx(), pt.y + 3.dp.toPx(), labelPaint)
                    }
                }
            }

            for (apt in TelemetryStore.assets.airports) {
                val isRouteEnd = apt.code == telemetry.depAirport?.code || apt.code == telemetry.arrAirport?.code
                if (!isRouteEnd && zoomLevel < 3.6) continue
                val pt = lonLatToScreen(apt.lon, apt.lat)
                if (pt.x < -40f || pt.x > w + 40f || pt.y < -20f || pt.y > h + 20f) continue

                drawCircle(
                    color = if (isRouteEnd) colors.amber else colors.accent.copy(alpha = 0.7f),
                    radius = if (isRouteEnd) 4.5.dp.toPx() else 2.3.dp.toPx(),
                    center = pt
                )
                if (isRouteEnd || zoomLevel >= 4.4) {
                    labelPaint.textSize = if (isRouteEnd) 11.dp.toPx() else 9.dp.toPx()
                    labelPaint.color = if (isRouteEnd) colors.amber.toArgb() else colors.accent.copy(alpha = 0.85f).toArgb()
                    val txt = if (isRouteEnd || zoomLevel >= 6.2) "${apt.code} ${apt.name}" else apt.code
                    drawContext.canvas.nativeCanvas.drawText(txt, pt.x + 6.dp.toPx(), pt.y + 3.dp.toPx(), labelPaint)
                }
            }

            // 8. Live Recorded Flight Trail (antimeridian-safe)
            if (telemetry.liveTrail.size >= 2) {
                val trailPath = Path()
                var prevX = Float.NaN
                for (i in telemetry.liveTrail.indices) {
                    val p = telemetry.liveTrail[i]
                    val pt = lonLatToScreen(p.lon, p.lat)
                    if (i == 0 || (!prevX.isNaN() && abs(pt.x - prevX) > w * 0.45f)) {
                        trailPath.moveTo(pt.x, pt.y)
                    } else {
                        trailPath.lineTo(pt.x, pt.y)
                    }
                    prevX = pt.x
                }
                drawPath(trailPath, color = colors.accent, style = Stroke(width = 3.dp.toPx()))
            }

            // 9. Aircraft Icon + Range Ring
            if (telemetry.hasFix || telemetry.isSimulating) {
                val pos = lonLatToScreen(telemetry.lon, telemetry.lat)
                drawCircle(
                    color = colors.accent.copy(alpha = 0.25f),
                    radius = 22.dp.toPx(),
                    center = pos,
                    style = Stroke(width = 1.2.dp.toPx())
                )
                rotate(degrees = (telemetry.trackDeg ?: 0.0).toFloat(), pivot = pos) {
                    val s = 1.15.dp.toPx()
                    val plane = Path().apply {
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
                    drawPath(plane, color = Color.White)
                }
            }
        }

        // Top Floating Map Controls Bar
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Layer Selector
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surface.copy(alpha = 0.92f))
                    .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                    .padding(3.dp)
            ) {
                MapLayerMode.entries.forEach { m ->
                    val active = layerMode == m
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (active) colors.accent else Color.Transparent)
                            .clickable { layerMode = m }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = m.label,
                            style = monoStyle(10.sp, FontWeight.ExtraBold, if (active) Color.Black else colors.textMuted)
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // Day/Night Terminator toggle
                IconButton(
                    onClick = { showTerminator = !showTerminator },
                    modifier = Modifier
                        .size(36.dp)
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
                Row(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surface.copy(alpha = 0.92f))
                        .border(1.dp, colors.accent.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                        .clickable {
                            TelemetryStore.maps.refreshStatus()
                            showDownloadSheet = true
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (mapStatus.hasHdVectorPack) "HD OK" else "GET MAPS",
                        style = monoStyle(10.sp, FontWeight.ExtraBold, colors.accent)
                    )
                }
            }
        }

        // Right-Side Floating Zoom & Recenter Controls
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MapFab(icon = Icons.Default.Add, desc = "Zoom in") {
                zoomLevel = (zoomLevel + 0.85).coerceAtMost(11.0)
            }
            MapFab(icon = Icons.Default.Remove, desc = "Zoom out") {
                zoomLevel = (zoomLevel - 0.85).coerceAtLeast(1.2)
            }
            MapFab(
                icon = Icons.Default.MyLocation,
                desc = "Recenter",
                highlighted = followPlane
            ) {
                followPlane = true
                if (telemetry.hasFix || telemetry.isSimulating) {
                    centerX = AviationMath.lonToMercatorX(telemetry.lon)
                    centerY = AviationMath.latToMercatorY(telemetry.lat)
                }
            }
        }

        // Bottom Map Status HUD Strip
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(10.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surface.copy(alpha = 0.90f))
                .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val baseStr = if (mapStatus.hasHdVectorPack) "HD 50M VECTOR" else "LITE 110M VECTOR"
            val hudLeft = if (layerMode == MapLayerMode.VECTOR) {
                "$baseStr • Z${String.format("%.1f", zoomLevel)}"
            } else {
                "${layerMode.label} (${mapStatus.cachedTileCount} TILES) • Z${String.format("%.1f", zoomLevel)}"
            }
            Text(hudLeft, style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted))
            Text(
                text = if (followPlane) "LOCKED" else "FREE PAN",
                style = monoStyle(10.sp, FontWeight.ExtraBold, if (followPlane) colors.green else colors.amber)
            )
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
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "OFFLINE MAP PACKS (DOWNLOAD ON WI-FI)",
                    style = monoStyle(12.sp, FontWeight.ExtraBold, colors.accent),
                    letterSpacing = 1.sp
                )
                Text(
                    "AeroSpeed ships with a tiny 76 KB world map to keep the APK small. Download HD maps into phone storage once for permanent 100% offline flight maps.",
                    fontSize = 12.sp,
                    color = colors.textMuted
                )

                // Pack 1: HD 50m World Vector Pack
                CockpitCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("HD 50m World Vector Map", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                "Sharp coastlines, country borders, lakes & 1,200+ cities (~1.8 MB on disk)",
                                fontSize = 11.sp,
                                color = colors.textMuted
                            )
                        }
                        if (mapStatus.hasHdVectorPack) {
                            Text(
                                String.format("%.1f MB", mapStatus.hdVectorSizeMb),
                                style = monoStyle(11.sp, FontWeight.Bold, colors.green)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { scope.launch { TelemetryStore.maps.downloadHdWorldVectorPack() } },
                            enabled = !mapStatus.isDownloading,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.Black)
                        ) {
                            Text(
                                if (mapStatus.hasHdVectorPack) "RE-DOWNLOAD HD PACK" else "DOWNLOAD HD WORLD",
                                style = monoStyle(11.sp, FontWeight.ExtraBold)
                            )
                        }
                        if (mapStatus.hasHdVectorPack) {
                            OutlinedButton(
                                onClick = { scope.launch { TelemetryStore.maps.clearHdVectorPack() } },
                                enabled = !mapStatus.isDownloading
                            ) {
                                Text("CLEAR", style = monoStyle(11.sp, FontWeight.Bold, colors.red))
                            }
                        }
                    }
                }

                // Pack 2: Route Corridor Tile Pack
                CockpitCard {
                    val hasRoute = telemetry.depAirport != null && telemetry.arrAirport != null
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Route Corridor Tile Pack (Z3–Z7)", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                if (hasRoute) "Download Dark or Satellite tiles along ${telemetry.depAirport!!.code} → ${telemetry.arrAirport!!.code}"
                                else "Set a From & To route in Cockpit or Flights first",
                                fontSize = 11.sp,
                                color = colors.textMuted
                            )
                        }
                        Text(
                            "${mapStatus.cachedTileCount} tiles",
                            style = monoStyle(11.sp, FontWeight.Bold, colors.accent)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (hasRoute) {
                                    layerMode = MapLayerMode.DARK_TILES
                                    scope.launch {
                                        TelemetryStore.maps.downloadRouteCorridorTiles(
                                            telemetry.depAirport!!, telemetry.arrAirport!!, MapLayerMode.DARK_TILES
                                        )
                                    }
                                }
                            },
                            enabled = hasRoute && !mapStatus.isDownloading,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accentSoft, contentColor = colors.accent)
                        ) {
                            Text("DARK CORRIDOR", style = monoStyle(10.sp, FontWeight.ExtraBold))
                        }
                        Button(
                            onClick = {
                                if (hasRoute) {
                                    layerMode = MapLayerMode.SATELLITE
                                    scope.launch {
                                        TelemetryStore.maps.downloadRouteCorridorTiles(
                                            telemetry.depAirport!!, telemetry.arrAirport!!, MapLayerMode.SATELLITE
                                        )
                                    }
                                }
                            },
                            enabled = hasRoute && !mapStatus.isDownloading,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accentSoft, contentColor = colors.accent)
                        ) {
                            Text("SAT CORRIDOR", style = monoStyle(10.sp, FontWeight.ExtraBold))
                        }
                        if (mapStatus.cachedTileCount > 0) {
                            OutlinedButton(
                                onClick = { scope.launch { TelemetryStore.maps.clearTileCache() } },
                                enabled = !mapStatus.isDownloading,
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Text("CLR", style = monoStyle(10.sp, FontWeight.Bold, colors.red))
                            }
                        }
                    }
                }

                if (mapStatus.isDownloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(mapStatus.downloadLabel, style = monoStyle(11.sp, FontWeight.Bold, colors.accent))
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
                    Text(mapStatus.lastMessage, style = monoStyle(11.sp, FontWeight.Bold, colors.green))
                }
            }
        }
    }
}

@Composable
private fun MapFab(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val colors = LocalCockpitColors.current
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surface.copy(alpha = 0.92f))
            .border(1.dp, if (highlighted) colors.accent else colors.border, RoundedCornerShape(10.dp))
    ) {
        Icon(icon, contentDescription = desc, tint = if (highlighted) colors.accent else colors.textPrimary)
    }
}
