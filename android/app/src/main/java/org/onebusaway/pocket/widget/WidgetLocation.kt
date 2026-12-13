package org.onebusaway.pocket.widget

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.onebusaway.pocket.model.WidgetPosition
import org.onebusaway.pocket.ui.map.LocationPermission

internal object WidgetLocation {
    fun isAllowed(context: Context): Boolean = LocationPermission.hasPermission(context)

    @SuppressLint("MissingPermission")
    suspend fun find(context: Context): WidgetPosition? {
        if (!isAllowed(context)) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        val freshSince = SystemClock.elapsedRealtimeNanos() - TimeUnit.MINUTES.toNanos(2)
        val recent = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { it.elapsedRealtimeNanos >= freshSince }
            .maxByOrNull { it.elapsedRealtimeNanos }

        val location = recent ?: withTimeoutOrNull(10_000) {
            providers.firstNotNullOfOrNull { provider -> current(context, manager, provider) }
        }
        return location?.let { WidgetPosition(it.latitude, it.longitude) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun current(context: Context, manager: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { continuation ->
            val cancellation = CancellationSignal()
            continuation.invokeOnCancellation { cancellation.cancel() }
            try {
                LocationManagerCompat.getCurrentLocation(
                    manager, provider, cancellation, ContextCompat.getMainExecutor(context),
                ) { continuation.resume(it) }
            } catch (_: SecurityException) {
                continuation.resume(null)
            } catch (_: IllegalArgumentException) {
                continuation.resume(null)
            }
        }
}
