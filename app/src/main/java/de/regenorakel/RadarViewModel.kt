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
    val radarProviderMode: RadarProviderMode = RadarProviderMode.AUTO,
    val activeProvider: RadarProvider = RadarProvider.DWD_GERMANY,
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
            providerMode = prefs.radarProviderMode,
            userLocation = prefs.getLastLocation(),
            rainAlertsEnabled = prefs.rainAlertsEnabled
        )
    )
    val uiState: StateFlow<RadarUiState> = _uiState.asStateFlow()

    private var animationJob: Job? = null
    private var timelineSyncJob: Job? = null

    init {
        if (prefs.rainAlertsEnabled) {
            RainAlertWorker.schedule(application)
        }
        startPeriodicTimelineSync()
    }

    /**
     * Periodically queries the WMS server's published TIME dimension (immediately + every 5 minutes)
     * so only actually available radar/forecast time windows are shown and new runs appear automatically.
     */
    private fun startPeriodicTimelineSync() {
        timelineSyncJob?.cancel()
        timelineSyncJob = viewModelScope.launch {
            while (true) {
                syncAvailableFramesFromServer()
                delay(TIMELINE_SYNC_INTERVAL_MS)
            }
        }
    }

    private suspend fun syncAvailableFramesFromServer() {
        val current = _uiState.value
        val provider = current.activeProvider
        val availableRange = RadarCapabilitiesFetcher.fetchAvailableTimeRange(provider) ?: return

        val freshFrames = generateRadarFrames(
            provider = provider,
            maxAllowedInstant = availableRange.maxInstant,
            minAllowedInstant = availableRange.minInstant
        )
        if (freshFrames.isEmpty()) return

        val existingTimestamps = current.frames.map { it.isoTimestampUtc }
        val freshTimestamps = freshFrames.map { it.isoTimestampUtc }
        if (existingTimestamps == freshTimestamps) return

        // Preserve user's selected timestamp if it still exists, otherwise jump to "now" (0 min)
        val currentIso = current.currentFrame?.isoTimestampUtc
        val preservedIndex = freshFrames.indexOfFirst { it.isoTimestampUtc == currentIso }
            .takeIf { it >= 0 }
            ?: freshFrames.indexOfFirst { it.offsetMinutes == 0 }.coerceAtLeast(0)

        _uiState.update { state ->
            state.copy(
                frames = freshFrames,
                selectedIndex = preservedIndex,
                generationId = state.generationId + 1
            )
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
            providerMode = current.radarProviderMode,
            userLocation = current.userLocation,
            rainAlertsEnabled = current.rainAlertsEnabled
        )
        viewModelScope.launch { syncAvailableFramesFromServer() }
    }

    fun setBasemapType(type: BasemapType) {
        if (_uiState.value.basemapType == type) return
        prefs.basemapType = type
        _uiState.update { it.copy(basemapType = type) }
    }

    fun setRadarProviderMode(mode: RadarProviderMode) {
        if (_uiState.value.radarProviderMode == mode) return
        stopAnimation()
        prefs.radarProviderMode = mode
        val current = _uiState.value
        _uiState.value = buildInitialState(
            generationId = current.generationId + 1,
            basemapType = current.basemapType,
            providerMode = mode,
            userLocation = current.userLocation,
            rainAlertsEnabled = current.rainAlertsEnabled
        )
        viewModelScope.launch { syncAvailableFramesFromServer() }
        RadarWidgetUpdateWorker.enqueueImmediate(getApplication())
    }

    fun updateUserLocation(location: UserLocation) {
        prefs.saveLastLocation(location)
        val current = _uiState.value
        val newProvider = RadarProvider.resolve(current.radarProviderMode, location)
        if (newProvider != current.activeProvider) {
            stopAnimation()
            _uiState.value = buildInitialState(
                generationId = current.generationId + 1,
                basemapType = current.basemapType,
                providerMode = current.radarProviderMode,
                userLocation = location,
                rainAlertsEnabled = current.rainAlertsEnabled
            )
            viewModelScope.launch { syncAvailableFramesFromServer() }
        } else {
            _uiState.update { it.copy(userLocation = location) }
        }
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
            val result = RainForecastChecker.checkForApproachingRain(
                location = location,
                providerMode = _uiState.value.radarProviderMode
            )
            val summary = when {
                result.successfulChecks == 0 ->
                    "Wetterserver (${result.providerName}) antwortet gerade nicht – bitte gleich erneut prüfen."
                result.isRainingNow -> {
                    RainNotificationHelper.showApproachingRainNotification(
                        context = getApplication(),
                        minutesUntilRain = 0,
                        localTimeLabel = "Jetzt"
                    )
                    "Aktuell Regenwolken im Umkreis deines Standorts erkannt (${result.providerName})."
                }
                result.approachingInMinutes != null && result.approachingLocalTime != null -> {
                    RainNotificationHelper.showApproachingRainNotification(
                        context = getApplication(),
                        minutesUntilRain = result.approachingInMinutes,
                        localTimeLabel = result.approachingLocalTime
                    )
                    val offsetText = RadarProvider.formatOffsetLabel(result.approachingInMinutes)
                    "Regenfeld nähert sich ($offsetText, ab ${result.approachingLocalTime} • ${result.providerName})."
                }
                else ->
                    "Kein Regenfeld im Prognosezeitraum erwartet (${result.providerName}, ${result.successfulChecks}/${result.totalChecks} Zeitfenster geprüft)."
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
        timelineSyncJob?.cancel()
    }

    private fun buildInitialState(
        generationId: Int,
        basemapType: BasemapType,
        providerMode: RadarProviderMode,
        userLocation: UserLocation?,
        rainAlertsEnabled: Boolean
    ): RadarUiState {
        val activeProvider = RadarProvider.resolve(providerMode, userLocation)
        val frames = generateRadarFrames(activeProvider)
        val nowIndex = frames.indexOfFirst { it.offsetMinutes == 0 }
            .takeIf { it >= 0 }
            ?: (frames.lastIndex.coerceAtLeast(0))
        return RadarUiState(
            frames = frames,
            selectedIndex = nowIndex,
            isPlaying = false,
            generationId = generationId,
            basemapType = basemapType,
            radarProviderMode = providerMode,
            activeProvider = activeProvider,
            userLocation = userLocation,
            rainAlertsEnabled = rainAlertsEnabled
        )
    }

    companion object {
        private const val FRAME_INTERVAL_MS = 650L
        private const val LAST_FRAME_HOLD_MS = 1200L
        private const val TIMELINE_SYNC_INTERVAL_MS = 5L * 60L * 1000L // 5 minutes

        private val LOCAL_ZONE: ZoneId = ZoneId.systemDefault()
        private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm").withZone(LOCAL_ZONE)

        fun generateRadarFrames(
            provider: RadarProvider,
            referenceNow: Instant = Instant.now(),
            minAllowedInstant: Instant? = null,
            maxAllowedInstant: Instant? = null
        ): List<RadarFrame> {
            val baseInstant = provider.floorBaseInstant(referenceNow)
            val offsets = (provider.pastMinutes..provider.futureMinutes step provider.stepMinutes)
                .filter { offsetMinutes ->
                    val frameInstant = baseInstant.plus(offsetMinutes.toLong(), ChronoUnit.MINUTES)
                    val afterMin = minAllowedInstant == null || !frameInstant.isBefore(minAllowedInstant)
                    val beforeMax = maxAllowedInstant == null || !frameInstant.isAfter(maxAllowedInstant)
                    afterMin && beforeMax
                }

            return offsets.mapIndexed { index, offsetMinutes ->
                val frameInstant = baseInstant.plus(offsetMinutes.toLong(), ChronoUnit.MINUTES)
                val isoTimestampUtc = RadarProvider.formatIsoUtc(frameInstant)
                val localTimeLabel = "${LOCAL_TIME_FORMATTER.format(frameInstant)} Uhr"

                RadarFrame(
                    index = index,
                    isoTimestampUtc = isoTimestampUtc,
                    localTimeLabel = localTimeLabel,
                    offsetMinutes = offsetMinutes,
                    wmsTileUrl = provider.buildWmsTileUrl(isoTimestampUtc)
                )
            }
        }
    }
}
