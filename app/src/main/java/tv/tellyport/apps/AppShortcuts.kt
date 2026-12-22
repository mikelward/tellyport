package tv.tellyport.apps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.drawable.toBitmap
import com.mikelward.androidlog.safe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import tv.tellyport.R
import tv.tellyport.data.ProfileRepository
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.log.TellyportLog

/** One app a shortcut opens, in its profile's region. */
data class ShortcutTarget(val profileId: String, val profileName: String, val packageName: String) {
    val id: String get() = "open:$profileId:$packageName"
}

/** The installed apps to offer as shortcuts, in profile order, at most [max]. */
fun shortcutTargets(
    profiles: List<RegionalProfile>,
    max: Int,
    isInstalled: (String) -> Boolean = { true }
): List<ShortcutTarget> =
    profiles.asSequence()
        .filter { it.vpnBackend != VpnBackend.UNCONFIGURED }
        .flatMap { profile ->
            profile.mappedPackages.asSequence().map { ShortcutTarget(profile.id, profile.name, it) }
        }
        .distinctBy { it.packageName }
        // Before the limit: a mapped app that isn't installed mustn't take a working one's place.
        .filter { isInstalled(it.packageName) }
        .take(max.coerceAtLeast(0))
        .toList()

/**
 * Keeps a shortcut for each mapped app on Tellyport's icon (long-press it, or drag one to the
 * home screen), on phones and tablets: TV home screens don't show app shortcuts.
 */
object AppShortcuts {
    suspend fun keepPublished(
        context: Context,
        repository: ProfileRepository,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return
        combine(
            repository.store.map { it.profiles }.distinctUntilChanged(),
            packageChanges(context)
        ) { profiles, _ -> profiles }
            .collectLatest { profiles -> withContext(ioDispatcher) { publish(context, profiles) } }
    }

    /** Ticks at once, then whenever an app is installed, updated or removed. */
    private fun packageChanges(context: Context): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        try {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (ex: Exception) {
            // Shortcuts then follow profile changes only.
            TellyportLog.failure(ex, "shortcut: Couldn't watch for apps being installed")
        }
        trySend(Unit)
        awaitClose {
            try {
                context.unregisterReceiver(receiver)
            } catch (ex: IllegalArgumentException) {
                TellyportLog.failure(ex, "shortcut: Install watcher was already unregistered")
            }
        }
    }.conflate()

    private fun publish(context: Context, profiles: List<RegionalProfile>) {
        try {
            val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
            val shortcuts = shortcutTargets(profiles, max) { isInstalled(context, it) }.mapIndexedNotNull { rank, target ->
                shortcutFor(context, target, rank)
            }
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
            TellyportLog.event("shortcut: Published %s app shortcuts", shortcuts.size)
        } catch (ex: Exception) {
            // The rate limit, or a launcher that refuses: the in-app buttons still work.
            TellyportLog.failure(ex, "shortcut: Couldn't publish app shortcuts")
        }
    }

    private fun isInstalled(context: Context, packageName: String): Boolean = try {
        context.packageManager.getApplicationInfo(packageName, 0)
        true
    } catch (ex: PackageManager.NameNotFoundException) {
        // Mapped but not installed (yet): no shortcut until it is.
        TellyportLog.event("shortcut: %s isn't installed", safe(packageName))
        false
    }

    private fun shortcutFor(context: Context, target: ShortcutTarget, rank: Int): ShortcutInfoCompat? {
        val pm = context.packageManager
        val info = try {
            pm.getApplicationInfo(target.packageName, 0)
        } catch (ex: PackageManager.NameNotFoundException) {
            // Uninstalled since it was checked a moment ago.
            TellyportLog.event("shortcut: %s was uninstalled", safe(target.packageName))
            return null
        }
        val appName = info.loadLabel(pm).toString().ifBlank { target.packageName }
        val iconSize = context.resources.getDimensionPixelSize(android.R.dimen.app_icon_size)
        val icon = IconCompat.createWithBitmap(pm.getApplicationIcon(info).toBitmap(iconSize, iconSize))
        val intent = Intent(context, OpenAppActivity::class.java)
            .setAction(OpenAppActivity.ACTION_OPEN_APP)
            .putExtra(OpenAppActivity.EXTRA_PROFILE_ID, target.profileId)
            .putExtra(OpenAppActivity.EXTRA_PACKAGE, target.packageName)
        return ShortcutInfoCompat.Builder(context, target.id)
            .setShortLabel(appName)
            .setLongLabel(context.getString(R.string.app_in_profile, appName, target.profileName))
            .setIcon(icon)
            .setIntent(intent)
            .setRank(rank)
            .build()
    }
}
