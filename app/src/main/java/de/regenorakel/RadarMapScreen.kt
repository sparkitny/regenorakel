package de.regenorakel

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.rasterFadeDuration
import org.maplibre.android.style.layers.PropertyFactory.rasterOpacity
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import kotlin.math.roundToInt

private const val OPENFREEMAP_POSITRON_STYLE_URL =
    "https://tiles.openfreemap.org/styles/positron"
private const val OPENFREEMAP_LIBERTY_STYLE_URL =
    "https://tiles.openfreemap.org/styles/liberty"

private const val GERMANY_LAT = 51.1657
private const val GERMANY_LON = 10.4515
private const val INITIAL_ZOOM = 5.5
private const val USER_FOCUS_ZOOM = 9.5
private const val ACTIVE_RADAR_OPACITY = 0.75f
private const val RADAR_SOURCE_PREFIX = "dwd-radar-source-"
private const val RADAR_LAYER_PREFIX = "dwd-radar-layer-"
private const val USER_LOCATION_SOURCE_ID = "user-location-source"
private const val USER_LOCATION_HALO_LAYER_ID = "user-location-halo-layer"
private const val USER_LOCATION_DOT_LAYER_ID = "user-location-dot-layer"

@Composable
fun RadarMapScreen(
    viewModel: RadarViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val mapView = remember(context) {
        MapLibre.getInstance(context.applicationContext)
        MapView(context).apply {
            onCreate(null)
        }
    }

    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var mapStyle by remember { mutableStateOf<Style?>(null) }
    var lastVisibleIndex by remember { mutableIntStateOf(-1) }
    var loadedLayerCount by remember { mutableIntStateOf(0) }
    var hasAutoCenteredOnce by remember { mutableStateOf(false) }

    // UI dialog/menu states
    var showBasemapMenu by remember { mutableStateOf(false) }
    var showAlertsDialog by remember { mutableStateOf(false) }
    var showLicensesDialog by remember { mutableStateOf(false) }

    // Permission states (refreshed when dialogs open or permissions return)
    var hasForegroundLocation by remember {
        mutableStateOf(LocationHelper.hasForegroundLocationPermission(context))
    }
    var hasBackgroundLocation by remember {
        mutableStateOf(LocationHelper.hasBackgroundLocationPermission(context))
    }
    var hasNotificationPermission by remember {
        mutableStateOf(LocationHelper.hasNotificationPermission(context))
    }

    fun focusCameraOn(location: UserLocation, animate: Boolean = true) {
        val map = mapLibreMap ?: return
        val position = CameraPosition.Builder()
            .target(LatLng(location.latitude, location.longitude))
            .zoom(USER_FOCUS_ZOOM)
            .build()
        val update = CameraUpdateFactory.newCameraPosition(position)
        if (animate) {
            map.animateCamera(update, 800)
        } else {
            map.moveCamera(update)
        }
    }

    fun locateAndFocusUser() {
        LocationHelper.requestFreshLocation(context) { loc ->
            val resolved = loc ?: uiState.userLocation
            if (resolved != null) {
                viewModel.updateUserLocation(resolved)
                focusCameraOn(resolved, animate = true)
            }
        }
    }

    val foregroundLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        hasForegroundLocation = granted
        hasBackgroundLocation = LocationHelper.hasBackgroundLocationPermission(context)
        if (granted) {
            locateAndFocusUser()
        }
    }

    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasBackgroundLocation = granted || LocationHelper.hasBackgroundLocationPermission(context)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted
        if (granted) {
            viewModel.setRainAlertsEnabled(true)
        }
    }

    // Forward Compose lifecycle events cleanly to MapView
    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> {
                    mapView.onResume()
                    hasForegroundLocation = LocationHelper.hasForegroundLocationPermission(context)
                    hasBackgroundLocation = LocationHelper.hasBackgroundLocationPermission(context)
                    hasNotificationPermission = LocationHelper.hasNotificationPermission(context)
                }
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    // Load or switch basemap style whenever mapLibreMap is ready or basemapType changes
    LaunchedEffect(mapLibreMap, uiState.basemapType) {
        val map = mapLibreMap ?: return@LaunchedEffect
        val styleUrl = when (uiState.basemapType) {
            BasemapType.CARTO_POSITRON -> OPENFREEMAP_POSITRON_STYLE_URL
            BasemapType.OPENSTREETMAP -> OPENFREEMAP_LIBERTY_STYLE_URL
        }
        mapStyle = null
        loadedLayerCount = 0
        lastVisibleIndex = -1
        map.setStyle(Style.Builder().fromUri(styleUrl)) { loadedStyle ->
            mapStyle = loadedStyle
        }
    }

    // Auto-center once on user location if permission is already granted on launch
    LaunchedEffect(mapLibreMap, hasForegroundLocation) {
        if (mapLibreMap != null && hasForegroundLocation && !hasAutoCenteredOnce) {
            hasAutoCenteredOnce = true
            locateAndFocusUser()
        }
    }

    // Load or rebuild WMS RasterSources and RasterLayers whenever style or timeline refreshes.
    // Only the active frame + next 2 frames are set VISIBLE (sliding preload window) so we never
    // flood DWD GeoServer with hundreds of simultaneous tile requests.
    LaunchedEffect(mapStyle, uiState.generationId) {
        val style = mapStyle ?: return@LaunchedEffect

        for (i in 0 until loadedLayerCount) {
            style.removeLayer("$RADAR_LAYER_PREFIX$i")
            style.removeSource("$RADAR_SOURCE_PREFIX$i")
        }

        val activeIndex = uiState.selectedIndex
        val frameCount = uiState.frames.size
        val preloadIndices = buildPreloadWindow(activeIndex, frameCount)

        uiState.frames.forEach { frame ->
            val sourceId = "$RADAR_SOURCE_PREFIX${frame.index}"
            val layerId = "$RADAR_LAYER_PREFIX${frame.index}"

            val tileSet = TileSet("2.1.0", frame.wmsTileUrl).apply {
                minZoom = 3f
                maxZoom = 12f
                attribution = uiState.activeProvider.shortName
            }

            style.addSource(RasterSource(sourceId, tileSet, 256))

            val isActive = frame.index == activeIndex
            val isVisible = frame.index in preloadIndices
            val layer = RasterLayer(layerId, sourceId).withProperties(
                visibility(if (isVisible) Property.VISIBLE else Property.NONE),
                rasterOpacity(if (isActive) ACTIVE_RADAR_OPACITY else 0f),
                rasterFadeDuration(0f)
            )
            style.addLayer(layer)
        }

        loadedLayerCount = frameCount
        lastVisibleIndex = activeIndex

        // Keep user location dot above radar layers
        updateUserLocationMarker(style, uiState.userLocation)
    }

    // Update user location marker whenever style or coordinates change
    LaunchedEffect(mapStyle, uiState.userLocation) {
        val style = mapStyle ?: return@LaunchedEffect
        updateUserLocationMarker(style, uiState.userLocation)
    }

    // Flicker-free frame switching with sliding 3-frame preload window
    LaunchedEffect(uiState.selectedIndex, mapStyle) {
        val style = mapStyle ?: return@LaunchedEffect
        val newIndex = uiState.selectedIndex
        val frameCount = uiState.frames.size
        if (frameCount == 0 || newIndex == lastVisibleIndex) return@LaunchedEffect

        val oldWindow = if (lastVisibleIndex >= 0) {
            buildPreloadWindow(lastVisibleIndex, frameCount)
        } else {
            emptySet()
        }
        val newWindow = buildPreloadWindow(newIndex, frameCount)

        // Hide layers that left the sliding preload window
        for (idx in (oldWindow - newWindow)) {
            style.getLayerAs<RasterLayer>("$RADAR_LAYER_PREFIX$idx")
                ?.setProperties(
                    rasterOpacity(0f),
                    visibility(Property.NONE)
                )
        }

        // Make layers inside the new preload window visible (preloaded at 0f, active at 0.75f)
        for (idx in newWindow) {
            val opacity = if (idx == newIndex) ACTIVE_RADAR_OPACITY else 0f
            style.getLayerAs<RasterLayer>("$RADAR_LAYER_PREFIX$idx")
                ?.setProperties(
                    visibility(Property.VISIBLE),
                    rasterOpacity(opacity)
                )
        }

        lastVisibleIndex = newIndex
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                mapView.apply {
                    getMapAsync { map ->
                        val initialTarget = uiState.userLocation?.let {
                            LatLng(it.latitude, it.longitude)
                        } ?: LatLng(GERMANY_LAT, GERMANY_LON)
                        val initialZoom = if (uiState.userLocation != null) {
                            USER_FOCUS_ZOOM
                        } else {
                            INITIAL_ZOOM
                        }

                        map.cameraPosition = CameraPosition.Builder()
                            .target(initialTarget)
                            .zoom(initialZoom)
                            .build()

                        mapLibreMap = map
                    }
                }
            }
        )

        // Top floating header row: Title pill on left, Layers / Alerts / Coffee buttons on right
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                tonalElevation = 4.dp,
                shadowElevation = 4.dp
            ) {
                Text(
                    text = "Regenorakel",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Basemap switcher (Carto Positron / OpenStreetMap)
                Box {
                    TopActionButton(
                        onClick = { showBasemapMenu = true },
                        contentDescription = "Kartenstil wählen"
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Layers,
                            contentDescription = "Kartenstil wählen"
                        )
                    }

                    DropdownMenu(
                        expanded = showBasemapMenu,
                        onDismissRequest = { showBasemapMenu = false }
                    ) {
                        Text(
                            text = "Basiskarte",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                        BasemapType.entries.forEach { type ->
                            DropdownMenuItem(
                                text = { Text(type.label) },
                                trailingIcon = {
                                    if (uiState.basemapType == type) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "Aktiv"
                                        )
                                    }
                                },
                                onClick = {
                                    viewModel.setBasemapType(type)
                                    showBasemapMenu = false
                                }
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                        Text(
                            text = "Radar-Quelle",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                        RadarProviderMode.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(mode.label) },
                                trailingIcon = {
                                    if (uiState.radarProviderMode == mode) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "Aktiv"
                                        )
                                    }
                                },
                                onClick = {
                                    viewModel.setRadarProviderMode(mode)
                                    showBasemapMenu = false
                                    if (mode != RadarProviderMode.AUTO) {
                                        val targetProvider = RadarProvider.resolve(mode, null)
                                        mapLibreMap?.animateCamera(
                                            CameraUpdateFactory.newCameraPosition(
                                                CameraPosition.Builder()
                                                    .target(
                                                        LatLng(
                                                            targetProvider.defaultLat,
                                                            targetProvider.defaultLon
                                                        )
                                                    )
                                                    .zoom(targetProvider.defaultZoom)
                                                    .build()
                                            ),
                                            700
                                        )
                                    }
                                }
                            )
                        }
                    }
                }

                // Rain alerts settings button
                TopActionButton(
                    onClick = { showAlertsDialog = true },
                    contentDescription = "Regenwarnungen"
                ) {
                    Icon(
                        imageVector = if (uiState.rainAlertsEnabled) {
                            Icons.Rounded.NotificationsActive
                        } else {
                            Icons.Rounded.NotificationsNone
                        },
                        contentDescription = "Regenwarnungen",
                        tint = if (uiState.rainAlertsEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }

                // About & Licenses button
                TopActionButton(
                    onClick = { showLicensesDialog = true },
                    contentDescription = "Über & Lizenzen"
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = "Über & Lizenzen"
                    )
                }
            }
        }

        // Bottom stack: compact "Mein Standort" FAB + sleek Radar Control Panel
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SmallFloatingActionButton(
                onClick = {
                    if (LocationHelper.hasForegroundLocationPermission(context)) {
                        hasForegroundLocation = true
                        locateAndFocusUser()
                    } else {
                        foregroundLocationLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                    }
                },
                modifier = Modifier.align(Alignment.End),
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary
            ) {
                Icon(
                    imageVector = Icons.Rounded.MyLocation,
                    contentDescription = "Auf meinen Standort fokussieren",
                    modifier = Modifier.size(20.dp)
                )
            }

            RadarControlPanel(
                uiState = uiState,
                onTogglePlayPause = viewModel::togglePlayPause,
                onSliderValueChange = { index -> viewModel.selectFrame(index, pauseAnimation = true) },
                onRefresh = viewModel::refreshTimeline,
                onOpenLicenses = { showLicensesDialog = true },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    // Rain Alerts & Background Location ("Immer zulassen") Dialog
    if (showAlertsDialog) {
        RainAlertsDialog(
            uiState = uiState,
            hasForegroundLocation = hasForegroundLocation,
            hasBackgroundLocation = hasBackgroundLocation,
            hasNotificationPermission = hasNotificationPermission,
            onToggleAlerts = { enabled ->
                if (!enabled) {
                    viewModel.setRainAlertsEnabled(false)
                } else {
                    if (!LocationHelper.hasNotificationPermission(context) &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        viewModel.setRainAlertsEnabled(true)
                    }
                    if (!LocationHelper.hasForegroundLocationPermission(context)) {
                        foregroundLocationLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                    }
                }
            },
            onRequestBackgroundLocation = {
                if (!LocationHelper.hasForegroundLocationPermission(context)) {
                    foregroundLocationLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // On Android 11+, system redirects to App Location Settings for "Immer zulassen"
                    backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                    backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }
            },
            onOpenAppSettings = {
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)
                )
                context.startActivity(intent)
            },
            onCheckNow = viewModel::runManualRainCheck,
            onDismiss = { showAlertsDialog = false }
        )
    }

    // About & Open-Source Licenses Dialog
    if (showLicensesDialog) {
        AboutAndLicensesDialog(
            onDismiss = { showLicensesDialog = false }
        )
    }
}

