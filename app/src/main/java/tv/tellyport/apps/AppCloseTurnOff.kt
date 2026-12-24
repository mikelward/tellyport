package tv.tellyport.apps

import com.mikelward.androidlog.safe
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.ProfileRepository
import tv.tellyport.data.RegionalProfile
import tv.tellyport.log.TellyportLog
import tv.tellyport.vpn.ProfileActivationCoordinator

/**
 * Turns the profile off when its app is force stopped, with
 * [AutoDisconnectSettings.whenAppCloses] on. Used by auto-switch, and by Tellyport itself
 * when auto-switch is off.
 */
class AppCloseTurnOff(
    private val autoDisconnectSettingsProvider: suspend () -> AutoDisconnectSettings,
    private val hasActiveSessionOrVpn: suspend () -> Boolean,
    private val profilesProvider: suspend () -> List<RegionalProfile>,
    // The profile that is on now, if any.
    private val activeProfileIdProvider: suspend () -> String?,
    private val coordinator: ProfileActivationCoordinator,
    // Tellyport stopped it itself, to reopen it in the right region.
    private val isOwnForceStop: (String) -> Boolean = { false }
) {
    /**
     * Turns off the profile whose app [packageName] was just force stopped, and returns it; null
     * when nothing was turned off. [mayProceed] is asked before the lookups and again after, so
     * a caller can give way to something newer the user did meanwhile.
     */
    suspend fun handle(packageName: String, mayProceed: () -> Boolean = { true }): RegionalProfile? {
        if (!autoDisconnectSettingsProvider().whenAppCloses) return null
        if (!mayCloseNow(packageName, mayProceed)) return null
        if (!hasActiveSessionOrVpn()) return null
        val profiles = profilesProvider()
        val activeId = activeProfileIdProvider()
        // The closed app's profile is on: it started the session, or shares it (same country and
        // tunnel), which leaves the session's recorded owner unchanged.
        val profile = ProfileRepository.findProfilesForPackage(profiles, packageName)
            .firstOrNull { it.id == activeId || coordinator.isProfileCurrentlySatisfied(it) }
            ?: return null
        // The user may have started something meanwhile: that newer choice wins over this close.
        if (!mayCloseNow(packageName, mayProceed)) return null
        TellyportLog.event("autoDisconnect: %s's app was closed; turning it off", safe(profile.id))
        coordinator.deactivateAll()
        return profile
    }

    private fun mayCloseNow(packageName: String, mayProceed: () -> Boolean): Boolean =
        mayProceed() && !coordinator.isActivating() && !isOwnForceStop(packageName)
}
