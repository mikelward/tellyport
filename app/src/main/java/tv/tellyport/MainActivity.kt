package tv.tellyport

import com.mikelward.androidlog.safe
import tv.tellyport.data.PackageNames
import tv.tellyport.log.TellyportLog
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import rikka.shizuku.Shizuku
import tv.tellyport.tile.TellyportTileService
import tv.tellyport.ui.TellyportApp
import tv.tellyport.ui.TellyportViewModel
import tv.tellyport.vpn.TellyportTailscaleVpnService

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: TellyportViewModel

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshDiagnostics()
    }

    private val vpnConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.onVpnPermissionResult(result.resultCode == Activity.RESULT_OK)
    }

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        viewModel.refreshDiagnostics()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as TellyportApplication
        viewModel = ViewModelProvider(
            this,
            TellyportViewModel.Factory(app)
        )[TellyportViewModel::class.java]

        if (savedInstanceState == null) {
            handleIntent(intent)
        }

        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)

        setContent {
            TellyportApp(
                viewModel = viewModel,
                onRequestLocationPermission = ::requestLocationPermissions,
                onRequestNotificationPermission = ::requestNotificationPermission,
                onRequestVpnPermission = ::requestVpnPermission,
                onLeave = ::finish
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.onAppResumed()
    }

    override fun onPause() {
        viewModel.onAppPaused()
        super.onPause()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent?) {
        when (intent?.action) {
            TellyportTileService.ACTION_OPEN_FROM_TILE,
            TileService.ACTION_QS_TILE_PREFERENCES -> viewModel.navigateToDashboard()
            ACTION_APP_SETTINGS -> {
                val packageName = intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)?.trim()?.takeIf(PackageNames::isValid)
                TellyportLog.event("launcher: Asked for the Apps page at %s", safe(packageName ?: "no app"))
                viewModel.openAppSettings(packageName)
            }
        }
    }

    private fun requestLocationPermissions() {
        val permissions = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    private fun requestVpnPermission() {
        val consentIntent = TellyportTailscaleVpnService.prepareVpnConsentIntent(this)
        if (consentIntent == null) {
            viewModel.onVpnPermissionResult(true)
            return
        }
        try {
            vpnConsentLauncher.launch(consentIntent)
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "main: Failed to launch Android VPN consent dialog")
            viewModel.onVpnPermissionResult(false)
        }
    }

    companion object {
        /** Opens the Apps page, at the app in [Intent.EXTRA_PACKAGE_NAME]. Launchers use it. */
        const val ACTION_APP_SETTINGS = "tv.tellyport.action.APP_SETTINGS"
    }
}