private fun buildPreloadWindow(activeIndex: Int, frameCount: Int): Set<Int> {
    if (frameCount <= 0) return emptySet()
    return setOf(
        activeIndex.coerceIn(0, frameCount - 1),
        (activeIndex + 1) % frameCount,
        (activeIndex + 2) % frameCount
    )
}

private fun updateUserLocationMarker(style: Style, location: UserLocation?) {
    if (location == null) return

    val feature = Feature.fromGeometry(Point.fromLngLat(location.longitude, location.latitude))
    val existingSource = style.getSourceAs<GeoJsonSource>(USER_LOCATION_SOURCE_ID)
    if (existingSource != null) {
        existingSource.setGeoJson(feature)
    } else {
        style.addSource(GeoJsonSource(USER_LOCATION_SOURCE_ID, feature))
    }

    if (style.getLayer(USER_LOCATION_HALO_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(USER_LOCATION_HALO_LAYER_ID, USER_LOCATION_SOURCE_ID).withProperties(
                circleRadius(14f),
                circleColor("#331E88E5")
            )
        )
    }

    if (style.getLayer(USER_LOCATION_DOT_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(USER_LOCATION_DOT_LAYER_ID, USER_LOCATION_SOURCE_ID).withProperties(
                circleRadius(7f),
                circleColor("#1E88E5"),
                circleStrokeWidth(2.5f),
                circleStrokeColor("#FFFFFF")
            )
        )
    }
}

