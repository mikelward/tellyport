package tv.tellyport.vpn

/**
 * Step-by-step progress reported during profile activation.
 */
sealed class ActivationProgress {
    data object Idle : ActivationProgress()
    /** [secondsLeft] counts down while waiting on the VPN, so the wait is visible. */
    data class InProgress(
        val profileId: String,
        val message: String,
        val secondsLeft: Int? = null,
        /** Which part of the switch this is, so a stall shows where it stalled. */
        val stage: ActivationStage? = null
    ) : ActivationProgress()
    data class Active(
        val profileId: String,
        val summary: String,
        val notice: String? = null
    ) : ActivationProgress()
    /**
     * [exit] is where the profile's own VPN came out, when its country check found the wrong
     * country, through the network [networkHandle].
     */
    data class Warning(
        val profileId: String,
        val message: String,
        val exit: tv.tellyport.data.VpnExit? = null,
        val networkHandle: Long? = null,
        /** The app that a flagged server kept closed, for the user to open all the same. */
        val openAnyway: OpenAnyway? = null
    ) : ActivationProgress()
}

/** An app Tellyport didn't open because every server it could try is flagged. */
data class OpenAnyway(val profileId: String, val packageName: String, val linkUri: String? = null)

/**
 * The parts of a switch, in the order they finish: the location starts before the VPN connects,
 * but its first fix is awaited after.
 */
enum class ActivationStage { VPN, LOCATION, COUNTRY, APP }
