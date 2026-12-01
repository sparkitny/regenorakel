package de.regenorakel

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

enum class RadarProviderMode(val label: String) {
    AUTO("Automatisch (Standort)"),
    DWD_GERMANY("Deutschland (DWD • 5 Min.)"),
    DWD_EUROPE("Europa (DWD ICON-EU • 1 Std.)"),
    FMI_FINLAND("Finnland (FMI • 5 Min.)")
}

enum class RadarProvider(
    val shortName: String,
    val wmsBaseUrl: String,
    val layerName: String,
    val stepMinutes: Int,
    val pastMinutes: Int,
    val futureMinutes: Int,
    val widgetOffsetsMinutes: List<Int>,
    val alertForecastOffsetsMinutes: List<Int>,
    val defaultLat: Double,
    val defaultLon: Double,
    val defaultZoom: Double
) {
    DWD_GERMANY(
        shortName = "DWD Radar",
        wmsBaseUrl = "https://maps.dwd.de/geoserver/dwd/wms",
        layerName = "dwd:Radar_rv_product_1x1km_ger",
        stepMinutes = 5,
        pastMinutes = -30,
        futureMinutes = 115,
        widgetOffsetsMinutes = listOf(0, 15, 30, 45, 60, 75, 90, 105),
        alertForecastOffsetsMinutes = listOf(10, 20, 30, 45, 60, 90, 115),
        defaultLat = 51.1657,
        defaultLon = 10.4515,
        defaultZoom = 5.5
    ),
    DWD_EUROPE(
        shortName = "DWD ICON-EU",
        wmsBaseUrl = "https://maps.dwd.de/geoserver/dwd/wms",
        layerName = "dwd:Icon-eu_reg00625_fd_sl_TOTPREC01H",
        stepMinutes = 60,
        pastMinutes = 0,
        futureMinutes = 720,
        widgetOffsetsMinutes = listOf(0, 60, 120, 180, 240, 300, 360, 420),
        alertForecastOffsetsMinutes = listOf(60, 120, 180),
        defaultLat = 47.5,
        defaultLon = 6.5,
        defaultZoom = 4.2
    ),
    FMI_FINLAND(
        shortName = "FMI Radar",
        wmsBaseUrl = "https://openwms.fmi.fi/geoserver/Radar/wms",
        layerName = "Radar:suomi_rr_eureffin",
        stepMinutes = 5,
        pastMinutes = -90,
        futureMinutes = 0,
        widgetOffsetsMinutes = listOf(-105, -90, -75, -60, -45, -30, -15, 0),
        alertForecastOffsetsMinutes = emptyList(),
        defaultLat = 62.5,
        defaultLon = 25.5,
        defaultZoom = 5.0
    );

    fun floorBaseInstant(referenceNow: Instant = Instant.now()): Instant {
        // Account for ~5-minute DWD/FMI radar publication lag so max forecast steps never hit "time out of range"
        val adjustedNow = if (stepMinutes < 60) {
            referenceNow.minus(5, ChronoUnit.MINUTES)
        } else {
            referenceNow
        }
        val utc = adjustedNow.truncatedTo(ChronoUnit.MINUTES).atZone(ZoneOffset.UTC)
        return if (stepMinutes >= 60) {
            utc.withMinute(0).withSecond(0).withNano(0).toInstant()
        } else {
            val flooredMinute = (utc.minute / stepMinutes) * stepMinutes
            utc.withMinute(flooredMinute).withSecond(0).withNano(0).toInstant()
        }
    }

    fun buildWmsTileUrl(isoTimestampUtc: String): String {
        return "$wmsBaseUrl" +
            "?SERVICE=WMS" +
            "&VERSION=1.1.1" +
            "&REQUEST=GetMap" +
            "&FORMAT=image/png" +
            "&TRANSPARENT=true" +
            "&LAYERS=$layerName" +
            "&SRS=EPSG:3857" +
            "&WIDTH=256" +
            "&HEIGHT=256" +
            "&BBOX={bbox-epsg-3857}" +
            "&TIME=$isoTimestampUtc"
    }

    fun buildWmsImageUrl(
        srs: String,
        bbox: String,
        size: Int,
        isoTimestampUtc: String
    ): String {
        return "$wmsBaseUrl" +
            "?SERVICE=WMS" +
            "&VERSION=1.1.1" +
            "&REQUEST=GetMap" +
            "&FORMAT=image/png" +
            "&TRANSPARENT=true" +
            "&LAYERS=$layerName" +
            "&SRS=$srs" +
            "&WIDTH=$size" +
            "&HEIGHT=$size" +
            "&BBOX=$bbox" +
            "&TIME=$isoTimestampUtc"
    }

    companion object {
        fun formatOffsetLabel(offsetMinutes: Int): String {
            return when {
                offsetMinutes == 0 -> "Aktuell"
                offsetMinutes % 60 == 0 && offsetMinutes > 0 -> "+${offsetMinutes / 60} Std."
                offsetMinutes % 60 == 0 && offsetMinutes < 0 -> "${offsetMinutes / 60} Std."
                offsetMinutes > 0 -> "+$offsetMinutes Min."
                else -> "$offsetMinutes Min."
            }
        }

        fun resolve(mode: RadarProviderMode, location: UserLocation?): RadarProvider {
            return when (mode) {
                RadarProviderMode.DWD_GERMANY -> DWD_GERMANY
                RadarProviderMode.DWD_EUROPE -> DWD_EUROPE
                RadarProviderMode.FMI_FINLAND -> FMI_FINLAND
                RadarProviderMode.AUTO -> detectForLocation(location)
            }
        }

        fun resolveForForecastAlert(mode: RadarProviderMode, location: UserLocation?): RadarProvider {
            val resolved = resolve(mode, location)
            // FMI radar has no future forecast layer -> fall back to DWD ICON-EU for future rain alerts
            return if (resolved.alertForecastOffsetsMinutes.isEmpty()) DWD_EUROPE else resolved
        }

        private fun detectForLocation(location: UserLocation?): RadarProvider {
            if (location == null) return DWD_GERMANY
            val lat = location.latitude
            val lon = location.longitude
            return when {
                lat in 47.0..55.2 && lon in 5.5..15.5 -> DWD_GERMANY
                lat in 59.5..70.5 && lon in 19.5..31.5 -> FMI_FINLAND
                else -> DWD_EUROPE
            }
        }

        fun formatIsoUtc(instant: Instant): String = DateTimeFormatter.ISO_INSTANT.format(instant)
    }
}