@Composable
private fun TopActionButton(
    onClick: () -> Unit,
    contentDescription: String,
    content: @Composable () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        tonalElevation = 4.dp,
        shadowElevation = 4.dp,
        modifier = Modifier.size(42.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun RainAlertsDialog(
    uiState: RadarUiState,
    hasForegroundLocation: Boolean,
    hasBackgroundLocation: Boolean,
    hasNotificationPermission: Boolean,
    onToggleAlerts: (Boolean) -> Unit,
    onRequestBackgroundLocation: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onCheckNow: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.NotificationsActive,
                contentDescription = null
            )
        },
        title = { Text("Regenwarnungen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Prüft regelmäßig die DWD-2-Stunden-Prognose für deinen Standort und benachrichtigt dich, wenn sich ein Regenfeld nähert.",
                    style = MaterialTheme.typography.bodyMedium
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Benachrichtigungen aktiv",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Switch(
                        checked = uiState.rainAlertsEnabled,
                        onCheckedChange = onToggleAlerts
                    )
                }

                HorizontalDivider()

                // Background location ("Immer zulassen") status & action
                Text(
                    text = when {
                        hasBackgroundLocation ->
                            "Standort im Hintergrund: Immer zugelassen ✓"
                        hasForegroundLocation ->
                            "Standort aktuell nur bei App-Nutzung. Für automatische Hintergrund-Updates kannst du \"Immer zulassen\" aktivieren."
                        else ->
                            "Standortberechtigung noch nicht erteilt."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (!hasBackgroundLocation) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onRequestBackgroundLocation) {
                            Text(
                                if (hasForegroundLocation) "\"Immer zulassen\"" else "Standort erlauben"
                            )
                        }
                        if (hasForegroundLocation) {
                            TextButton(onClick = onOpenAppSettings) {
                                Text("Einstellungen")
                            }
                        }
                    }
                }

                if (!hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Text(
                        text = "Hinweis: Bitte Benachrichtigungen für Regenorakel zulassen.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                HorizontalDivider()

                // Manual immediate check button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    OutlinedButton(
                        onClick = onCheckNow,
                        enabled = !uiState.isCheckingRain
                    ) {
                        if (uiState.isCheckingRain) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Prüfe DWD...")
                        } else {
                            Text("Jetzt prüfen")
                        }
                    }
                }

                uiState.rainCheckSummary?.let { summary ->
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Schließen")
            }
        }
    )
}

