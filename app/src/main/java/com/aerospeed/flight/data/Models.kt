package com.aerospeed.flight.data

import androidx.compose.runtime.Immutable

enum class SpeedUnit(val label: String) {
    KTS("KTS"),
    KMH("KM/H"),
    MPH("MPH"),
    MACH("MACH")
}

enum class AltUnit(val label: String) {
    FT("FT"),
    M("M"),
    FL("FL")
}

enum class FlightPhase(val label: String) {
    STANDBY("STANDBY"),
    GROUND("GROUND"),
    TAXI("TAXI"),
    TAKEOFF("TAKEOFF"),
    CLIMB("CLIMB"),
    CRUISE("CRUISE"),
    DESCENT("DESCENT"),
    APPROACH("APPROACH")
}

enum class CockpitTheme(val label: String) {
    GLASS_CYAN("COCKPIT"),
    NIGHT_RED("NIGHT RED")
}

enum class HudMirrorMode(val label: String) {
    NORMAL("NORMAL"),
    FLIP_V("WINDOW FLIP"),
    FLIP_H("MIRROR H")
}

enum class HudColor(val label: String) {
    GREEN("HUD GREEN"),
    CYAN("CYAN"),
    RED("NIGHT RED")
}

enum class MapLayerMode(val label: String) {
    VECTOR("VECTOR"),
    DARK_TILES("DARK"),
    SATELLITE("SAT"),
    GLOBE("3D")
}

enum class Constellation(val shortCode: String, val displayName: String) {
    GPS("GPS", "GPS (US)"),
    GALILEO("GAL", "Galileo (EU)"),
    GLONASS("GLO", "GLONASS (RU)"),
    BEIDOU("BDS", "BeiDou (CN)"),
    NAVIC("IRN", "NavIC (IN)"),
    QZSS("QZS", "QZSS (JP)"),
    SBAS("SBA", "SBAS"),
    OTHER("OTH", "Other")
}

data class Airport(
    val code: String,
    val name: String,
    val country: String,
    val lat: Double,
    val lon: Double,
    val elevationFt: Int,
    val tzOffsetMin: Int,
    val aliases: String = "",
    val tzId: String? = null
)

data class WorldCity(
    val name: String,
    val country: String,
    val lat: Double,
    val lon: Double,
    val rank: Int
)

data class SatelliteInfo(
    val svid: Int,
    val constellation: Constellation,
    val cn0DbHz: Float,
    val elevationDeg: Float,
    val azimuthDeg: Float,
    val usedInFix: Boolean
)

data class TrackPoint(
    val lat: Double,
    val lon: Double,
    val mslAltM: Double,
    val wgsAltM: Double,
    val speedMs: Double,
    val headingDeg: Double,
    val pressureHpa: Float?,
    val timestampMs: Long,
    val hAccM: Float? = null,
    val vAccM: Float? = null,
    val satsUsed: Int? = null,
    val satsInView: Int? = null,
    val flightPhase: String? = null,
    val altSource: String? = null
)

data class ProfileSample(
    val timestampMs: Long,
    val altM: Double,
    val speedMs: Double
)

data class NearestPlace(
    val name: String,
    val code: String?,
    val distanceNm: Double,
    val bearingFromPlace: String
)

data class FlightRecord(
    val id: Long,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val depCode: String?,
    val arrCode: String?,
    val maxSpeedMs: Double,
    val maxAltM: Double,
    val totalDistM: Double,
    val elapsedSeconds: Long,
    val minG: Float,
    val maxG: Float,
    val pointCount: Int,
    val isSimulated: Boolean
)

data class MapPackStatus(
    val hasHdVectorPack: Boolean = false,
    val hdVectorSizeMb: Float = 0f,
    val hasGlobePack: Boolean = false,
    val globePackSizeMb: Double = 0.0,
    val darkTileCount: Int = 0,
    val darkTileSizeMb: Float = 0f,
    val satTileCount: Int = 0,
    val satTileSizeMb: Float = 0f,
    val corridorCachedTiles: Int = 0,
    val corridorTotalTiles: Int = 0,
    val corridorRouteKey: String = "",
    val isDownloading: Boolean = false,
    val downloadLabel: String = "",
    val downloadProgress: Float = 0f,
    val lastMessage: String = ""
) {
    val cachedTileCount: Int get() = darkTileCount + satTileCount
    val cachedTileSizeMb: Float get() = darkTileSizeMb + satTileSizeMb
}

