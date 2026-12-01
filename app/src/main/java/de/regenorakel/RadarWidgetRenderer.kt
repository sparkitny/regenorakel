package de.regenorakel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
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

    // 208x208 RGB_565 = 84.5 KB per frame -> 8 frames = ~676 KB (safely under Android 1 MB Binder limit)
    private const val CANVAS_SIZE = 208
    private const val TILE_SIZE = 256
    private const val ORIGIN_SHIFT = 20037508.342789244 // Math.PI * 6378137.0

    // Fixed, fast, 100% open-data basemap: BKG TopPlusOpen WMS (dl-de/by-2-0, covers Germany & Europe)
    private const val BKG_TOPPLUS_WMS_URL = "https://sgx.geodatenzentrum.de/wms_topplus_open"
    private const val BKG_FIXED_LAYER = "web_light"
    private const val USER_AGENT = "Regenorakel-Android/1.0"

    private val LOCAL_ZONE: ZoneId = ZoneId.systemDefault()
    private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm").withZone(LOCAL_ZONE)

    // In-memory LRU cache of last 6 BKG basemaps by bbox
    private val basemapCache = object : LruCache<String, Bitmap>(6) {}

    // In-memory cache of last rendered frames for instant Play/Pause and digital zoom preview
    @Volatile
    var lastRenderedFrames: List<RenderedWidgetFrame> = emptyList()
        private set

    fun createInstantZoomPreview(context: Context, zoomDelta: Int): RenderedWidgetFrame? {
        val memCurrent = lastRenderedFrames.firstOrNull()
        val src = memCurrent?.bitmap ?: run {
            val file = File(context.cacheDir, "widget_last_frame.png")
            if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
        } ?: return null
        val timeLabel = memCurrent?.timeLabel ?: "Regenorakel"

        val out = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.RGB_565)
        val canvas = Canvas(out)
        canvas.drawColor(Color.parseColor("#EEF2F5"))

        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (zoomDelta > 0) {
            val quarter = CANVAS_SIZE / 4
            val srcRect = Rect(quarter, quarter, CANVAS_SIZE - quarter, CANVAS_SIZE - quarter)
            val dstRect = Rect(0, 0, CANVAS_SIZE, CANVAS_SIZE)
            canvas.drawBitmap(src, srcRect, dstRect, paint)
        } else {
            val quarter = CANVAS_SIZE / 4
            val srcRect = Rect(0, 0, CANVAS_SIZE, CANVAS_SIZE)
            val dstRect = Rect(quarter, quarter, CANVAS_SIZE - quarter, CANVAS_SIZE - quarter)
            canvas.drawBitmap(src, srcRect, dstRect, paint)
        }

        if (memCurrent == null) src.recycle()

        return RenderedWidgetFrame(
            bitmap = out,
            timeLabel = timeLabel,
            offsetLabel = "Zoom…"
        )
    }

    /**
     * Progressive two-phase render (3 lightweight frames = 384 KB total Binder payload).
     * Returns emptyList() if the network is unavailable (e.g. Doze mode) so callers never
     * overwrite a valid widget with a blank gray image and WorkManager can retry automatically.
     */
    suspend fun renderForecastFrames(
        context: Context,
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
        val basemapCacheKey = "${CANVAS_SIZE}_${clampedZoom}_${bbox.hashCode()}"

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

        val nowOffset = if (offsets.contains(0)) 0 else offsets.first()
        val nowInstant = baseInstant.plus(nowOffset.toLong(), ChronoUnit.MINUTES)

        // Phase 1: Cached/disk/network BKG basemap + current radar frame in parallel
        val (basemapBitmap, nowRadarBitmap) = coroutineScope {
            val baseDeferred = async {
                loadOrFetchBasemap(context, basemapCacheKey, basemapUrl)
            }
            val nowRadarDeferred = async {
                downloadBitmap(buildRadarUrl(nowInstant), timeoutMs = 8000)
            }
            Pair(baseDeferred.await(), nowRadarDeferred.await())
        }

        // CRITICAL: Never overwrite the widget with a blank gray image if basemap failed (e.g. Doze mode)!
        if (basemapBitmap == null) {
            nowRadarBitmap?.recycle()
            return@withContext emptyList()
        }

        val nowFrame = composeFrame(
            basemapBitmap = basemapBitmap,
            radarBitmap = nowRadarBitmap,
            hasUserLocation = location != null,
            timeLabel = "${LOCAL_TIME_FORMATTER.format(nowInstant)} Uhr",
            offsetMin = nowOffset
        )
        nowRadarBitmap?.recycle()

        // Persist latest valid frame 0 on disk for instant zoom preview
        runCatching {
            val cacheFile = File(context.cacheDir, "widget_last_frame.png")
            FileOutputStream(cacheFile).use { fos ->
                nowFrame.bitmap.compress(Bitmap.CompressFormat.PNG, 85, fos)
            }
        }

        if (!includeForecastFrames) {
            val single = listOf(nowFrame)
            lastRenderedFrames = single
            return@withContext single
        }

        onFirstFrameReady?.invoke(nowFrame)

        // Phase 2: Remaining 2 forecast frames in parallel
        val remainingFramesMap = coroutineScope {
            offsets.filter { it != nowOffset }.map { offsetMin ->
                async {
                    val frameInstant = baseInstant.plus(offsetMin.toLong(), ChronoUnit.MINUTES)
                    val radarBitmap = downloadBitmap(buildRadarUrl(frameInstant), timeoutMs = 8000)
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

        val allFrames = offsets.map { offset ->
            if (offset == nowOffset) nowFrame else remainingFramesMap.getValue(offset)
        }
        lastRenderedFrames = allFrames
        allFrames
    }

    private fun loadOrFetchBasemap(
        context: Context,
        cacheKey: String,
        basemapUrl: String
    ): Bitmap? {
        synchronized(basemapCache) {
            basemapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
        }

        val basemapDir = File(context.cacheDir, "widget_basemaps").apply { mkdirs() }
        val diskFile = File(basemapDir, "base_$cacheKey.png")
        if (diskFile.exists()) {
            val fromDisk = runCatching { BitmapFactory.decodeFile(diskFile.absolutePath) }.getOrNull()
            if (fromDisk != null) {
                synchronized(basemapCache) { basemapCache.put(cacheKey, fromDisk) }
                return fromDisk
            }
        }

        val fresh = downloadBitmap(basemapUrl, timeoutMs = 10_000) ?: return null
        synchronized(basemapCache) { basemapCache.put(cacheKey, fresh) }
        runCatching {
            // Keep disk cache tidy (max 8 basemaps)
            val existing = basemapDir.listFiles()?.sortedBy { it.lastModified() }.orEmpty()
            if (existing.size >= 8) {
                existing.take(existing.size - 7).forEach { it.delete() }
            }
            FileOutputStream(diskFile).use { fos ->
                fresh.compress(Bitmap.CompressFormat.PNG, 90, fos)
            }
        }
        return fresh
    }

    private fun composeFrame(
        basemapBitmap: Bitmap,
        radarBitmap: Bitmap?,
        hasUserLocation: Boolean,
        timeLabel: String,
        offsetMin: Int
    ): RenderedWidgetFrame {
        val output = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.RGB_565)
        val canvas = Canvas(output)
        canvas.drawColor(Color.parseColor("#EEF2F5"))

        if (!basemapBitmap.isRecycled) {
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

    private fun downloadBitmap(urlString: String, timeoutMs: Int): Bitmap? {
        return runCatching {
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return@runCatching null
                val contentType = connection.contentType.orEmpty()
                if (!contentType.startsWith("image/")) return@runCatching null
                connection.inputStream.use { BitmapFactory.decodeStream(it) }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
    }
}