@Composable
private fun AboutAndLicensesDialog(
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null
            )
        },
        title = { Text("Über Regenorakel & Lizenzen") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LicenseSection(
                    title = "Niederschlagsradar & Prognosen",
                    body = "• Deutschland: Deutscher Wetterdienst (DWD) – Radar_rv_product_1x1km_ger (Open Data / GeoNutzV)\n" +
                        "• Europa: Deutscher Wetterdienst (DWD) – ICON-EU 1h-Niederschlagsprognose (Open Data / GeoNutzV)\n" +
                        "• Finnland: Finnish Meteorological Institute (FMI) – Radar WMS (CC BY 4.0)"
                )

                HorizontalDivider()

                LicenseSection(
                    title = "Kartenmaterial (App)",
                    body = "© OpenFreeMap (openfreemap.org)\n" +
                        "© OpenMapTiles\n" +
                        "Kartendaten: © OpenStreetMap-Mitwirkende (ODbL)."
                )

                HorizontalDivider()

                LicenseSection(
                    title = "Kartenmaterial (Widget)",
                    body = "© Bundesamt für Kartographie und Geodäsie (BKG)\n" +
                        "Dienst: TopPlusOpen WMS (sgx.geodatenzentrum.de).\n" +
                        "Lizenz: Datenlizenz Deutschland – Namensnennung – Version 2.0 (dl-de/by-2-0)."
                )

                HorizontalDivider()

                LicenseSection(
                    title = "Open-Source-Bibliotheken",
                    body = "• MapLibre Native Android SDK (BSD-2-Clause License)\n" +
                        "• Jetpack Compose, AndroidX, WorkManager & Kotlin (Apache License 2.0)"
                )

                HorizontalDivider()

                LicenseSection(
                    title = "Datenschutz",
                    body = "Dein Standort wird ausschließlich lokal auf deinem Gerät gespeichert " +
                        "und nur zur Kartenzentrierung sowie für anonyme Kartenausschnitt-Abfragen " +
                        "beim DWD und BKG verwendet. Kein Tracking, keine eigenen Server."
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Schließen")
            }
        }
    )
}

