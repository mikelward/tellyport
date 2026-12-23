package tv.tellyport.apps

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import tv.tellyport.TellyportApplication
import tv.tellyport.data.RegionalProfile
import tv.tellyport.log.TellyportLog

/**
 * Tells a launcher the user has allowed (it holds `OPEN_APPS`, a permission Android asks the
 * user about) which apps have a profile, so it can open those through
 * [LauncherOpenAppActivity] and every other app as usual. Read-only: one row per app, in
 * [COLUMN_PACKAGE], and nothing else about the profiles.
 */
class MappedAppsProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cursor = MatrixCursor(arrayOf(COLUMN_PACKAGE))
        val app = context?.applicationContext as? TellyportApplication
        // A query can come in while the app is still starting; the launcher hears when the list
        // is ready from keepLaunchersUpdated's first change notice.
        if (app == null || !app.isProfileRepositoryReady) {
            TellyportLog.event("launcher: Asked for apps before they were loaded")
        } else {
            // Binder thread, not the main thread: waiting on the store here holds up only the caller.
            val profiles = runBlocking { app.profileRepository.getProfilesSnapshot() }
            mappedPackages(profiles).forEach { cursor.addRow(arrayOf(it)) }
        }
        context?.let { cursor.setNotificationUri(it.contentResolver, appsUri(it)) }
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read-only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only")

    companion object {
        const val COLUMN_PACKAGE = "package_name"

        fun appsUri(context: Context): Uri = Uri.parse("content://${context.packageName}.apps/apps")

        /** Every app some profile opens, once each. */
        fun mappedPackages(profiles: List<RegionalProfile>): List<String> =
            profiles.flatMap { it.mappedPackages }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        /** Tells launchers watching the list whenever the set of apps with a profile changes. */
        suspend fun keepLaunchersUpdated(context: Context, profiles: Flow<List<RegionalProfile>>) {
            val uri = appsUri(context)
            notifyWhenAppsChange(profiles) { context.contentResolver.notifyChange(uri, null) }
        }

        internal suspend fun notifyWhenAppsChange(profiles: Flow<List<RegionalProfile>>, notify: () -> Unit) {
            profiles.map { mappedPackages(it).toSet() }.distinctUntilChanged().collect { notify() }
        }
    }
}
