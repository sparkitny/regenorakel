package de.regenorakel

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat

object LocationHelper {

    fun hasForegroundLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasBackgroundLocationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return hasForegroundLocationPermission(context)
        }
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return true
        }
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun getBestLastKnownLocation(context: Context): UserLocation? {
        if (!hasForegroundLocationPermission(context)) return null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null

        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }

        var best: Location? = null
        for (provider in providers) {
            val loc = runCatching {
                if (manager.isProviderEnabled(provider) || provider == LocationManager.PASSIVE_PROVIDER) {
                    manager.getLastKnownLocation(provider)
                } else {
                    null
                }
            }.getOrNull()

            if (loc != null && (best == null || loc.time > best.time)) {
                best = loc
            }
        }

        return best?.let { UserLocation(it.latitude, it.longitude) }
    }

    @SuppressLint("MissingPermission")
    fun requestFreshLocation(
        context: Context,
        onLocation: (UserLocation?) -> Unit
    ) {
        if (!hasForegroundLocationPermission(context)) {
            onLocation(null)
            return
        }

        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (manager == null) {
            onLocation(null)
            return
        }

        // First deliver last known immediately if available, then try to refine
        val fallback = getBestLastKnownLocation(context)

        val preferredProvider = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                runCatching { manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false) ->
                LocationManager.FUSED_PROVIDER
            runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) ->
                LocationManager.GPS_PROVIDER
            runCatching { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) ->
                LocationManager.NETWORK_PROVIDER
            else -> null
        }

        if (preferredProvider == null) {
            onLocation(fallback)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                manager.getCurrentLocation(
                    preferredProvider,
                    CancellationSignal(),
                    ContextCompat.getMainExecutor(context)
                ) { loc ->
                    if (loc != null) {
                        onLocation(UserLocation(loc.latitude, loc.longitude))
                    } else {
                        onLocation(fallback)
                    }
                }
            }.onFailure {
                onLocation(fallback)
            }
        } else {
            runCatching {
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        manager.removeUpdates(this)
                        onLocation(UserLocation(location.latitude, location.longitude))
                    }
                }
                manager.requestLocationUpdates(
                    preferredProvider,
                    0L,
                    0f,
                    listener,
                    Looper.getMainLooper()
                )
            }.onFailure {
                onLocation(fallback)
            }
        }
    }
}