@Composable
private fun LicenseSection(
    title: String,
    body: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RadarControlPanel(
    uiState: RadarUiState,
    onTogglePlayPause: () -> Unit,
    onSliderValueChange: (Int) -> Unit,
    onRefresh: () -> Unit,
    onOpenLicenses: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentFrame = uiState.currentFrame
    val maxIndex = (uiState.frames.size - 1).coerceAtLeast(1)

    ElevatedCard(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = currentFrame?.localTimeLabel ?: "--:-- Uhr",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    if (currentFrame != null) {
                        OffsetBadge(offsetMinutes = currentFrame.offsetMinutes)
                    }
                }

                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Radarzeit aktualisieren",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledIconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = if (uiState.isPlaying) {
                            Icons.Rounded.Pause
                        } else {
                            Icons.Rounded.PlayArrow
                        },
                        contentDescription = if (uiState.isPlaying) "Pause" else "Abspielen",
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Slider(
                    value = uiState.selectedIndex.toFloat(),
                    onValueChange = { value -> onSliderValueChange(value.roundToInt()) },
                    valueRange = 0f..maxIndex.toFloat(),
                    steps = (maxIndex - 1).coerceAtLeast(0),
                    modifier = Modifier
                        .weight(1f)
                        .height(32.dp)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenLicenses),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Daten: ${uiState.activeProvider.shortName} • © OpenFreeMap / © OSM",
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Lokalzeit",
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun OffsetBadge(offsetMinutes: Int) {
    val label = RadarProvider.formatOffsetLabel(offsetMinutes)

    val containerColor = when {
        offsetMinutes == 0 -> MaterialTheme.colorScheme.primaryContainer
        offsetMinutes < 0 -> MaterialTheme.colorScheme.surfaceVariant
        else -> MaterialTheme.colorScheme.secondaryContainer
    }

    val contentColor = when {
        offsetMinutes == 0 -> MaterialTheme.colorScheme.onPrimaryContainer
        offsetMinutes < 0 -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}
