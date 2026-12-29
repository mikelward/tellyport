package tv.tellyport.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.vpn.ActivationProgress

class DashboardBannerTest {

    @Test
    fun aMullvadProfileThatCouldNotStartSignedOut_offersSignIn() {
        val london = Samples.profiles().first { it.id == "preset-london" }
        val failed = TellyportUiState(
            profiles = listOf(london),
            activationProgress = ActivationProgress.Warning(london.id, "Sign in to Mullvad first, in Settings under VPN accounts.")
        )
        assertTrue(needsMullvadSignIn(failed))
        assertFalse("Signed in since", needsMullvadSignIn(failed.copy(mullvad = Samples.sampleMullvad())))
        val wireGuard = failed.copy(profiles = listOf(london.copy(vpnBackend = tv.tellyport.data.VpnBackend.WIREGUARD)))
        assertFalse("Another VPN's problem", needsMullvadSignIn(wireGuard))

        val banner = resolveFeedbackBanner(
            progress = failed.activationProgress,
            bannerMessage = null,
            serviceError = null,
            formatSecondsLeft = { message, _ -> message },
            needsMullvadSignIn = true
        )
        assertTrue(banner!!.signInToMullvad)
    }

    @Test
    fun anAppKeptClosedByFlaggedServers_offersOpenAnyway() {
        val app = tv.tellyport.vpn.OpenAnyway("uk", "bbc.iplayer.android")
        val banner = resolveFeedbackBanner(
            progress = ActivationProgress.Warning("uk", "London's VPN is flagged.", openAnyway = app),
            bannerMessage = null,
            serviceError = null,
            formatSecondsLeft = { message, _ -> message }
        )
        assertEquals(app, banner!!.openAnyway)
    }

    @Test
    fun bannerMessageShown_isDismissible() {
        val banner = resolveFeedbackBanner(
            progress = ActivationProgress.Idle,
            bannerMessage = "Saved profile.",
            serviceError = null,
            formatSecondsLeft = { message, seconds -> "$message $seconds s left" }
        )
        assertNotNull(banner)
        assertEquals("Saved profile.", banner!!.text)
        assertTrue(banner.dismissible)
    }

    @Test
    fun serviceErrorWithBannerMessagePresent_isNotDismissible() {
        val banner = resolveFeedbackBanner(
            progress = ActivationProgress.Idle,
            bannerMessage = "Saved profile.",
            serviceError = "Mock location permission revoked",
            formatSecondsLeft = { message, seconds -> "$message $seconds s left" }
        )
        assertNotNull(banner)
        assertEquals("Mock location permission revoked", banner!!.text)
        assertFalse(banner.dismissible)
    }

    @Test
    fun inProgressWithBannerMessagePresent_isNotDismissible() {
        val banner = resolveFeedbackBanner(
            progress = ActivationProgress.InProgress("uk", "Connecting..."),
            bannerMessage = "Saved profile.",
            serviceError = null,
            formatSecondsLeft = { message, seconds -> "$message $seconds s left" }
        )
        assertNotNull(banner)
        assertEquals("Connecting...", banner!!.text)
        assertFalse(banner.dismissible)
    }

    @Test
    fun idleWithNoMessages_returnsNull() {
        val banner = resolveFeedbackBanner(
            progress = ActivationProgress.Idle,
            bannerMessage = null,
            serviceError = null,
            formatSecondsLeft = { message, seconds -> "$message $seconds s left" }
        )
        assertNull(banner)
    }

    @Test
    fun vpnWait_showsSecondsLeft() {
        val banner = resolveFeedbackBanner(
            progress = ActivationProgress.InProgress("uk", "Connecting WG Tunnel (London)...", secondsLeft = 12),
            bannerMessage = null,
            serviceError = null,
            formatSecondsLeft = { message, seconds -> "$message $seconds s left" }
        )
        assertEquals("Connecting WG Tunnel (London)... 12 s left", banner!!.text)
    }

    @Test
    fun aProfileOn_isSaidOnceByTheBarAtTheTop_notAgainInABanner() {
        val on = ActivationProgress.Active("preset-ny", "New York is on • WG Tunnel")
        val format = { message: String, seconds: Int -> "$message $seconds s left" }
        assertNull(resolveFeedbackBanner(on, null, null, format, activeBarProfileId = "preset-ny"))
        // Without the bar (the VPN dropped since), the banner still says it.
        assertEquals("New York is on • WG Tunnel", resolveFeedbackBanner(on, null, null, format, activeBarProfileId = null)!!.text)
    }
}
