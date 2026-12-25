package tv.tellyport.vpn

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.wireguard.crypto.KeyPair
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WireGuardLeaveOutTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun config(extra: String = "") = """
        [Interface]
        PrivateKey = ${KeyPair().privateKey.toBase64()}
        Address = 10.64.0.2/32
        $extra

        [Peer]
        PublicKey = ${KeyPair().publicKey.toBase64()}
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = 198.51.100.1:51820
    """.trimIndent()

    private fun leftOut(packages: List<String>, config: String): Set<String> =
        parseWireGuardConfig(leavingOut(packages, config))!!.`interface`.excludedApplications

    private fun install(name: String) = shadowOf(context.packageManager).installPackage(
        PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().apply { packageName = name }
        }
    )

    @Test
    fun onlyAnInstalledTellypad_isLeftOut() {
        assertEquals(emptyList<String>(), installedTellypad(context))
        install("tv.tellypad.debug")
        assertEquals(setOf("tv.tellypad.debug"), leftOut(installedTellypad(context), config()))
        install("tv.tellypad")
        assertEquals(setOf("tv.tellypad", "tv.tellypad.debug"), leftOut(installedTellypad(context), config()))
    }

    @Test
    fun theConfigsOwnChoices_areKept() {
        assertEquals(setOf("com.example.a", "tv.tellypad"), leftOut(listOf("tv.tellypad"), config("ExcludedApplications = com.example.a")))
        val inside = config("IncludedApplications = com.example.b")
        assertEquals(inside, leavingOut(listOf("tv.tellypad"), inside))
        assertEquals(config().lines().size, leavingOut(emptyList(), config()).lines().size)
    }
}
