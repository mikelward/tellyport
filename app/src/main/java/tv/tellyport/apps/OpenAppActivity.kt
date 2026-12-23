package tv.tellyport.apps

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import tv.tellyport.MainActivity
import tv.tellyport.log.TellyportLog

/**
 * Where a home-screen shortcut lands: it passes the request to the main screen, which switches
 * to the profile in view and then opens the app. Not exported, so other apps can't ask.
 */
class OpenAppActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)
        val packageName = intent.getStringExtra(EXTRA_PACKAGE)
        if (profileId.isNullOrBlank() || packageName.isNullOrBlank()) {
            TellyportLog.warning("shortcut: Opened without a profile or app")
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
            finish()
            return
        }
        handOff(this, OpenAppRequest(profileId, packageName))
    }

    companion object {
        /** Passes [request] to the main screen, brings it up, and closes [activity]. */
        fun handOff(activity: Activity, request: OpenAppRequest) {
            OpenAppRequests.post(request)
            activity.startActivity(
                Intent(activity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
            activity.finish()
        }

        const val ACTION_OPEN_APP = "tv.tellyport.action.OPEN_APP"
        const val EXTRA_PROFILE_ID = "tv.tellyport.extra.PROFILE_ID"
        const val EXTRA_PACKAGE = "tv.tellyport.extra.PACKAGE"
    }
}
