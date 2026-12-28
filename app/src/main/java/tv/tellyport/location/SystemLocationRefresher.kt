package tv.tellyport.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import com.mikelward.androidlog.safe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import tv.tellyport.log.TellyportLog
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * Requests a single bounded location fix from Android's [LocationManager] after a profile
 * connects, nudging the system's location pipeline (including automatic time-zone detection)
 * to pick up the new region before a streaming app opens.
 *
 * Best-effort: skips cleanly when permission is missing or no provider is enabled, cancels any
 * in-flight request on timeout or cancellation, and never logs coordinates.
 */
class SystemLocationRefresher(
    private val context: Context,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val locationManagerProvider: () -> LocationManager? = {
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    },
    private val hasLocationPermission: () -> Boolean = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    },
    private val callbackExecutor: Executor = ContextCompat.getMainExecutor(context)
) {
    /**
     * Requests a single fix with a bounded timeout. Returns `true` if a fix arrived, `false` if
     * skipped, timed out, or unavailable.
     */
    suspend fun refresh(): Boolean {
        if (!hasLocationPermission()) {
            TellyportLog.event("location: Skipping post-connect location refresh; location permission not granted")
            return false
        }
        val manager = locationManagerProvider()
        if (manager == null) {
            TellyportLog.event("location: Skipping post-connect location refresh; LocationManager unavailable")
            return false
        }
        val provider = selectProvider(manager)
        if (provider == null) {
            TellyportLog.event("location: Skipping post-connect location refresh; no enabled provider")
            return false
        }
        return try {
            val location = withTimeoutOrNull(timeoutMs) {
                requestSingleFix(manager, provider)
            }
            TellyportLog.event(
                "location: Post-connect location refresh via %s: %s",
                safe(provider),
                safe(if (location != null) "received" else "timed out")
            )
            location != null
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: SecurityException) {
            TellyportLog.failure(ex, "location: Post-connect location refresh denied")
            false
        } catch (ex: RuntimeException) {
            TellyportLog.failure(ex, "location: Post-connect location refresh failed")
            false
        }
    }

    private fun selectProvider(manager: LocationManager): String? {
        val available = try {
            manager.allProviders
        } catch (ex: RuntimeException) {
            TellyportLog.failure(ex, "location: Failed to list location providers")
            return null
        }
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }
        return candidates.firstOrNull { provider ->
            provider in available && isProviderEnabledSafely(manager, provider)
        }
    }

    private fun isProviderEnabledSafely(manager: LocationManager, provider: String): Boolean = try {
        manager.isProviderEnabled(provider)
    } catch (ex: RuntimeException) {
        TellyportLog.failure(ex, "location: Failed to check provider state")
        false
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleFix(
        manager: LocationManager,
        provider: String
    ): Location? = suspendCancellableCoroutine { cont ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            try {
                manager.getCurrentLocation(provider, signal, callbackExecutor) { location ->
                    if (cont.isActive) {
                        cont.resume(location)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: RuntimeException) {
                if (cont.isActive) {
                    TellyportLog.failure(ex, "location: getCurrentLocation failed")
                    cont.resume(null)
                }
            }
        } else {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (cont.isActive) {
                        cont.resume(location)
                    }
                }

                @Deprecated("Deprecated in Android API 29")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
            cont.invokeOnCancellation {
                try {
                    manager.removeUpdates(listener)
                } catch (ex: SecurityException) {
                    TellyportLog.failure(ex, "location: Failed to remove single-update listener")
                } catch (ex: RuntimeException) {
                    TellyportLog.failure(ex, "location: Failed to remove single-update listener")
                }
            }
            try {
                @Suppress("DEPRECATION")
                manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: RuntimeException) {
                if (cont.isActive) {
                    TellyportLog.failure(ex, "location: requestSingleUpdate failed")
                    cont.resume(null)
                }
            }
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 2_000L
    }
}
