package de.regenorakel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

data class RenderedWidgetFrame(
    val bitmap: Bitmap,
    val timeLabel: String,
    val offsetLabel: String
)

object RadarWidgetRenderer {

    // 256x256 RGB_565 = 128 KB per frame -> 5 frames = 640 KB (safely under Android 1 MB Binder limit)
    private const val CANVAS_SIZE = 256
    private const val TILE_SIZE = 256
    private const val ORIGIN_SHIFT = 20037508.342789244 // Math.PI * 6378137.0

    private const val GERMANY_LAT = 51.1657
    private const val GERMANY_LON = 10.4515

    private const val OPENFREEMAP_POSITRON_STYLE_URL =
        "https://tiles.openfreemap.org/styles/positron"
    private const val OPENFREEMAP_LIBERTY_STYLE_URL =
        "https://tiles.openfreemap.org/styles/liberty"

    // Official German Federal Agency for Cartography and Geodesy (BKG) Open Data fallback (dl-de/by-2-0)
    private const val BKG_TOPPLUS_WMS_URL = "https://sgx.geodatenzentrum.de/wms_topplus_open"
    private const val DWD_WMS_BASE_URL = "https://maps.dwd.de/geoserver/dwd/wms"
    private const val DWD_RADAR_LAYER = "dwd:Radar_rv_product_1x1km_ger"
    private const val USER_AGENT = "Regenorakel-Android/1.0"

    // 5 frames covering Now + 2-hour DWD forecast in 30-minute steps
    val FORECAST_OFFSETS_MIN = listOf(0, 30, 60, 90, 120)

    private val BERLIN_ZONE: ZoneId = ZoneId.of("Europe/Berlin")
    private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm").withZone(BERLIN_ZONE)

    // In-memory cache of last rendered frames for instant Play/Pause toggling
    @Volatile
    var lastRenderedFrames: List<RenderedWidgetFrame> = emptyList()
        private set

    suspend fun renderForecastFrames(
        context: Context,
        location: UserLocation?,
        basemapType: BasemapType,
        zoom: Int,
        referenceNow: Instant = Instant.now()
    ): List<RenderedWidgetFrame> = withContext(Dispatchers.IO) {
        val centerLat = location?.latitude ?: GERMANY_LAT
        val centerLon = location?.longitude ?: GERMANY_LON
        val clampedZoom = zoom.coerceIn(AppPreferences.MIN_WIDGET_ZOOM, AppPreferences.MAX_WIDGET_ZOOM)

        val worldPx = TILE_SIZE.toDouble() * (1 shl clampedZoom)
        val viewportWorldPx = 512.0
        val xNorm = (centerLon + 180.0) / 360.0
        val latRad = Math.toRadians(centerLat)
        val yNorm = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / Math.PI) / 2.0

        val centerPxX = xNorm * worldPx
        val centerPxY = yNorm * worldPx

        val topLeftPxX = centerPxX - viewportWorldPx / 2.0
        val topLeftPxY = centerPxY - viewportWorldPx / 2.0
        val bottomRightPxX = topLeftPxX + viewportWorldPx
        val bottomRightPxY = topLeftPxY + viewportWorldPx

        val minX = (topLeftPxX / worldPx) * 2.0 * ORIGIN_SHIFT - ORIGIN_SHIFT
        val maxX = (bottomRightPxX / worldPx) * 2.0 * ORIGIN_SHIFT - ORIGIN_SHIFT
        val maxY = ORIGIN_SHIFT - (topLeftPxY / worldPx) * 2.0 * ORIGIN_SHIFT
        val minY = ORIGIN_SHIFT - (bottomRightPxY / worldPx) * 2.0 * ORIGIN_SHIFT

        // Convert viewport edges to WGS84 LatLngBounds for OpenFreeMap MapSnapshotter
        val westLon = (topLeftPxX / worldPx) * 360.0 - 180.0
        val eastLon = (bottomRightPxX / worldPx) * 360.0 - 180.0
        val northLat = Math.toDegrees(atan(sinh(Math.PI * (1.0 - 2.0 * (topLeftPxY / worldPx)))))
        val southLat = Math.toDegrees(atan(sinh(Math.PI * (1.0 - 2.0 * (bottomRightPxY / worldPx)))))
        val regionBounds = LatLngBounds.from(northLat, eastLon, southLat, westLon)

        val bbox = String.format(Locale.US, "%.2f,%.2f,%.2f,%.2f", minX, minY, maxX, maxY)

        val bkgLayer = when (basemapType) {
            BasemapType.CARTO_POSITRON -> "web_light"
            BasemapType.OPENSTREETMAP -> "web"
        }
        val bkgFallbackUrl = "$BKG_TOPPLUS_WMS_URL" +
            "?SERVICE=WMS&VERSION=1.1.1&REQUEST=GetMap" +
            "&LAYERS=$bkgLayer&STYLES=" +
            "&SRS=EPSG:3857" +
            "&WIDTH=$CANVAS_SIZE&HEIGHT=$CANVAS_SIZE" +
            "&BBOX=$bbox" +
            "&FORMAT=image/png"

