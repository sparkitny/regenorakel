package de.regenorakel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
import kotlin.math.ln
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

    // Fixed, fast, 100% open-data basemap: BKG TopPlusOpen WMS (dl-de/by-2-0, covers Germany & Europe)
    private const val BKG_TOPPLUS_WMS_URL = "https://sgx.geodatenzentrum.de/wms_topplus_open"
    private const val BKG_FIXED_LAYER = "web_light"
    private const val USER_AGENT = "Regenorakel-Android/1.0"

    private val LOCAL_ZONE: ZoneId = ZoneId.systemDefault()
    private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm").withZone(LOCAL_ZONE)

    // In-memory cache of last rendered frames for instant Play/Pause toggling
    @Volatile
    var lastRenderedFrames: List<RenderedWidgetFrame> = emptyList()
        private set

    /**
     * Progressive two-phase render:
     * 1) Downloads the fixed BKG basemap + current radar frame in parallel and invokes [onFirstFrameReady] immediately (~200ms).
     * 2) Downloads the remaining 4 radar overlays in parallel, reuses the basemap, and returns all 5 frames.
     */
    suspend fun renderForecastFrames(
        location: UserLocation?,
        providerMode: RadarProviderMode,
        zoom: Int,
        includeForecastFrames: Boolean = true,
        referenceNow: Instant = Instant.now(),
        onFirstFrameReady: (suspend (RenderedWidgetFrame) -> Unit)? = null
    ): List<RenderedWidgetFrame> = withContext(Dispatchers.IO) {
        val provider = RadarProvider.resolve(providerMode, location)
        val centerLat = location?.latitude ?: provider.defaultLat
        val centerLon = location?.longitude ?: provider.defaultLon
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

        val bbox = String.format(Locale.US, "%.2f,%.2f,%.2f,%.2f", minX, minY, maxX, maxY)

        val basemapUrl = "$BKG_TOPPLUS_WMS_URL" +
            "?SERVICE=WMS&VERSION=1.1.1&REQUEST=GetMap" +
            "&LAYERS=$BKG_FIXED_LAYER&STYLES=" +
            "&SRS=EPSG:3857" +
            "&WIDTH=$CANVAS_SIZE&HEIGHT=$CANVAS_SIZE" +
            "&BBOX=$bbox" +
            "&FORMAT=image/png"

        val baseInstant = provider.floorBaseInstant(referenceNow)
        val offsets = provider.widgetOffsetsMinutes

        fun buildRadarUrl(frameInstant: Instant): String {
            return provider.buildWmsImageUrl(
                srs = "EPSG:3857",
                bbox = bbox,
                size = CANVAS_SIZE,
                isoTimestampUtc = RadarProvider.formatIsoUtc(frameInstant)
            )
        }

        // Phase 1: Fixed BKG basemap + "now" (0 min) radar frame in parallel
        val nowOffset = if (offsets.contains(0)) 0 else offsets.first()
        val nowInstant = baseInstant.plus(nowOffset.toLong(), ChronoUnit.MINUTES)

        val (basemapBitmap, nowRadarBitmap) = coroutineScope {
            val baseDeferred = async { downloadBitmap(basemapUrl) }
            val nowRadarDeferred = async { downloadBitmap(buildRadarUrl(nowInstant)) }
            Pair(baseDeferred.await(), nowRadarDeferred.await())
        }

        val nowFrame = composeFrame(
            basemapBitmap = basemapBitmap,
            radarBitmap = nowRadarBitmap,
            hasUserLocation = location != null,
            timeLabel = "${LOCAL_TIME_FORMATTER.format(nowInstant)} Uhr",
            offsetMin = nowOffset
        )
        nowRadarBitmap?.recycle()

        if (!includeForecastFrames) {
            basemapBitmap?.recycle()
            val single = listOf(nowFrame)
            lastRenderedFrames = single
            return@withContext single
        }

        // Deliver current frame immediately so zoom responds in ~200ms
        onFirstFrameReady?.invoke(nowFrame)

        // Phase 2: Remaining 4 frames in parallel
        val remainingFramesMap = coroutineScope {
            offsets.filter { it != nowOffset }.map { offsetMin ->
                async {
                    val frameInstant = baseInstant.plus(offsetMin.toLong(), ChronoUnit.MINUTES)
                    val radarBitmap = downloadBitmap(buildRadarUrl(frameInstant))
                    val frame = composeFrame(
                        basemapBitmap = basemapBitmap,
                        radarBitmap = radarBitmap,
                        hasUserLocation = location != null,
                        timeLabel = "${LOCAL_TIME_FORMATTER.format(frameInstant)} Uhr",
                        offsetMin = offsetMin
                    )
                    radarBitmap?.recycle()
                    offsetMin to frame
                }
            }.awaitAll().toMap()
        }

        basemapBitmap?.recycle()

        val allFrames = offsets.map { offset ->
            if (offset == nowOffset) nowFrame else remainingFramesMap.getValue(offset)
        }
        lastRenderedFrames = allFrames
        allFrames
    }

    private fun composeFrame(
        basemapBitmap: Bitmap?,
        radarBitmap: Bitmap?,
        hasUserLocation: Boolean,
        timeLabel: String,
        offsetMin: Int
    ): RenderedWidgetFrame {
        val output = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.RGB_565)
        val canvas = Canvas(output)
        canvas.drawColor(Color.parseColor("#EEF2F5"))

        if (basemapBitmap != null) {
            canvas.drawBitmap(basemapBitmap, 0f, 0f, null)
        }
        if (radarBitmap != null) {
            val radarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 190 }
            canvas.drawBitmap(radarBitmap, 0f, 0f, radarPaint)
        }
        if (hasUserLocation) {
            val cx = CANVAS_SIZE / 2f
            val cy = CANVAS_SIZE / 2f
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
            canvas.drawCircle(cx, cy, 12f, haloPaint)
            canvas.drawCircle(cx, cy, 6f, borderPaint)
            canvas.drawCircle(cx, cy, 4.2f, dotPaint)
        }

        return RenderedWidgetFrame(
            bitmap = output,
            timeLabel = timeLabel,
            offsetLabel = RadarProvider.formatOffsetLabel(offsetMin)
        )
    }

    private fun downloadBitmap(urlString: String): Bitmap? {
        return runCatching {
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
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
