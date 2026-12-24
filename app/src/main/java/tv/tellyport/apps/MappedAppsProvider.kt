package tv.tellyport.apps

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import tv.tellyport.TellyportApplication
import tv.tellyport.data.RegionalProfile
import tv.tellyport.log.TellyportLog

/**
 * Tells a launcher the user has allowed (it holds `OPEN_APPS`, a permission Android asks the
 * user about) which apps have a profile, each app's region name and country, and which region is
 * active now, so the launcher can show region labels and open mapped apps through
 * [LauncherOpenAppActivity]. Read-only.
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
        val app = context?.applicationContext as? TellyportApplication
        if (uri.lastPathSegment == PATH_ACTIVE) {
            val cursor = MatrixCursor(arrayOf(COLUMN_REGION_CODE, COLUMN_REGION_NAME, COLUMN_PROFILE_ID))
            if (app == null || !app.isProfileRepositoryReady) {
                TellyportLog.event("launcher: Asked for active region before profiles were loaded")
            } else {
                // Binder thread, not the main thread: waiting on the store here holds up only the caller.
                val (profiles, activeId) = runBlocking {
                    app.profileRepository.getProfilesSnapshot() to app.currentActiveProfileId()
                }
                activeRegion(profiles, activeId)?.let { cursor.addRow(arrayOf(it.regionCode, it.regionName, it.profileId)) }
            }
            context?.let { cursor.setNotificationUri(it.contentResolver, activeUri(it)) }
            return cursor
        }

        val cursor = MatrixCursor(arrayOf(COLUMN_PACKAGE, COLUMN_REGION_CODE, COLUMN_REGION_NAME, COLUMN_PROFILE_ID))
        // A query can come in while the app is still starting; the launcher hears when the list
        // is ready from keepLaunchersUpdated's first change notice.
        if (app == null || !app.isProfileRepositoryReady) {
            TellyportLog.event("launcher: Asked for apps before they were loaded")
        } else {
            val profiles = runBlocking { app.profileRepository.getProfilesSnapshot() }
            mappedApps(profiles).forEach { cursor.addRow(arrayOf(it.packageName, it.regionCode, it.regionName, it.profileId)) }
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

    data class MappedApp(
        val packageName: String,
        val regionCode: String,
        val regionName: String,
        val profileId: String = "",
    )

    data class ActiveRegion(val regionCode: String, val regionName: String, val profileId: String = "")

    companion object {
        const val COLUMN_PACKAGE = "package_name"
        const val COLUMN_REGION_CODE = "region_code"
        const val COLUMN_REGION_NAME = "region_name"
        const val COLUMN_PROFILE_ID = "profile_id"
        private const val PATH_ACTIVE = "active"

        fun appsUri(context: Context): Uri = Uri.parse("content://${context.packageName}.apps/apps")

        fun activeUri(context: Context): Uri = Uri.parse("content://${context.packageName}.apps/$PATH_ACTIVE")

        /** Every app some profile opens, once each. */
        fun mappedPackages(profiles: List<RegionalProfile>): List<String> =
            mappedApps(profiles).map { it.packageName }.distinct()

        /** Every (app, profile) mapping, with each profile's country code, display name, and ID. */
        fun mappedApps(profiles: List<RegionalProfile>): List<MappedApp> = profiles
            .flatMap { profile ->
                val code = isoRegionCode(profile.regionCode)
                val name = profile.name.trim()
                profile.mappedPackages
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { pkg -> MappedApp(pkg, code, name, profile.id) }
            }
            .distinctBy { it.packageName to it.profileId }

        /** The active profile's country code, display name, and ID, or null when no profile is active. */
        fun activeRegion(profiles: List<RegionalProfile>, activeProfileId: String?): ActiveRegion? {
            val id = activeProfileId?.takeIf { it.isNotBlank() } ?: return null
            val profile = profiles.firstOrNull { it.id == id } ?: return null
            return ActiveRegion(isoRegionCode(profile.regionCode), profile.name.trim(), profile.id)
        }

        private fun isoRegionCode(raw: String): String = when (val code = raw.trim().uppercase(java.util.Locale.US)) {
            "UK" -> "GB"
            else -> code
        }

        /** Tells launchers watching the provider whenever mapped apps or the active region change. */
        suspend fun keepLaunchersUpdated(
            context: Context,
            profiles: Flow<List<RegionalProfile>>,
            activeProfileId: Flow<String?>,
        ) = coroutineScope {
            val apps = appsUri(context)
            val active = activeUri(context)
            launch { notifyWhenAppsChange(profiles) { context.contentResolver.notifyChange(apps, null) } }
            launch { notifyWhenActiveChanges(profiles, activeProfileId) { context.contentResolver.notifyChange(active, null) } }
        }

        internal suspend fun notifyWhenAppsChange(profiles: Flow<List<RegionalProfile>>, notify: () -> Unit) {
            profiles.map { mappedApps(it).toSet() }.distinctUntilChanged().collect { notify() }
        }

        internal suspend fun notifyWhenActiveChanges(
            profiles: Flow<List<RegionalProfile>>,
            activeProfileId: Flow<String?>,
            notify: () -> Unit,
        ) {
            combine(profiles, activeProfileId) { list, id -> activeRegion(list, id) }
                .distinctUntilChanged()
                .collect { notify() }
        }
    }
}