        val utcNow = referenceNow.truncatedTo(ChronoUnit.MINUTES).atZone(ZoneOffset.UTC)
        val flooredMinute = (utcNow.minute / 5) * 5
        val baseInstant = utcNow
            .withMinute(flooredMinute)
            .withSecond(0)
            .withNano(0)
            .toInstant()

        data class RadarDownload(
            val offsetMin: Int,
            val timeLabel: String,
            val bitmap: Bitmap?
        )

        val (basemapBitmap, radarDownloads) = coroutineScope {
            // Try OpenFreeMap vector snapshotter first; fall back seamlessly to BKG WMS if headless EGL fails
            val baseDeferred = async {
                renderOpenFreeMapSnapshot(context, basemapType, regionBounds)
                    ?: downloadBitmap(bkgFallbackUrl)
            }
            val radarDeferreds = FORECAST_OFFSETS_MIN.map { offsetMin ->
                async {
                    val frameInstant = baseInstant.plus(offsetMin.toLong(), ChronoUnit.MINUTES)
                    val isoUtc = DateTimeFormatter.ISO_INSTANT.format(frameInstant)
                    val localTime = "${LOCAL_TIME_FORMATTER.format(frameInstant)} Uhr"
                    val wmsUrl = "$DWD_WMS_BASE_URL" +
                        "?SERVICE=WMS&VERSION=1.1.1&REQUEST=GetMap" +
                        "&FORMAT=image/png&TRANSPARENT=true" +
                        "&LAYERS=$DWD_RADAR_LAYER" +
                        "&SRS=EPSG:3857" +
                        "&WIDTH=$CANVAS_SIZE&HEIGHT=$CANVAS_SIZE" +
                        "&BBOX=$bbox" +
                        "&TIME=$isoUtc"
                    RadarDownload(offsetMin, localTime, downloadBitmap(wmsUrl))
                }
            }
            Pair(baseDeferred.await(), radarDeferreds.awaitAll())
        }

        val radarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 190 }
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#381E88E5")
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E88E5")
            style = Paint.Style.FILL
        }

        val frames = radarDownloads.map { download ->
            val output = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.RGB_565)
            val canvas = Canvas(output)
            canvas.drawColor(Color.parseColor("#EEF2F5"))

            if (basemapBitmap != null) {
                canvas.drawBitmap(basemapBitmap, 0f, 0f, null)
            }
            if (download.bitmap != null) {
                canvas.drawBitmap(download.bitmap, 0f, 0f, radarPaint)
                download.bitmap.recycle()
            }
            if (location != null) {
                val cx = CANVAS_SIZE / 2f
                val cy = CANVAS_SIZE / 2f
                canvas.drawCircle(cx, cy, 12f, haloPaint)
                canvas.drawCircle(cx, cy, 6f, borderPaint)
                canvas.drawCircle(cx, cy, 4.2f, dotPaint)
            }

            val offsetLabel = if (download.offsetMin == 0) {
                "Aktuell"
            } else {
                "+${download.offsetMin} Min."
            }

            RenderedWidgetFrame(
                bitmap = output,
                timeLabel = download.timeLabel,
                offsetLabel = offsetLabel
            )
        }

        basemapBitmap?.recycle()
        lastRenderedFrames = frames
        frames
    }

    private suspend fun renderOpenFreeMapSnapshot(
        context: Context,
        basemapType: BasemapType,
        bounds: LatLngBounds
    ): Bitmap? = withTimeoutOrNull(4500L) {
        withContext(Dispatchers.Main) {
            runCatching {
                MapLibre.getInstance(context.applicationContext)
                val styleUrl = when (basemapType) {
                    BasemapType.CARTO_POSITRON -> OPENFREEMAP_POSITRON_STYLE_URL
                    BasemapType.OPENSTREETMAP -> OPENFREEMAP_LIBERTY_STYLE_URL
                }
                val options = MapSnapshotter.Options(CANVAS_SIZE, CANVAS_SIZE)
                    .withStyleBuilder(Style.Builder().fromUri(styleUrl))
                    .withRegion(bounds)
                    .withPixelRatio(1f)
                    .withLogo(false)

                suspendCancellableCoroutine<Bitmap?> { continuation ->
                    val snapshotter = MapSnapshotter(context.applicationContext, options)
                    continuation.invokeOnCancellation {
                        runCatching { snapshotter.cancel() }
                    }
                    snapshotter.start(
                        { snapshot ->
                            val copy = snapshot.bitmap.copy(Bitmap.Config.ARGB_8888, false)
                            if (continuation.isActive) {
                                continuation.resume(copy)
                            }
                        },
                        { _ ->
                            if (continuation.isActive) {
                                continuation.resume(null)
                            }
                        }
                    )
                }
            }.getOrNull()
        }
    }

    private fun downloadBitmap(urlString: String): Bitmap? {
        return runCatching {
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return@runCatching null
                connection.inputStream.use { BitmapFactory.decodeStream(it) }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
    }
}
