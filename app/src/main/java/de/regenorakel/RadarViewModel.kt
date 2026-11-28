package de.regenorakel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

data class RadarFrame(
    val index: Int,
    val isoTimestampUtc: String,
    val localTimeLabel: String,
    val offsetMinutes: Int,
    val wmsTileUrl: String
)

data class RadarUiState(
    val frames: List<RadarFrame> = emptyList(),
    val selectedIndex: Int = 0,
    val isPlaying: Boolean = false,
    val generationId: Int = 0,
    val basemapType: BasemapType = BasemapType.CARTO_POSITRON,
    val userLocation: UserLocation? = null,
    val rainAlertsEnabled: Boolean = false,
    val isCheckingRain: Boolean = false,
    val rainCheckSummary: String? = null
) {
    val currentFrame: RadarFrame?
        get() = frames.getOrNull(selectedIndex)
}

class RadarViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = AppPreferences(application)

    private val _uiState = MutableStateFlow(
        buildInitialState(
            generationId = 0,
            basemapType = prefs.basemapType,
            userLocation = prefs.getLastLocation(),
            rainAlertsEnabled = prefs.rainAlertsEnabled
        )
    )
    val uiState: StateFlow<RadarUiState> = _uiState.asStateFlow()

    private var animationJob: Job? = null

    init {
        if (prefs.rainAlertsEnabled) {
            RainAlertWorker.schedule(application)
        }
    }

    fun togglePlayPause() {
        val shouldPlay = !_uiState.value.isPlaying
        if (shouldPlay) {
            startAnimation()
        } else {
            stopAnimation()
        }
    }

    fun selectFrame(index: Int, pauseAnimation: Boolean = false) {
        if (pauseAnimation) {
            stopAnimation()
        }
        _uiState.update { state ->
            if (state.frames.isEmpty()) return@update state
            val clampedIndex = index.coerceIn(0, state.frames.lastIndex)
            state.copy(selectedIndex = clampedIndex)
        }
    }

    fun refreshTimeline() {
        stopAnimation()
        val current = _uiState.value
        _uiState.value = buildInitialState(
            generationId = current.generationId + 1,
            basemapType = current.basemapType,
            userLocation = current.userLocation,
            rainAlertsEnabled = current.rainAlertsEnabled
        )
    }

    fun setBasemapType(type: BasemapType) {
        if (_uiState.value.basemapType == type) return
        prefs.basemapType = type
        _uiState.update { it.copy(basemapType = type) }
        RadarWidgetUpdateWorker.enqueueImmediate(getApplication())
    }

    fun updateUserLocation(location: UserLocation) {
        prefs.saveLastLocation(location)
        _uiState.update { it.copy(userLocation = location) }
        RadarWidgetUpdateWorker.enqueueImmediate(getApplication())
    }

    fun setRainAlertsEnabled(enabled: Boolean) {
        prefs.rainAlertsEnabled = enabled
        val app = getApplication<Application>()
        if (enabled) {
            RainNotificationHelper.ensureChannel(app)
            RainAlertWorker.schedule(app)
        } else {
            RainAlertWorker.cancel(app)
        }
        _uiState.update { it.copy(rainAlertsEnabled = enabled) }
    }

    fun runManualRainCheck() {
        val location = _uiState.value.userLocation
        if (location == null) {
            _uiState.update {
                it.copy(rainCheckSummary = "Bitte zuerst Standort bestimmen (Standort-Button tippen).")
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingRain = true, rainCheckSummary = null) }
            val result = RainForecastChecker.checkForApproachingRain(location)
            val summary = when {
                result.isRainingNow ->
                    "Aktuell wird Niederschlag im Umkreis deines Standorts erkannt."
                result.approachingInMinutes != null && result.approachingLocalTime != null -> {
                    RainNotificationHelper.showApproachingRainNotification(
                        context = getApplication(),
                        minutesUntilRain = result.approachingInMinutes,
                        localTimeLabel = result.approachingLocalTime
                    )
                    "Regenfeld nähert sich: in ca. ${result.approachingInMinutes} Min. (ab ${result.approachingLocalTime})."
                }
                else ->
                    "In den nächsten 2 Stunden kein Regenfeld an deinem Standort erwartet."
            }
            _uiState.update { it.copy(isCheckingRain = false, rainCheckSummary = summary) }
        }
    }

    private fun startAnimation() {
        animationJob?.cancel()
        _uiState.update { it.copy(isPlaying = true) }

        animationJob = viewModelScope.launch {
            while (true) {
                val state = _uiState.value
                if (!state.isPlaying || state.frames.isEmpty()) break

                val isLastFrame = state.selectedIndex == state.frames.lastIndex
                delay(if (isLastFrame) LAST_FRAME_HOLD_MS else FRAME_INTERVAL_MS)

                _uiState.update { current ->
                    if (!current.isPlaying || current.frames.isEmpty()) return@update current
                    val nextIndex = (current.selectedIndex + 1) % current.frames.size
                    current.copy(selectedIndex = nextIndex)
                }
            }
        }
    }

    private fun stopAnimation() {
        animationJob?.cancel()
        animationJob = null
        _uiState.update { it.copy(isPlaying = false) }
    }

    override fun onCleared() {
        super.onCleared()
        animationJob?.cancel()
    }

    private fun buildInitialState(
        generationId: Int,
        basemapType: BasemapType,
        userLocation: UserLocation?,
        rainAlertsEnabled: Boolean
    ): RadarUiState {
        val frames = generateRadarFrames()
        val nowIndex = frames.indexOfFirst { it.offsetMinutes == 0 }.coerceAtLeast(0)
        return RadarUiState(
            frames = frames,
            selectedIndex = nowIndex,
            isPlaying = false,
            generationId = generationId,
            basemapType = basemapType,
            userLocation = userLocation,
            rainAlertsEnabled = rainAlertsEnabled
        )
    }

    companion object {
        private const val PAST_MINUTES = -60
        private const val FUTURE_MINUTES = 120
        private const val STEP_MINUTES = 5

        private const val FRAME_INTERVAL_MS = 600L
        private const val LAST_FRAME_HOLD_MS = 1200L

        private const val DWD_WMS_BASE_URL = "https://maps.dwd.de/geoserver/dwd/wms"
        private const val DWD_RADAR_LAYER = "dwd:Radar_rv_product_1x1km_ger"

        private val BERLIN_ZONE: ZoneId = ZoneId.of("Europe/Berlin")
        private val ISO_UTC_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT
        private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm").withZone(BERLIN_ZONE)

        /**
         * Calculates UTC timestamps rounded down to the last full 5-minute mark
         * from -60 minutes to +120 minutes in 5-minute steps.
         */
        fun generateRadarFrames(referenceNow: Instant = Instant.now()): List<RadarFrame> {
            val utcDateTime = referenceNow
                .truncatedTo(ChronoUnit.MINUTES)
                .atZone(ZoneOffset.UTC)
            val flooredMinute = (utcDateTime.minute / STEP_MINUTES) * STEP_MINUTES
            val baseInstant = utcDateTime
                .withMinute(flooredMinute)
                .withSecond(0)
                .withNano(0)
                .toInstant()

            val offsets = (PAST_MINUTES..FUTURE_MINUTES step STEP_MINUTES).toList()
            return offsets.mapIndexed { index, offsetMinutes ->
                val frameInstant = baseInstant.plus(offsetMinutes.toLong(), ChronoUnit.MINUTES)
                val isoTimestampUtc = ISO_UTC_FORMATTER.format(frameInstant)
                val localTimeLabel = "${LOCAL_TIME_FORMATTER.format(frameInstant)} Uhr"

                RadarFrame(
                    index = index,
                    isoTimestampUtc = isoTimestampUtc,
                    localTimeLabel = localTimeLabel,
                    offsetMinutes = offsetMinutes,
                    wmsTileUrl = buildWmsTileUrl(isoTimestampUtc)
                )
            }
        }

        fun buildWmsTileUrl(isoTimestampUtc: String): String {
            return "$DWD_WMS_BASE_URL" +
                "?SERVICE=WMS" +
                "&VERSION=1.1.1" +
                "&REQUEST=GetMap" +
                "&FORMAT=image/png" +
                "&TRANSPARENT=true" +
                "&LAYERS=$DWD_RADAR_LAYER" +
                "&SRS=EPSG:3857" +
                "&WIDTH=256" +
                "&HEIGHT=256" +
                "&BBOX={bbox-epsg-3857}" +
                "&TIME=$isoTimestampUtc"
        }
    }
}
