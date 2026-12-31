package tv.tellyport.accessibility

import tv.tellyport.log.TellyportLog
import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tv.tellyport.R
import tv.tellyport.TellyportApplication
import tv.tellyport.apps.LauncherOpenAppActivity

/**
 * Live connectivity state of [AppLaunchAccessibilityService] observable by the UI.
 */
object AccessibilityServiceState {
    /**
     * Disabled while [AppLaunchAccessibilityService] is unregistered in `AndroidManifest.xml` for
     * Google Play compliance. The service, interception engine, and overlay code stay in source so
     * it can be re-enabled later; mapped apps open from Tellyport, phone shortcuts, or launchers
     * such as Tellypad and Type Launcher.
     */
    const val isSupported: Boolean = false

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    internal fun setConnected(connected: Boolean) {
        _isConnected.value = connected
    }

    /**
     * Checks both live service binding and `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES`.
     */
    fun isEnabledInSettings(context: Context): Boolean {
        if (!isSupported) return false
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
            showProgressBanner = { message ->
                banner.showProgress(message)
            },
            dismissProgressBanner = {
                banner.dismissProgress()
            },
            formatSecondsLeft = { message, seconds ->
                getString(R.string.seconds_left, message, seconds)
            },
            showOpenAnyway = ::showOpenAnyway,
            additionalLauncherPackages = setOfNotNull(resolvedHomePackage),
            transientOverlayPackagesProvider = ::resolveDynamicTransientOverlayPackages,
            browserPackagesProvider = ::resolveInstalledBrowserPackages,
            isOwnForceStop = { tv.tellyport.shizuku.OwnForceStops.isRecent(it) }
        ).also { connected ->
            // While auto-switch runs, it handles an app being force stopped: it knows what's in front.
            app.accessibilityAppCloseHandler = { pkg -> connected.handlePackageForceStopped(pkg) }
        }
    }

    private fun showOpenAnyway(): Boolean = try {
        startActivity(
            Intent(this, LauncherOpenAppActivity::class.java)
                .setAction(LauncherOpenAppActivity.ACTION_SHOW_OPEN_ANYWAY)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (ex: RuntimeException) {
        TellyportLog.failure(ex, "a11y: Couldn't show Open anyway")
        false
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
        (applicationContext as? TellyportApplication)?.accessibilityAppCloseHandler = null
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

    private fun resolveDynamicTransientOverlayPackages(): Set<String> = buildSet {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.enabledInputMethodList?.forEach { info ->
                info.packageName?.takeIf { it.isNotBlank() }?.let(::add)
            }
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "a11y: Failed to query enabled input methods")
        }
        try {
            val raw = Settings.Secure.getString(contentResolver, "screensaver_components").orEmpty()
            raw.split(',').forEach { entry ->
                ComponentName.unflattenFromString(entry.trim())?.packageName
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::add)
            }
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "a11y: Failed to read screensaver components")
        }
    }

    private fun resolveInstalledBrowserPackages(): Set<String> = try {
        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        @Suppress("DEPRECATION")
        packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo?.packageName?.takeIf { pkg -> pkg.isNotBlank() } }
            .toSet()
    } catch (ex: Exception) {
        TellyportLog.failure(ex, "a11y: Failed to query browser packages")
        emptySet()
    }
}
