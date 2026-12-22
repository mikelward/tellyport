package tv.tellyport.ui

import tv.tellyport.apps.AppIdentity
import tv.tellyport.apps.computeDisambiguators
import tv.tellyport.apps.indistinguishablePackages
import tv.tellyport.data.ProfilePresets

/**
 * What to call each app, so two with the same name can be told apart: "Paramount+ (UK)" when the
 * package names a country, or the package name when nothing else differs.
 */
class AppNames(installedApps: List<InstalledTvApp>, otherPackages: Collection<String> = emptyList()) {
    private val labels: Map<String, String> = buildMap {
        otherPackages.forEach { pkg -> put(pkg, ProfilePresets.friendlyAppName(pkg) ?: pkg) }
        installedApps.forEach { app -> put(app.packageName, app.label.trim().ifEmpty { app.packageName }) }
        // A preset's name over the app's own label: "YouTube TV", not "Unplugged".
        ProfilePresets.streamingAppPresets.forEach { put(it.packageName, it.label) }
    }
    private val identities = labels.map { (pkg, label) -> AppIdentity(label, pkg) }
    private val tags = computeDisambiguators(identities)
    private val packageOnly = indistinguishablePackages(identities, tags)

    fun label(packageName: String): String =
        labels[packageName] ?: ProfilePresets.friendlyAppName(packageName) ?: packageName

    /** What tells this app apart from a same-named one, such as a country code, if anything. */
    fun tag(packageName: String): String? = tags[packageName]

    fun name(packageName: String): String {
        val label = label(packageName)
        return when {
            packageName in packageOnly && label != packageName -> "$label ($packageName)"
            tags[packageName] != null -> "$label (${tags[packageName]})"
            else -> label
        }
    }
}
