package tv.tellyport.accessibility

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccessibilitySupportDisabledTest {

    @Test
    fun accessibilityService_isNotDeclaredInManifest() {
        assertFalse(AccessibilityServiceState.isSupported)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val services = context.packageManager.queryIntentServices(
            Intent("android.accessibilityservice.AccessibilityService")
                .setPackage(context.packageName),
            PackageManager.MATCH_DISABLED_COMPONENTS
        )
        assertTrue(
            "Expected no AccessibilityService in manifest for Play compliance, found: $services",
            services.isEmpty()
        )
    }

    @Test
    fun isEnabledInSettings_returnsFalseWhileDisabledEvenIfSettingContainsService() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "${context.packageName}/${AppLaunchAccessibilityService::class.java.name}"
        )
        assertFalse(AccessibilityServiceState.isEnabledInSettings(context))
    }
}