data class TelemetryState(
    // GPS Fix
    val hasFix: Boolean = false,
    val hasAltitude: Boolean = false,
    val isSimulating: Boolean = false,
    val isEstimated: Boolean = false,
    val estimatedAgeSec: Long = 0L,
    val estimatedAnchorLat: Double? = null,
    val estimatedAnchorLon: Double? = null,
    val isTrackingActive: Boolean = false,
    val isRecording: Boolean = false,
    val gpsStatusLabel: String = "SEARCHING GPS",
    val gpsAccuracyM: Float = 0f,
    val lastFixEpochMs: Long = 0L,
    val searchStartEpochMs: Long = System.currentTimeMillis(),
    val lat: Double = 22.0,
    val lon: Double = 77.1,
    // Speed & Altitude
    val groundSpeedMs: Double = 0.0,
    val smoothedEtaSpeedMs: Double = 0.0,
    val maxSpeedMs: Double = 0.0,
    val maxMach: Double = 0.0,
    val wgsAltM: Double = 0.0,
    val mslAltM: Double = 0.0,
    val geoidOffsetM: Double = 0.0,
    val altSourceLabel: String = "EGM96",
    val useMslCorrection: Boolean = true,
    val maxAltM: Double = 0.0,
    val hasMaxAlt: Boolean = false,
    val vsiFpm: Double = 0.0,
    val trackDeg: Double? = null,
    val flightPhase: FlightPhase = FlightPhase.STANDBY,
    // Satellites (raw GNSS)
    val satellites: List<SatelliteInfo> = emptyList(),
    val satellitesInUse: Int = 0,
    val satellitesInView: Int = 0,
    // Session Stats
    val totalDistanceM: Double = 0.0,
    val elapsedSeconds: Long = 0L,
    val recordedPointCount: Int = 0,
    val activeFlightId: Long? = null,
    val liveTrail: List<TrackPoint> = emptyList(),
    val profileSamples: List<ProfileSample> = emptyList(),
    // Route & Nearest Place
    val depAirport: Airport? = null,
    val arrAirport: Airport? = null,
    val routeArc: List<Pair<Double, Double>> = emptyList(),
    val nearestPlace: NearestPlace? = null,
    // Preferences
    val speedUnit: SpeedUnit = SpeedUnit.KTS,
    val altUnit: AltUnit = AltUnit.FT,
    val cockpitTheme: CockpitTheme = CockpitTheme.GLASS_CYAN,
    val keepScreenOn: Boolean = true,
    val batterySaverDim: Boolean = false,
    val deadReckoningEnabled: Boolean = true,
    val hudOpen: Boolean = false,
    val hudMirrorMode: HudMirrorMode = HudMirrorMode.FLIP_V,
    val hudColor: HudColor = HudColor.GREEN
) {
    val activeAltM: Double
        get() = if (useMslCorrection) mslAltM else wgsAltM
}

@Immutable
data class SensorTelemetry(
    val hasBarometer: Boolean = false,
    val cabinPressureHpa: Float? = null,
    val cabinAltFt: Double? = null,
    val cabinVsiFpm: Double = 0.0,
    val gForce: Float = 1.0f,
    val gMin: Float = 1.0f,
    val gMax: Float = 1.0f
)

@Immutable
data class MapUiState(
    val layerMode: MapLayerMode = MapLayerMode.VECTOR,
    val showTerminator: Boolean = true,
    val centerX: Double = AviationMath.lonToMercatorX(77.1),
    val centerY: Double = AviationMath.latToMercatorY(22.0),
    val zoomLevel: Double = 3.2,
    val followPlane: Boolean = true
)

@Immutable
data class SavedFlightTrack(
    val flight: FlightRecord,
    val points: List<TrackPoint>,
    val depAirport: Airport? = null,
    val arrAirport: Airport? = null
)
