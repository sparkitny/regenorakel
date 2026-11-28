package de.regenorakel

import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

data class RainCheckResult(
    val isRainingNow: Boolean,
    val approachingInMinutes: Int?,
    val approachingLocalTime: String?
)

object RainForecastChecker {

    private const val DWD_WMS_BASE_URL = "https://maps.dwd.de/geoserver/dwd/wms"
    private const val DWD_RADAR_LAYER = "dwd:Radar_rv_product_1x1km_ger"

    // ~8 km radius around the user's position
    private const val LAT_DELTA = 0.07
    private const val LON_DELTA = 0.11
    private const val TILE_SIZE = 16
    private const val MIN_RAIN_PIXELS = 4
    private const val ALPHA_THRESHOLD = 20

    private val FORECAST_OFFSETS_MIN = listOf(10, 20, 30, 45, 60, 90, 120)
    private val BERLIN_ZONE: ZoneId = ZoneId.of("Europe/Berlin")
    private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm").withZone(BERLIN_ZONE)

    suspend fun checkForApproachingRain(
        location: UserLocation,
        referenceNow: Instant = Instant.now()
    ): RainCheckResult = withContext(Dispatchers.IO) {
        val utcNow = referenceNow.truncatedTo(ChronoUnit.MINUTES).atZone(ZoneOffset.UTC)
        val flooredMinute = (utcNow.minute / 5) * 5
        val baseInstant = utcNow
            .withMinute(flooredMinute)
            .withSecond(0)
            .withNano(0)
            .toInstant()

        val nowIso = DateTimeFormatter.ISO_INSTANT.format(baseInstant)
        val isRainingNow = hasRainPixelsAt(location, nowIso)

        var approachingOffset: Int? = null
        var approachingTime: String? = null

        for (offset in FORECAST_OFFSETS_MIN) {
            val targetInstant = baseInstant.plus(offset.toLong(), ChronoUnit.MINUTES)
            val iso = DateTimeFormatter.ISO_INSTANT.format(targetInstant)
            if (hasRainPixelsAt(location, iso)) {
                approachingOffset = offset
                approachingTime = "${LOCAL_TIME_FORMATTER.format(targetInstant)} Uhr"
                break
            }
        }

        RainCheckResult(
            isRainingNow = isRainingNow,
            approachingInMinutes = approachingOffset,
            approachingLocalTime = approachingTime
        )
    }

    private fun hasRainPixelsAt(location: UserLocation, isoTimestampUtc: String): Boolean {
        val minLon = location.longitude - LON_DELTA
        val minLat = location.latitude - LAT_DELTA
        val maxLon = location.longitude + LON_DELTA
        val maxLat = location.latitude + LAT_DELTA
        val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", minLon, minLat, maxLon, maxLat)

        val urlString = "$DWD_WMS_BASE_URL" +
            "?SERVICE=WMS&VERSION=1.1.1&REQUEST=GetMap" +
            "&FORMAT=image/png&TRANSPARENT=true" +
            "&LAYERS=$DWD_RADAR_LAYER" +
            "&SRS=EPSG:4326" +
            "&WIDTH=$TILE_SIZE&HEIGHT=$TILE_SIZE" +
            "&BBOX=$bbox" +
            "&TIME=$isoTimestampUtc"

        return runCatching {
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                requestMethod = "GET"
            }
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return@runCatching false
                val bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) }
                    ?: return@runCatching false
                try {
                    var rainPixels = 0
                    for (y in 0 until bitmap.height) {
                        for (x in 0 until bitmap.width) {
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
        }.getOrDefault(false)
    }
}
