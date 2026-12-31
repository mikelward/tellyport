package tv.tellyport.service

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Criteria
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import tv.tellyport.MainActivity
import tv.tellyport.R
import tv.tellyport.TellyportApplication
import tv.tellyport.data.ProfileStore
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.StatusField
import tv.tellyport.data.VpnExit
import tv.tellyport.data.formatProfileLabel
import tv.tellyport.location.LocationPayloadFactory
import tv.tellyport.location.MockLocationPermissionChecker
import tv.tellyport.location.MockLocationState
import tv.tellyport.location.MockLocationStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicLong

/**
 * Android Foreground Service (`foregroundServiceType="location"`) that registers test providers
 * for both [LocationManager.GPS_PROVIDER] and [LocationManager.NETWORK_PROVIDER] and pushes
 * continuous mock location fixes every 1000ms with fresh timestamps and subtle jitter (< 2m).
 */
class MockLocationService : Service() {

    /** Where provider work runs; tests set it before the first start. */
    internal var workerDispatcher: CoroutineDispatcher = Dispatchers.Default
    private val serviceScope by lazy { CoroutineScope(SupervisorJob() + workerDispatcher) }
    private val payloadFactory = LocationPayloadFactory()
    private val activeSessionId = AtomicLong(0L)
    private val notificationGeneration = AtomicLong(0L)
    private val providerLock = Any()
    private val notificationLock = Any()

    /** Optional hook run after building an updated notification, before acquiring [notificationLock]. */
    internal var beforePostNotification: (() -> Unit)? = null

