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
 * user about) which apps have a profile, each app's region name and country, which profiles exist,
 * and which region is active now, so the launcher can show region labels, open mapped apps through
 * [LauncherOpenAppActivity], and assign or clear an app's profile. The launcher can also say when
 * its Home is showing, which [HomeWait] uses to turn a profile off.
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
            val cursor = MatrixCursor(arrayOf(COLUMN_REGION_CODE, COLUMN_REGION_NAME, COLUMN_PROFILE_ID, COLUMN_PROFILE_ICON))
            if (app == null || !app.isProfileRepositoryReady) {
                TellyportLog.event("launcher: Asked for active region before profiles were loaded")
            } else {
                // Binder thread, not the main thread: waiting on the store here holds up only the caller.
                val (profiles, activeId) = runBlocking {
                    app.profileRepository.getProfilesSnapshot() to app.currentActiveProfileId()
                }
                activeRegion(profiles, activeId)?.let {
                    cursor.addRow(arrayOf(it.regionCode, it.regionName, it.profileId, it.profileIcon))
                }
            }
            context?.let { cursor.setNotificationUri(it.contentResolver, activeUri(it)) }
            return cursor
        }
        if (uri.lastPathSegment == PATH_PROFILES) {
            val cursor = MatrixCursor(arrayOf(COLUMN_REGION_CODE, COLUMN_REGION_NAME, COLUMN_PROFILE_ID, COLUMN_PROFILE_ICON))
            if (app == null || !app.isProfileRepositoryReady) {
                TellyportLog.event("launcher: Asked for profiles before they were loaded")
            } else {
                val profiles = runBlocking { app.profileRepository.getProfilesSnapshot() }
                allProfiles(profiles).forEach {
                    cursor.addRow(arrayOf(it.regionCode, it.regionName, it.profileId, it.profileIcon))
                }
            }
            context?.let { cursor.setNotificationUri(it.contentResolver, profilesUri(it)) }
            return cursor
        }

        val cursor = MatrixCursor(arrayOf(COLUMN_PACKAGE, COLUMN_REGION_CODE, COLUMN_REGION_NAME, COLUMN_PROFILE_ID, COLUMN_PROFILE_ICON))
        // A query can come in while the app is still starting; the launcher hears when the list
        // is ready from keepLaunchersUpdated's first change notice.
        if (app == null || !app.isProfileRepositoryReady) {
            TellyportLog.event("launcher: Asked for apps before they were loaded")
        } else {
            val profiles = runBlocking { app.profileRepository.getProfilesSnapshot() }
            mappedApps(profiles).forEach {
                cursor.addRow(arrayOf(it.packageName, it.regionCode, it.regionName, it.profileId, it.profileIcon))
            }
        }
        context?.let { cursor.setNotificationUri(it.contentResolver, appsUri(it)) }
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Use update on /apps")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Use update on /apps with null profile_id")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        val app = context?.applicationContext as? TellyportApplication ?: return 0
        if (uri.lastPathSegment == PATH_HOME) return updateHome(app, values)
        if (uri.lastPathSegment != PATH_APPS) return 0
        if (!app.isProfileRepositoryReady) {
            TellyportLog.event("launcher: Asked to update app profile before profiles were loaded")
            return 0
        }
        val packageName = values?.getAsString(COLUMN_PACKAGE)?.trim()?.ifEmpty { null } ?: return 0
        val profileId = values.getAsString(COLUMN_PROFILE_ID)?.trim()?.ifEmpty { null }
        val updated = runBlocking { app.profileRepository.assignPackageToProfile(packageName, profileId) }
        if (updated) {
            context?.let { it.contentResolver.notifyChange(appsUri(it), null) }
            return 1
        }
        return 0
    }

    /** Home showing ([COLUMN_SHOWING]), or gone, for [COLUMN_PACKAGE] if the launcher opened an app. */
    private fun updateHome(app: TellyportApplication, values: ContentValues?): Int {
        val showing = values?.getAsBoolean(COLUMN_SHOWING) ?: return 0
        if (!app.isHomeWaitReady) {
            TellyportLog.event("launcher: Said whether Home is showing before Tellyport was ready")
            return 0
        }
        if (showing) {
            app.homeWait.onHome()
        } else {
            val packageName = values.getAsString(COLUMN_PACKAGE)?.trim()?.ifEmpty { null }
            runBlocking { app.homeWait.onLeft(packageName) }
        }
        return 1
    }

    data class MappedApp(
        val packageName: String,
        val regionCode: String,
        val regionName: String,
        val profileId: String = "",
        val profileIcon: String? = null,
    )

    data class ActiveRegion(
        val regionCode: String,
        val regionName: String,
        val profileId: String = "",
        val profileIcon: String? = null,
    )

    companion object {
        const val COLUMN_PACKAGE = "package_name"
        const val COLUMN_REGION_CODE = "region_code"
        const val COLUMN_REGION_NAME = "region_name"
        const val COLUMN_PROFILE_ID = "profile_id"
        const val COLUMN_PROFILE_ICON = "profile_icon"
        const val COLUMN_SHOWING = "showing"
        private const val PATH_HOME = "home"
        private const val PATH_APPS = "apps"
        private const val PATH_ACTIVE = "active"
        private const val PATH_PROFILES = "profiles"

        fun appsUri(context: Context): Uri = Uri.parse("content://${context.packageName}.apps/$PATH_APPS")

        fun activeUri(context: Context): Uri = Uri.parse("content://${context.packageName}.apps/$PATH_ACTIVE")

        fun profilesUri(context: Context): Uri = Uri.parse("content://${context.packageName}.apps/$PATH_PROFILES")

        fun homeUri(context: Context): Uri = Uri.parse("content://${context.packageName}.apps/$PATH_HOME")

        /** Every app some profile opens, once each. */
        fun mappedPackages(profiles: List<RegionalProfile>): List<String> =
            mappedApps(profiles).map { it.packageName }.distinct()

        /** Every (app, profile) mapping, with each profile's country code, display name, ID, and icon. */
        fun mappedApps(profiles: List<RegionalProfile>): List<MappedApp> = profiles
            .flatMap { profile ->
                val code = isoRegionCode(profile.regionCode)
                val name = profile.name.trim()
                val icon = profile.displayIcon()
                profile.mappedPackages
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { pkg -> MappedApp(pkg, code, name, profile.id, icon) }
            }
            .distinctBy { it.packageName to it.profileId }

        /** Every configured profile's country code, display name, ID, and icon. */
        fun allProfiles(profiles: List<RegionalProfile>): List<ActiveRegion> = profiles
            .mapNotNull { profile ->
                val id = profile.id.trim().ifEmpty { return@mapNotNull null }
                val code = isoRegionCode(profile.regionCode).ifEmpty { return@mapNotNull null }
                val name = profile.name.trim().ifEmpty { return@mapNotNull null }
                ActiveRegion(code, name, id, profile.displayIcon())
            }
            .distinctBy { it.profileId }

        /** The active profile's country code, display name, ID, and icon, or null when no profile is active. */
        fun activeRegion(profiles: List<RegionalProfile>, activeProfileId: String?): ActiveRegion? {
            val id = activeProfileId?.takeIf { it.isNotBlank() } ?: return null
            val profile = profiles.firstOrNull { it.id == id } ?: return null
            return ActiveRegion(isoRegionCode(profile.regionCode), profile.name.trim(), profile.id, profile.displayIcon())
        }

        private fun isoRegionCode(raw: String): String = when (val code = raw.trim().uppercase(java.util.Locale.US)) {
            "UK" -> "GB"
            else -> code
        }

        /** Tells launchers watching the provider whenever mapped apps, profiles, or the active region change. */
        suspend fun keepLaunchersUpdated(
            context: Context,
            profiles: Flow<List<RegionalProfile>>,
            activeProfileId: Flow<String?>,
        ) = coroutineScope {
            val apps = appsUri(context)
            val active = activeUri(context)
            val all = profilesUri(context)
            launch { notifyWhenAppsChange(profiles) { context.contentResolver.notifyChange(apps, null) } }
            launch { notifyWhenProfilesChange(profiles) { context.contentResolver.notifyChange(all, null) } }
            launch { notifyWhenActiveChanges(profiles, activeProfileId) { context.contentResolver.notifyChange(active, null) } }
        }

        internal suspend fun notifyWhenAppsChange(profiles: Flow<List<RegionalProfile>>, notify: () -> Unit) {
            profiles.map { mappedApps(it).toSet() }.distinctUntilChanged().collect { notify() }
        }

        internal suspend fun notifyWhenProfilesChange(profiles: Flow<List<RegionalProfile>>, notify: () -> Unit) {
            profiles.map { allProfiles(it) }.distinctUntilChanged().collect { notify() }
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
