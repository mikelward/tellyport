package tv.tellyport.apps

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.mikelward.androidlog.safe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tv.tellyport.MainActivity
import tv.tellyport.TellyportApplication
import tv.tellyport.data.PackageNames
import tv.tellyport.log.TellyportLog
import tv.tellyport.ui.Opening
import tv.tellyport.ui.SwitchPanel
import tv.tellyport.ui.TellyportViewModel
import tv.tellyport.ui.theme.TellyportTheme

/**
 * Where a launcher the user has allowed (Android only lets an app holding `OPEN_APPS` start
 * this) sends a tap on an app with a profile: Tellyport switches to that app's profile, then
 * opens it, as its own Open buttons do. An app no profile has any more just opens.
 *
 * It's see-through, with only a [SwitchPanel] over the launcher. It has to be on screen until the
 * app opens: from the background, Android can refuse to set the location or to open an app.
 */
class LauncherOpenAppActivity : ComponentActivity() {
    private lateinit var viewModel: TellyportViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel = ViewModelProvider(
            this,
            TellyportViewModel.Factory(application as TellyportApplication, onlyOpensApps = true)
        )[TellyportViewModel::class.java]
        // Made again after Android ended it part way: what it was opening is long out of date.
        if (savedInstanceState != null && lastNonConfigurationInstance == null) {
            TellyportLog.event("launcher: Not opening an app again after a restart")
            finish()
            return
        }
        if (savedInstanceState == null && !ask(intent)) return
        onBackPressedDispatcher.addCallback(this) { leave() }
        // Even once the app has covered this, so a later switch doesn't come back to a finished one.
        lifecycleScope.launch {
            viewModel.opening.first { it == Opening.Over }
            finish()
        }
        setContent {
            val opening by viewModel.opening.collectAsStateWithLifecycle()
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            TellyportTheme {
                SwitchPanel(
                    opening = opening,
                    progress = state.activationProgress,
                    onCancel = ::leave,
                    onOpenTellyport = {
                        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        finish()
                    },
                    onClose = ::finish,
                    onOpenAnyway = viewModel::openAnyway
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        ask(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.onAppResumed()
    }

    override fun onPause() {
        viewModel.onAppPaused()
        super.onPause()
    }

    /** Stops the switch, if it isn't over, and goes back to the launcher. */
    private fun leave() {
        if (viewModel.opening.value == Opening.Working) {
            viewModel.cancelOpening((application as TellyportApplication).applicationScope)
        }
        finish()
    }

    /** Passes on what [intent] asks to open. False if it's not an app, and this is closing. */
    private fun ask(intent: Intent): Boolean {
        if (intent.action == ACTION_SHOW_OPEN_ANYWAY) {
            viewModel.showOpenAnyway()
            return true
        }
        val packageName = intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)?.trim()
        if (packageName == null || !PackageNames.isValid(packageName)) {
            TellyportLog.warning("launcher: Asked to open something that isn't an app")
            finish()
            return false
        }
        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)?.trim()?.ifEmpty { null }
        val linkUri = intent.getStringExtra(EXTRA_LINK_URI)?.trim()?.ifEmpty { null }
        TellyportLog.event("launcher: Asked to open %s", safe(packageName))
        OpenAppRequests.post(
            OpenAppRequest(profileId = profileId, packageName = packageName, linkUri = linkUri, fromLauncher = true)
        )
        return true
    }

    companion object {
        const val ACTION_OPEN_APP_IN_REGION = "tv.tellyport.action.OPEN_APP_IN_REGION"
        /** Auto-switch didn't open an app because its servers are flagged: says so, with Open anyway. */
        const val ACTION_SHOW_OPEN_ANYWAY = "tv.tellyport.action.SHOW_OPEN_ANYWAY"
        const val EXTRA_PROFILE_ID = OpenAppActivity.EXTRA_PROFILE_ID
        const val EXTRA_LINK_URI = "tv.tellyport.extra.LINK_URI"
    }
}
