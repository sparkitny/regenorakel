package de.regenorakel

import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

data class RainCheckResult(
    val isRainingNow: Boolean,
    val approachingInMinutes: Int?,
    val approachingLocalTime: String?,
    val providerName: String,
    val successfulChecks: Int,
    val totalChecks: Int
)

object RainForecastChecker {

    // Standard Zoom-8 Web Mercator 256x256 tile (native EPSG:3857, cache-friendly on DWD GeoServer)
    private const val TILE_ZOOM = 8
    private const val TILE_SIZE = 256
    private const val ORIGIN_SHIFT = 20037508.342789244 // Math.PI * 6378137.0

    // ±12 px around user's exact pixel inside the Zoom-8 tile (~7-8 km radius)
    private const val PIXEL_RADIUS = 12
    private const val MIN_RAIN_PIXELS = 2
    private const val ALPHA_THRESHOLD = 15
    private const val TIMEOUT_MS = 14_000
    private const val USER_AGENT = "Regenorakel-Android/1.0"

    private val LOCAL_ZONE: ZoneId = ZoneId.systemDefault()
    private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm").withZone(LOCAL_ZONE)

    suspend fun checkForApproachingRain(
        location: UserLocation,
        providerMode: RadarProviderMode = RadarProviderMode.AUTO,
        referenceNow: Instant = Instant.now()
    ): RainCheckResult = withContext(Dispatchers.IO) {
        val provider = RadarProvider.resolveForForecastAlert(providerMode, location)
        val baseInstant = provider.floorBaseInstant(referenceNow)

        // Compute standard Zoom-8 Web Mercator tile BBOX + user's exact pixel (px, py) inside it
        val worldPx = TILE_SIZE.toDouble() * (1 shl TILE_ZOOM)
        val xNorm = (location.longitude + 180.0) / 360.0
        val latRad = Math.toRadians(location.latitude)
        val yNorm = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / Math.PI) / 2.0

        val worldX = xNorm * worldPx
        val worldY = yNorm * worldPx
        val tileX = floor(worldX / TILE_SIZE).toInt()
        val tileY = floor(worldY / TILE_SIZE).toInt()
        val userPx = (worldX - tileX * TILE_SIZE).toInt().coerceIn(0, TILE_SIZE - 1)
        val userPy = (worldY - tileY * TILE_SIZE).toInt().coerceIn(0, TILE_SIZE - 1)

        val tileTopLeftX = tileX * TILE_SIZE.toDouble()
        val tileTopLeftY = tileY * TILE_SIZE.toDouble()
        val minX = (tileTopLeftX / worldPx) * 2.0 * ORIGIN_SHIFT - ORIGIN_SHIFT
        val maxX = ((tileTopLeftX + TILE_SIZE) / worldPx) * 2.0 * ORIGIN_SHIFT - ORIGIN_SHIFT
        val maxY = ORIGIN_SHIFT - (tileTopLeftY / worldPx) * 2.0 * ORIGIN_SHIFT
        val minY = ORIGIN_SHIFT - ((tileTopLeftY + TILE_SIZE) / worldPx) * 2.0 * ORIGIN_SHIFT
        val bbox = String.format(Locale.US, "%.2f,%.2f,%.2f,%.2f", minX, minY, maxX, maxY)

        val offsetsToCheck = listOf(0) + provider.alertForecastOffsetsMinutes

        // Run all offset checks in parallel so total check finishes in 1 round-trip
        val results: List<Pair<Int, Boolean?>> = coroutineScope {
            offsetsToCheck.map { offset ->
                async {
                    val targetInstant = baseInstant.plus(offset.toLong(), ChronoUnit.MINUTES)
                    val iso = RadarProvider.formatIsoUtc(targetInstant)
                    offset to hasRainAtPixel(provider, bbox, userPx, userPy, iso)
                }
            }.awaitAll()
        }

        val successfulChecks = results.count { it.second != null }
        val isRainingNow = results.firstOrNull { it.first == 0 }?.second == true

        val firstForecastRain = results
            .filter { it.first > 0 && it.second == true }
            .minByOrNull { it.first }

        val approachingOffset = firstForecastRain?.first
        val approachingTime = approachingOffset?.let { offset ->
            val targetInstant = baseInstant.plus(offset.toLong(), ChronoUnit.MINUTES)
            "${LOCAL_TIME_FORMATTER.format(targetInstant)} Uhr"
        }

        RainCheckResult(
            isRainingNow = isRainingNow,
            approachingInMinutes = approachingOffset,
            approachingLocalTime = approachingTime,
            providerName = provider.shortName,
            successfulChecks = successfulChecks,
            totalChecks = offsetsToCheck.size
        )
    }

    /**
     * Returns true if rain pixels exist around (centerPx, centerPy), false if dry,
     * or null if the network request failed/timed out.
     */
    private fun hasRainAtPixel(
        provider: RadarProvider,
        bbox: String,
        centerPx: Int,
        centerPy: Int,
        isoTimestampUtc: String
    ): Boolean? {
        val urlString = provider.buildWmsImageUrl(
            srs = "EPSG:3857",
            bbox = bbox,
            size = TILE_SIZE,
            isoTimestampUtc = isoTimestampUtc
        )

        return runCatching {
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return@runCatching null
                val contentType = connection.contentType.orEmpty()
                if (!contentType.startsWith("image/")) return@runCatching null
                val bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) }
                    ?: return@runCatching null
                try {
                    val startX = max(0, centerPx - PIXEL_RADIUS)
                    val endX = min(bitmap.width - 1, centerPx + PIXEL_RADIUS)
                    val startY = max(0, centerPy - PIXEL_RADIUS)
                    val endY = min(bitmap.height - 1, centerPy + PIXEL_RADIUS)

                    var rainPixels = 0
                    for (y in startY..endY) {
                        for (x in startX..endX) {
                            if (Color.alpha(bitmap.getPixel(x, y)) > ALPHA_THRESHOLD) {
                                rainPixels++
                                if (rainPixels >= MIN_RAIN_PIXELS) return@runCatching true
                            }
                        }
                    }
                    false
                } finally {
                    bitmap.recycle()
                }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
    }
}
