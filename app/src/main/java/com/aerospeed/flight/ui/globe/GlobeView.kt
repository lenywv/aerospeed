package com.aerospeed.flight.ui.globe

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Imperative camera controller allowing Compose UI buttons (Zoom +/-, Fit Route, Recenter)
 * and follow-plane effects to drive [GlobeRenderer] cleanly.
 */
class GlobeController(
    initialLatDeg: Double = 22.0,
    initialLonDeg: Double = 77.1,
    initialDistance: Float = 2.55f
) {
    internal var renderer: GlobeRenderer? = null
    internal var surfaceView: GLSurfaceView? = null

    var lastLatDeg: Double = GlobeMath.clampCameraLatDeg(initialLatDeg)
        internal set
    var lastLonDeg: Double = GlobeMath.wrapLonDeg(initialLonDeg)
        internal set
    var distance: Float by mutableFloatStateOf(
        initialDistance.coerceIn(GlobeRenderer.MIN_CAM_DIST, GlobeRenderer.MAX_CAM_DIST)
    )
        internal set

    fun zoomStep(delta: Float) {
        renderer?.zoomStep(delta)
    }

    fun centerOn(latDeg: Double, lonDeg: Double) {
        lastLatDeg = GlobeMath.clampCameraLatDeg(latDeg)
        lastLonDeg = GlobeMath.wrapLonDeg(lonDeg)
        renderer?.centerOn(lastLatDeg, lastLonDeg)
    }

    fun fitRoute(depLat: Double, depLon: Double, arrLat: Double, arrLon: Double) {
        renderer?.fitRoute(depLat, depLon, arrLat, arrLon)
    }

    fun fitPoints(points: List<Pair<Double, Double>>) {
        renderer?.fitPoints(points)
    }

    fun requestRender() {
        surfaceView?.requestRender()
    }
}

@SuppressLint("ViewConstructor")
private class GlobeSurfaceView(
    context: Context,
    private val renderer: GlobeRenderer,
    private val onManualPan: () -> Unit
) : GLSurfaceView(context) {

    private var scalingInProgress = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                scalingInProgress = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                renderer.zoomByFactor(detector.scaleFactor)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                scalingInProgress = false
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                if (!scalingInProgress && e2.pointerCount == 1) {
                    onManualPan()
                    renderer.panByPixels(-distanceX, -distanceY)
                    return true
                }
                return false
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                renderer.zoomStep(1f)
                return true
            }
        }
    )

    init {
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) {
            gestureDetector.onTouchEvent(event)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            scalingInProgress = false
            performClick()
        } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            scalingInProgress = false
        }
        return true
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }
}

/**
 * Composable wrapper around a native OpenGL ES 3.0 [GLSurfaceView] rendering the 3D Earth globe.
 */
@Composable
fun GlobeView(
    snapshot: GlobeRenderSnapshot,
    controller: GlobeController,
    onManualPan: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnManualPan by rememberUpdatedState(onManualPan)

    val glSurfaceRef = remember { SurfaceHolderRef() }
    val renderer = remember(controller) {
        GlobeRenderer(
            initialLatDeg = controller.lastLatDeg,
            initialLonDeg = controller.lastLonDeg,
            initialDistance = controller.distance,
            onRequestRender = { glSurfaceRef.value?.requestRender() },
            onCameraUpdated = { lat, lon, dist ->
                controller.lastLatDeg = lat
                controller.lastLonDeg = lon
                controller.distance = dist
            }
        ).also { r ->
            controller.renderer = r
        }
    }

    LaunchedEffect(snapshot) {
        renderer.updateState(snapshot)
    }

    DisposableEffect(lifecycleOwner, renderer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glSurfaceRef.value?.onResume()
                Lifecycle.Event.ON_PAUSE -> glSurfaceRef.value?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glSurfaceRef.value?.onPause()
            renderer.release()
            if (controller.renderer === renderer) {
                controller.renderer = null
                controller.surfaceView = null
            }
            glSurfaceRef.value = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            GlobeSurfaceView(
                context = ctx,
                renderer = renderer,
                onManualPan = { currentOnManualPan() }
            ).also { view ->
                glSurfaceRef.value = view
                controller.surfaceView = view
                renderer.updateState(snapshot)
                view.requestRender()
            }
        },
        update = { view ->
            glSurfaceRef.value = view
            controller.surfaceView = view
            view.requestRender()
        }
    )
}

private class SurfaceHolderRef {
    var value: GLSurfaceView? = null
}
