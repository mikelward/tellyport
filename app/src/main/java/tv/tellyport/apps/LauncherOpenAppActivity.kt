package tv.tellyport.apps

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.mikelward.androidlog.safe
import tv.tellyport.data.PackageNames
import tv.tellyport.log.TellyportLog

/**
 * Where a launcher the user has allowed (Android only lets an app holding `OPEN_APPS` start
 * this) sends a tap on an app with a profile: Tellyport switches to that app's profile, then
 * opens it, as its own Open buttons do. An app no profile has any more just opens.
 */
class LauncherOpenAppActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val packageName = intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)?.trim()
        if (packageName == null || !PackageNames.isValid(packageName)) {
            TellyportLog.warning("launcher: Asked to open something that isn't an app")
            finish()
            return
        }
        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)?.trim()?.ifEmpty { null }
        val linkUri = intent.getStringExtra(EXTRA_LINK_URI)?.trim()?.ifEmpty { null }
        TellyportLog.event("launcher: Asked to open %s", safe(packageName))
        OpenAppActivity.handOff(this, OpenAppRequest(profileId = profileId, packageName = packageName, linkUri = linkUri))
    }

    companion object {
        const val ACTION_OPEN_APP_IN_REGION = "tv.tellyport.action.OPEN_APP_IN_REGION"
        const val EXTRA_PROFILE_ID = OpenAppActivity.EXTRA_PROFILE_ID
        const val EXTRA_LINK_URI = "tv.tellyport.extra.LINK_URI"
    }
}
