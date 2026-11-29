package de.regenorakel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.temporal.ChronoUnit

data class WmsTimeRange(
    val minInstant: Instant,
    val maxInstant: Instant
)

object RadarCapabilitiesFetcher {

    private const val USER_AGENT = "Regenorakel-Android/1.0"
    private val DIMENSION_TIME_REGEX = Regex(
        """<Dimension[^>]*name="time"[^>]*>([^<]+)</Dimension>""",
        RegexOption.IGNORE_CASE
    )
    private val EXTENT_TIME_REGEX = Regex(
        """<Extent[^>]*name="time"[^>]*>([^<]+)</Extent>""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Queries the per-layer WMS GetCapabilities document to discover the exact
     * published TIME range (e.g. "2026-11-26T00:00:00.000Z/2026-11-29T20:55:00.000Z/PT5M").
     */
    suspend fun fetchAvailableTimeRange(provider: RadarProvider): WmsTimeRange? =
        withContext(Dispatchers.IO) {
            val layerShortName = provider.layerName.substringAfter(':')
            val capabilitiesUrl = when (provider) {
                RadarProvider.DWD_GERMANY, RadarProvider.DWD_EUROPE ->
                    "https://maps.dwd.de/geoserver/dwd/$layerShortName/wms?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetCapabilities"
                RadarProvider.FMI_FINLAND ->
                    "https://openwms.fmi.fi/geoserver/Radar/$layerShortName/wms?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetCapabilities"
            }

            runCatching {
                val connection = (URL(capabilitiesUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 12_000
                    readTimeout = 12_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", USER_AGENT)
                }
                try {
                    if (connection.responseCode != HttpURLConnection.HTTP_OK) return@runCatching null
                    val xml = connection.inputStream.bufferedReader().use { it.readText() }
                    val raw = DIMENSION_TIME_REGEX.find(xml)?.groupValues?.getOrNull(1)?.trim()
                        ?: EXTENT_TIME_REGEX.find(xml)?.groupValues?.getOrNull(1)?.trim()
                        ?: return@runCatching null

                    parseTimeDimension(raw)
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
        }

    private fun parseTimeDimension(raw: String): WmsTimeRange? {
        // Format A: "2026-11-26T00:00:00.000Z/2026-11-29T20:55:00.000Z/PT5M"
        if ('/' in raw) {
            val parts = raw.split(',').last().trim().split('/')
            if (parts.size >= 2) {
                val min = runCatching { Instant.parse(parts[0].trim()) }.getOrNull()
                val max = runCatching { Instant.parse(parts[1].trim()) }.getOrNull()
                if (min != null && max != null) {
                    return WmsTimeRange(
                        minInstant = min.truncatedTo(ChronoUnit.MINUTES),
                        maxInstant = max.truncatedTo(ChronoUnit.MINUTES)
                    )
                }
            }
        }
        // Format B: comma-separated list of ISO timestamps
        val instants = raw.split(',')
            .mapNotNull { token -> runCatching { Instant.parse(token.trim()) }.getOrNull() }
            .sorted()
        if (instants.isNotEmpty()) {
            return WmsTimeRange(
                minInstant = instants.first().truncatedTo(ChronoUnit.MINUTES),
                maxInstant = instants.last().truncatedTo(ChronoUnit.MINUTES)
            )
        }
        return null
    }
}
