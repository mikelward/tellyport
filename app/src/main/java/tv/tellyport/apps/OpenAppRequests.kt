package tv.tellyport.apps

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Open [packageName] in [profileId]'s region, as a home-screen shortcut asks; with no
 * [profileId], as a launcher asks, in the region of whichever profile has the app. A profile picked
 * in a launcher ([fromLauncher]) needn't have the app: the user chose it just for this.
 */
data class OpenAppRequest(
    val profileId: String?,
    val packageName: String,
    val linkUri: String? = null,
    val fromLauncher: Boolean = false,
)

/**
 * Hands a shortcut's request to the main screen, which does the switch. Kept in the process
 * rather than in an intent, so only Tellyport's own shortcuts, and launchers the user allowed,
 * can ask for a switch.
 */
object OpenAppRequests {
    private val pending = MutableStateFlow<OpenAppRequest?>(null)
    val requests: StateFlow<OpenAppRequest?> = pending.asStateFlow()

    fun post(request: OpenAppRequest) {
        pending.value = request
    }

    /** The request, once: null if another reader took it first. */
    fun take(request: OpenAppRequest): OpenAppRequest? =
        request.takeIf { pending.compareAndSet(it, null) }
}