    private var injectionJob: Job? = null
    private var notificationJob: Job? = null
    private var locationManager: LocationManager? = null
    private val registeredProviders = mutableSetOf<String>()

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        ensureNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSpoofingAndSelf(
                    stopRequestId = intent.getLongExtra(EXTRA_STOP_REQUEST_ID, 0L).takeIf { it != 0L },
                    awaitWorker = true
                )
                return START_NOT_STICKY
            }

            // The notification's Stop: the VPN too, like Stop in the app. The turn-off sends
            // ACTION_STOP itself, so the service stays in the foreground until it's under way.
            ACTION_TURN_OFF -> {
                TellyportLog.event("notification: Stop pressed")
                (application as TellyportApplication).turnOff(onFailure = { stop(applicationContext) })
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val sessionId = intent.getLongExtra(EXTRA_SESSION_ID, 0L)
                val profileId = intent.getStringExtra(EXTRA_PROFILE_ID) ?: "custom"
                val profileName = intent.getStringExtra(EXTRA_PROFILE_NAME) ?: "Custom"
                val profileIcon = intent.getStringExtra(EXTRA_PROFILE_ICON)
                val tunnelName = intent.getStringExtra(EXTRA_TUNNEL_NAME)
                val latitude = intent.getDoubleExtra(EXTRA_LATITUDE, 0.0)
                val longitude = intent.getDoubleExtra(EXTRA_LONGITUDE, 0.0)
                val altitude = intent.getDoubleExtra(EXTRA_ALTITUDE, 15.0)
                val accuracy = intent.getFloatExtra(EXTRA_ACCURACY_METERS, 5.0f)

                val permissionChecker = MockLocationPermissionChecker(this)
                if (!permissionChecker.hasFineLocationPermission()) {
                    MockLocationState.markInactive(
                        errorMessage = FINE_LOCATION_REQUIRED_MESSAGE,
                        mockPermissionDenied = !permissionChecker.isMockLocationAllowed(),
                        failedSessionId = sessionId
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }

                val fallbackLabel = formatProfileLabel(profileIcon, profileName)
                val initialState = NotificationState(
                    profileLabel = fallbackLabel,
                    exitLines = VpnExit().lines(tunnelName, StatusField.DEFAULTS)
                )
                val initialNotification = buildNotification(initialState)
                val generation: Long

                // Promote to foreground service immediately before doing provider work,
                // serialized with any in-flight notification post from an earlier start.
                try {
                    generation = synchronized(notificationLock) {
                        val next = notificationGeneration.incrementAndGet()
                        startForegroundCompat(initialNotification)
                        next
                    }
                } catch (sec: SecurityException) {
                    MockLocationState.markInactive(
                        errorMessage = "Foreground location service denied: ${sec.message}",
                        mockPermissionDenied = !permissionChecker.isMockLocationAllowed(),
                        failedSessionId = sessionId
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }

                observeNotificationState(
                    generation = generation,
                    profileId = profileId,
                    fallbackLabel = fallbackLabel,
                    fallbackTunnel = tunnelName,
                    initialState = initialState
                )
                startSpoofing(
                    sessionId = sessionId,
                    profileId = profileId,
                    profileName = profileName,
                    latitude = latitude,
                    longitude = longitude,
                    altitude = altitude,
                    accuracyMeters = accuracy
                )
                // Redeliver the start intent if the process is killed so spoofing resumes for the
                // same profile instead of restarting with a null intent and silently stopping.
                return START_REDELIVER_INTENT
            }

            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    private fun startSpoofing(
        sessionId: Long,
        profileId: String,
        profileName: String,
        latitude: Double,
        longitude: Double,
        altitude: Double,
        accuracyMeters: Float
    ) {
        activeSessionId.set(sessionId)
        val previousJob = injectionJob
        val manager = locationManager
        if (manager == null) {
            previousJob?.cancel()
            injectionJob = null
            MockLocationState.markInactive(
                errorMessage = "LocationManager unavailable on this device.",
                failedSessionId = sessionId
            )
            stopSelf()
            return
        }

        injectionJob = serviceScope.launch {
            // Wait for any previous worker iteration to exit completely before replacing providers
            // or publishing the new session state so stale coordinates can never leak into this session.
            previousJob?.cancelAndJoin()
            if (!isActive || activeSessionId.get() != sessionId) return@launch

            try {
                val gpsOk: Boolean
                val networkOk: Boolean
                try {
                    gpsOk = registerTestProvider(manager, LocationManager.GPS_PROVIDER, sessionId)
                    networkOk = registerTestProvider(manager, LocationManager.NETWORK_PROVIDER, sessionId)
                } catch (sec: SecurityException) {
                    if (activeSessionId.get() == sessionId) {
                        MockLocationState.markInactive(
                            errorMessage = "Tellyport is not selected as the Mock Location app in Developer Options.",
                            mockPermissionDenied = true,
                            failedSessionId = sessionId
                        )
                        stopSpoofingAndSelf(preserveErrorState = true)
                    }
                    return@launch
                }

                if (!isActive || activeSessionId.get() != sessionId) return@launch

                if (!gpsOk && !networkOk) {
                    if (activeSessionId.get() == sessionId) {
                        MockLocationState.markInactive(
                            errorMessage = "Unable to register GPS or Network mock location providers.",
                            failedSessionId = sessionId
                        )
                        stopSpoofingAndSelf(preserveErrorState = true)
                    }
                    return@launch
                }

                MockLocationState.update {
                    MockLocationStatus(
                        isActive = true,
                        sessionId = sessionId,
                        failedSessionId = null,
                        activeProfileId = profileId,
                        activeProfileName = profileName,
                        configuredLatitude = latitude,
                        configuredLongitude = longitude,
                        configuredAltitude = altitude,
                        configuredAccuracyMeters = accuracyMeters,
                        gpsProviderRegistered = gpsOk,
                        networkProviderRegistered = networkOk,
                        injectionCount = 0L,
                        mockPermissionDenied = false,
                        errorMessage = null
                    )
                }

                var count = 0L
                while (isActive && activeSessionId.get() == sessionId) {
                    try {
                        var lastLat = latitude
                        var lastLon = longitude
                        var lastEpoch = System.currentTimeMillis()

                        if (gpsOk) {
                            if (!isActive || activeSessionId.get() != sessionId) break
                            val gpsLocation = payloadFactory.createLocation(
                                provider = LocationManager.GPS_PROVIDER,
                                baseLatitude = latitude,
                                baseLongitude = longitude,
                                baseAltitude = altitude,
                                accuracyMeters = accuracyMeters
                            )
                            synchronized(providerLock) {
                                if (activeSessionId.get() != sessionId) return@synchronized
                                manager.setTestProviderLocation(LocationManager.GPS_PROVIDER, gpsLocation)
                            }
                            lastLat = gpsLocation.latitude
                            lastLon = gpsLocation.longitude
                            lastEpoch = gpsLocation.time
                        }

                        if (networkOk) {
                            if (!isActive || activeSessionId.get() != sessionId) break
                            val networkLocation = payloadFactory.createLocation(
                                provider = LocationManager.NETWORK_PROVIDER,
                                baseLatitude = latitude,
                                baseLongitude = longitude,
                                baseAltitude = altitude,
                                accuracyMeters = maxOf(accuracyMeters, 8.0f)
                            )
                            synchronized(providerLock) {
                                if (activeSessionId.get() != sessionId) return@synchronized
                                manager.setTestProviderLocation(
                                    LocationManager.NETWORK_PROVIDER,
                                    networkLocation
                                )
                            }
                            if (!gpsOk) {
                                lastLat = networkLocation.latitude
                                lastLon = networkLocation.longitude
                                lastEpoch = networkLocation.time
                            }
                        }

                        if (!isActive || activeSessionId.get() != sessionId) break
                        count += 1
                        val recorded = MockLocationState.recordFixIfSessionMatches(
                            sessionId = sessionId,
                            latitude = lastLat,
                            longitude = lastLon,
                            epochMs = lastEpoch,
                            injectionCount = count
                        )
                        if (!recorded) break
                    } catch (sec: SecurityException) {
                        if (activeSessionId.get() == sessionId) {
                            MockLocationState.markInactive(
                                errorMessage = "Mock location permission revoked: ${sec.message}",
                                mockPermissionDenied = true,
                                failedSessionId = sessionId
                            )
                            stopSpoofingAndSelf(preserveErrorState = true)
                        }
                        break
                    } catch (ex: Exception) {
                        if (activeSessionId.get() == sessionId) {
                            MockLocationState.update { current ->
                                if (current.sessionId != sessionId) {
                                    current
                                } else {
                                    current.copy(errorMessage = "Location push error: ${ex.message}")
                                }
                            }
                        }
                    }

                    delay(UPDATE_INTERVAL_MS)
                }
            } finally {
                if (activeSessionId.get() == 0L) {
                    removeAllTestProviders()
                }
            }
        }
    }

    internal var addAndEnableProvider: (LocationManager, String) -> Unit = { manager, provider ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val properties = ProviderProperties.Builder()
                .setHasNetworkRequirement(false)
                .setHasSatelliteRequirement(false)
                .setHasCellRequirement(false)
                .setHasMonetaryCost(false)
                .setHasAltitudeSupport(true)
                .setHasSpeedSupport(true)
                .setHasBearingSupport(true)
                .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
                .setAccuracy(ProviderProperties.ACCURACY_FINE)
                .build()
            manager.addTestProvider(provider, properties)
        } else {
            addLegacyTestProvider(manager, provider)
        }
        manager.setTestProviderEnabled(provider, true)
    }

    internal fun registerTestProvider(
        manager: LocationManager,
        provider: String,
        sessionId: Long
    ): Boolean {
        synchronized(providerLock) {
            if (activeSessionId.get() != sessionId) return false

            // Clear any stale provider left behind from an abrupt process kill.
            try {
                manager.removeTestProvider(provider)
            } catch (ex: IllegalArgumentException) {
                // Provider was not registered; expected on clean startup.
                TellyportLog.event("mockLocation: Test provider %s was not previously registered: %s", safe(provider), safe(ex.javaClass.simpleName))
            } catch (sec: SecurityException) {
                // Re-thrown below during addTestProvider so caller handles mock-permission state.
                TellyportLog.event("mockLocation: Cannot remove stale %s test provider without mock permission: %s", safe(provider), safe(sec.javaClass.simpleName))
            }

            if (activeSessionId.get() != sessionId) return false

            return try {
                addAndEnableProvider(manager, provider)
                registeredProviders.add(provider)
                true
            } catch (sec: SecurityException) {
                throw sec
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "mockLocation: Failed to register %s test provider", safe(provider))
                false
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("WrongConstant")
    private fun addLegacyTestProvider(manager: LocationManager, provider: String) {
        // Pre-API 31 addTestProvider takes Criteria.POWER_LOW / Criteria.ACCURACY_FINE; API 31+
        // updated the @IntDef annotation to ProviderProperties constants with identical values.
        manager.addTestProvider(
            provider,
            false, // requiresNetwork
            false, // requiresSatellite
            false, // requiresCell
            false, // hasMonetaryCost
            true,  // supportsAltitude
            true,  // supportsSpeed
            true,  // supportsBearing
            Criteria.POWER_LOW,
            Criteria.ACCURACY_FINE
        )
    }

    private fun removeAllTestProviders() {
        val manager = locationManager ?: return
        synchronized(providerLock) {
            val toRemove = registeredProviders.toSet() +
                setOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            registeredProviders.clear()

            toRemove.forEach { provider ->
                try {
                    manager.setTestProviderEnabled(provider, false)
                } catch (ex: Exception) {
                    // Provider may already be removed or mock permission revoked during teardown.
                    TellyportLog.event("mockLocation: Ignoring disable failure for test provider %s: %s", safe(provider), safe(ex.javaClass.simpleName))
                }
                try {
                    manager.removeTestProvider(provider)
                } catch (ex: Exception) {
                    // Provider may not have been registered as a test provider.
                    TellyportLog.event("mockLocation: Ignoring remove failure for test provider %s: %s", safe(provider), safe(ex.javaClass.simpleName))
                }
            }
        }
    }

    /**
     * [awaitWorker] is for a stop requested from outside the worker: it waits for a start still
     * registering its providers, so none outlives this stop and a stopped start can't publish
     * itself as active afterwards. The worker's own failure paths call this from inside the job,
     * where joining it would deadlock, so they only cancel it.
     */
    private fun stopSpoofingAndSelf(
        preserveErrorState: Boolean = false,
        stopRequestId: Long? = null,
        awaitWorker: Boolean = false
    ) {
        activeSessionId.set(0L)
        val notifJob = synchronized(notificationLock) {
            notificationGeneration.incrementAndGet()
            notificationJob.also { notificationJob = null }
        }
        notifJob?.cancel()
        val job = injectionJob
        injectionJob = null
        if (job != null) {
            if (awaitWorker) runBlocking { job.cancelAndJoin() } else job.cancel()
        }
        removeAllTestProviders()
        if (!preserveErrorState) {
            MockLocationState.markInactive(stoppedRequestId = stopRequestId)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        activeSessionId.set(0L)
        val notifJob = synchronized(notificationLock) {
            notificationGeneration.incrementAndGet()
            notificationJob.also { notificationJob = null }
        }
        notifJob?.cancel()
        val jobToStop = injectionJob
        injectionJob = null
        if (jobToStop != null) {
            runBlocking {
                jobToStop.cancelAndJoin()
            }
        }
        removeAllTestProviders()
        val current = MockLocationState.status.value
        if (current.isActive) {
            MockLocationState.markInactive()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun observeNotificationState(
        generation: Long,
        profileId: String,
        fallbackLabel: String,
        fallbackTunnel: String?,
        initialState: NotificationState
    ) {
        val storeFlow = (application as? TellyportApplication)?.profileRepository?.store ?: return
        val newJob = serviceScope.launch {
            var lastPosted = initialState
            try {
                storeFlow
                    .map { store ->
                        buildNotificationState(
                            store = store,
                            profileId = profileId,
                            fallbackLabel = fallbackLabel,
                            fallbackTunnel = fallbackTunnel
                        )
                    }
                    .distinctUntilChanged()
                    .collect { state ->
                        if (notificationGeneration.get() != generation) return@collect
                        if (state != lastPosted) {
                            lastPosted = state
                            updateNotificationIfCurrent(generation, state)
                        }
                    }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "mockLocation: Failed to observe notification status")
            }
        }
        val replaced = synchronized(notificationLock) {
            if (notificationGeneration.get() != generation) {
                newJob.cancel()
                null
            } else {
                notificationJob.also { notificationJob = newJob }
            }
        }
        replaced?.cancel()
    }

    private fun updateNotificationIfCurrent(generation: Long, state: NotificationState) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notification = buildNotification(state)
        beforePostNotification?.invoke()
        synchronized(notificationLock) {
            if (notificationGeneration.get() != generation) return
            manager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(state: NotificationState): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, MockLocationService::class.java).apply {
            action = ACTION_TURN_OFF
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentText = if (state.exitLines.isNotEmpty()) {
            state.exitLines.joinToString(" • ")
        } else {
            getString(R.string.notification_location_active)
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_tellyport)
            .setContentTitle(getString(R.string.notification_location_title, state.profileLabel))
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppPendingIntent)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notification_stop_action),
                stopPendingIntent
            )
        if (state.exitLines.size > 1) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(state.exitLines.joinToString("\n")))
        }
        return builder.build()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    internal data class NotificationState(
        val profileLabel: String,
        val exitLines: List<String>
    )

    companion object {
        const val ACTION_START = "tv.tellyport.action.START_MOCK_LOCATION"
        const val ACTION_STOP = "tv.tellyport.action.STOP_MOCK_LOCATION"
        const val ACTION_TURN_OFF = "tv.tellyport.action.TURN_OFF"
        const val EXTRA_STOP_REQUEST_ID = "tv.tellyport.extra.STOP_REQUEST_ID"

        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_PROFILE_ID = "extra_profile_id"
        const val EXTRA_PROFILE_NAME = "extra_profile_name"
        const val EXTRA_PROFILE_ICON = "extra_profile_icon"
        const val EXTRA_TUNNEL_NAME = "extra_tunnel_name"
        const val EXTRA_LATITUDE = "extra_latitude"
        const val EXTRA_LONGITUDE = "extra_longitude"
        const val EXTRA_ALTITUDE = "extra_altitude"
        const val EXTRA_ACCURACY_METERS = "extra_accuracy_meters"

        const val CHANNEL_ID = "tellyport_mock_location"
        const val NOTIFICATION_ID = 4201
        const val UPDATE_INTERVAL_MS = 1_000L
        internal const val FINE_LOCATION_REQUIRED_MESSAGE =
            "Allow Tellyport's location permission to use mock location."

        internal fun buildNotificationState(
            store: ProfileStore,
            profileId: String,
            fallbackLabel: String,
            fallbackTunnel: String?
        ): NotificationState {
            val liveProfile = store.profiles.firstOrNull { it.id == profileId }
            val label = liveProfile?.displayLabel() ?: fallbackLabel
            val session = store.activeSession?.takeIf { it.profileId == profileId }
            val tunnel = session?.tunnelName ?: liveProfile?.tunnelName ?: fallbackTunnel
            val exit = session?.takeIf { it.countryChecked }?.exit
            val resolvedExit = exit ?: VpnExit()
            val exitLines = resolvedExit.lines(tunnel, store.statusFields, showCountry = store.showExitCountry) +
                listOfNotNull(
                    resolvedExit.notificationSignalLine(
                        showReputation = store.showIpReputation,
                        showStreaming = store.showIpStreaming
                    )
                )
            return NotificationState(profileLabel = label, exitLines = exitLines)
        }

        fun buildStartIntent(
            context: Context,
            profile: RegionalProfile,
            sessionId: Long = 0L
        ): Intent {
            return Intent(context, MockLocationService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_PROFILE_ID, profile.id)
                putExtra(EXTRA_PROFILE_NAME, profile.name)
                putExtra(EXTRA_PROFILE_ICON, profile.displayIcon())
                putExtra(EXTRA_TUNNEL_NAME, profile.tunnelName)
                putExtra(EXTRA_LATITUDE, profile.latitude)
                putExtra(EXTRA_LONGITUDE, profile.longitude)
                putExtra(EXTRA_ALTITUDE, profile.altitude)
                putExtra(EXTRA_ACCURACY_METERS, profile.accuracyMeters)
            }
        }

        fun buildStopIntent(context: Context, stopRequestId: Long = 0L): Intent {
            return Intent(context, MockLocationService::class.java).apply {
                action = ACTION_STOP
                if (stopRequestId != 0L) putExtra(EXTRA_STOP_REQUEST_ID, stopRequestId)
            }
        }

        fun start(context: Context, profile: RegionalProfile, sessionId: Long = 0L) {
            MockLocationState.pendingStart.set(sessionId)
            // Check before startForegroundService: a service started that way that stops without
            // calling startForeground (which needs this permission) crashes the whole app.
            val permissionChecker = MockLocationPermissionChecker(context)
            if (!permissionChecker.hasFineLocationPermission()) {
                TellyportLog.warning("mockLocation: Not starting mock location: fine location permission missing")
                MockLocationState.markInactive(
                    errorMessage = FINE_LOCATION_REQUIRED_MESSAGE,
                    mockPermissionDenied = !permissionChecker.isMockLocationAllowed(),
                    failedSessionId = sessionId
                )
                return
            }
            try {
                ContextCompat.startForegroundService(context, buildStartIntent(context, profile, sessionId))
            } catch (ex: IllegalStateException) {
                TellyportLog.failure(ex, "mockLocation: Unable to start mock location foreground service")
                MockLocationState.markInactive(
                    errorMessage = "Android blocked starting mock location in the background. Open Tellyport and try again.",
                    mockPermissionDenied = !permissionChecker.isMockLocationAllowed(),
                    failedSessionId = sessionId
                )
            } catch (sec: SecurityException) {
                TellyportLog.failure(sec, "mockLocation: SecurityException starting mock location foreground service")
                MockLocationState.markInactive(
                    errorMessage = "Foreground location service denied: ${sec.message}",
                    mockPermissionDenied = !permissionChecker.isMockLocationAllowed(),
                    failedSessionId = sessionId
                )
            }
        }

        fun stop(context: Context, stopRequestId: Long = 0L) {
            // Use stopService as well as ACTION_STOP so cleanup triggers even if not currently foregrounded.
            try {
                context.startService(buildStopIntent(context, stopRequestId))
            } catch (ex: IllegalStateException) {
                // Background startService restriction when service is not foregrounded; fall back to stopService.
                TellyportLog.event("mockLocation: startService(ACTION_STOP) blocked; falling back to stopService: %s", safe(ex.javaClass.simpleName))
                context.stopService(Intent(context, MockLocationService::class.java))
            }
        }
    }
}
