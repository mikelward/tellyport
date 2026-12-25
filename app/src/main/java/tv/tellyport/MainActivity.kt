package tv.tellyport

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
            handleTileIntent(intent)
        }

        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)

        setContent {
            TellyportApp(
                viewModel = viewModel,
                onRequestLocationPermission = ::requestLocationPermissions,
                onRequestNotificationPermission = ::requestNotificationPermission,
                onRequestVpnPermission = ::requestVpnPermission
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTileIntent(intent)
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

    private fun handleTileIntent(intent: Intent?) {
        when (intent?.action) {
            TellyportTileService.ACTION_OPEN_FROM_TILE,
            TileService.ACTION_QS_TILE_PREFERENCES -> viewModel.navigateToDashboard()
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
}
