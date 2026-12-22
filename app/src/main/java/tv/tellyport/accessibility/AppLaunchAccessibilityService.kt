package tv.tellyport.accessibility

import tv.tellyport.log.TellyportLog
import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tv.tellyport.TellyportApplication

/**
 * Live connectivity state of [AppLaunchAccessibilityService] observable by the UI.
 */
object AccessibilityServiceState {
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    internal fun setConnected(connected: Boolean) {
        _isConnected.value = connected
    }

    /**
     * Checks both live service binding and `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES`.
     */
    fun isEnabledInSettings(context: Context): Boolean {
        if (_isConnected.value) return true
        val expectedComponent = ComponentName(context, AppLaunchAccessibilityService::class.java)
            .flattenToString()
        val shortComponent = ComponentName(context, AppLaunchAccessibilityService::class.java)
            .flattenToShortString()
        val enabled = try {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "a11y: Failed to read enabled accessibility services")
            ""
        }
        return enabled.split(':').any { entry ->
            entry.equals(expectedComponent, ignoreCase = true) ||
                entry.equals(shortComponent, ignoreCase = true)
        }
    }

    fun buildAdbEnableCommand(packageName: String): String {
        return "adb shell settings put secure enabled_accessibility_services " +
            "$packageName/${AppLaunchAccessibilityService::class.java.name} && " +
            "adb shell settings put secure accessibility_enabled 1"
    }
}

/**
 * Minimalist [AccessibilityService] listening strictly to
 * [AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED] (with `canRetrieveWindowContent="false"`)
 * to silently intercept mapped streaming app launches on Google TV.
 */
class AppLaunchAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var overlayBanner: TvOverlayBannerController? = null
    private var engine: AppLaunchInterceptionEngine? = null

    // The system says so when an app is force stopped (not when it merely goes to the
    // background), which can turn its profile off. Only the system sends this broadcast.
    private val packageRestartedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_PACKAGE_RESTARTED) return
            val pkg = intent.data?.schemeSpecificPart ?: return
            val currentEngine = engine ?: return
            serviceScope.launch {
                try {
                    currentEngine.handlePackageForceStopped(pkg)
                } catch (ex: Exception) {
                    if (ex is kotlinx.coroutines.CancellationException) throw ex
                    TellyportLog.failure(ex, "a11y: Failed to handle a force-stopped app")
                }
            }
        }
    }
    private var packageRestartedRegistered = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityServiceState.setConnected(true)

        val app = applicationContext as? TellyportApplication ?: return
        val resolvedHomePackage = resolveDefaultHomePackage()
        overlayBanner?.dismiss()
        val banner = TvOverlayBannerController(
            context = this,
            mainHandler = mainHandler
        )
        overlayBanner = banner

        engine = AppLaunchInterceptionEngine(
            scope = serviceScope,
            profilesProvider = { app.profileRepository.getProfilesSnapshot() },
            autoDisconnectSettingsProvider = { app.profileRepository.getAutoDisconnectSettingsSnapshot() },
            hasActiveSessionOrVpn = {
                app.vpnNetworkMonitor.refreshState().isConnected ||
                    app.profileRepository.getActiveSessionSnapshot() != null ||
                    tv.tellyport.location.MockLocationState.status.value.isActive
            },
            activeProfileIdProvider = {
                app.profileRepository.getActiveSessionSnapshot()?.profileId
                    ?: tv.tellyport.location.MockLocationState.status.value
                        .takeIf { it.isActive }?.activeProfileId
            },
            coordinator = app.activationCoordinator,
            forceStopper = app.shizukuForceStopper,
            performGlobalHomeAction = { performGlobalAction(GLOBAL_ACTION_HOME) },
            showToast = { message ->
                banner.show(message, isWarning = false)
            },
            showBanner = { message, isWarning ->
                banner.show(message, isWarning = isWarning)
            },
            additionalLauncherPackages = setOfNotNull(resolvedHomePackage)
        )
        registerPackageRestartedReceiver()
    }

    private fun registerPackageRestartedReceiver() {
        if (packageRestartedRegistered) return
        val filter = IntentFilter(Intent.ACTION_PACKAGE_RESTARTED).apply { addDataScheme("package") }
        try {
            ContextCompat.registerReceiver(this, packageRestartedReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            packageRestartedRegistered = true
            TellyportLog.event("a11y: Watching for apps being force stopped")
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "a11y: Couldn't watch for apps being force stopped")
        }
    }

    private fun unregisterPackageRestartedReceiver() {
        if (!packageRestartedRegistered) return
        packageRestartedRegistered = false
        try {
            unregisterReceiver(packageRestartedReceiver)
        } catch (ex: IllegalArgumentException) {
            TellyportLog.failure(ex, "a11y: Force-stop receiver was already unregistered")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return
        }
        val pkg = event.packageName?.toString() ?: return
        val currentEngine = engine ?: return

        // Sequence events here, in delivery order, since serviceScope handles them concurrently.
        val sequence = currentEngine.nextEventSequence()
        serviceScope.launch {
            currentEngine.handleEvent(eventType, pkg, sequence)
        }
    }

    override fun onInterrupt() {
        engine?.cancelHomeAutoDisconnectTimer()
        overlayBanner?.dismiss()
    }

    override fun onDestroy() {
        unregisterPackageRestartedReceiver()
        engine?.cancelHomeAutoDisconnectTimer()
        engine = null
        overlayBanner?.dismiss()
        overlayBanner = null
        AccessibilityServiceState.setConnected(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun resolveDefaultHomePackage(): String? {
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
            }
            @Suppress("DEPRECATION")
            val resolved = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            resolved?.activityInfo?.packageName
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "a11y: Failed to resolve default home launcher package")
            null
        }
    }
}
