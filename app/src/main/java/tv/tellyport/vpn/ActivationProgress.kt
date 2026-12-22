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
    data class Active(val profileId: String, val summary: String) : ActivationProgress()
    data class Warning(val profileId: String, val message: String) : ActivationProgress()
}

/**
 * The parts of a switch, in the order they finish: the location starts before the VPN connects,
 * but its first fix is awaited after.
 */
enum class ActivationStage { VPN, LOCATION, COUNTRY, APP }
