package tv.tellyport.ui

import tv.tellyport.apps.AppIdentity
import tv.tellyport.apps.computeDisambiguators
import tv.tellyport.apps.indistinguishablePackages

import androidx.annotation.StringRes
import tv.tellyport.R
import tv.tellyport.data.FuzzyTextMatcher
import tv.tellyport.data.ProfilePresets
import tv.tellyport.data.ProfileRepository
import tv.tellyport.data.RegionalProfile

/**
 * Filter chips available in the App Routing Configurator.
 */
enum class AppFilterMode(@StringRes val label: Int) {
    ALL(R.string.filter_all),
    MAPPED(R.string.filter_mapped),
    UNMAPPED(R.string.filter_unmapped)
}

/**
 * Unified row model for an app shown in the App Routing Configurator, combining installed
 * device apps and any mapped packages that are not yet installed.
 */
data class ConfigurableAppEntry(
    val label: String,
    val packageName: String,
    val isInstalled: Boolean,
    val assignedProfile: RegionalProfile?,
    /** Tells this app from another with the same name: a country code such as "UK". */
    val tag: String? = null,
    /** True when only the package name tells this app from another with the same name. */
    val showPackage: Boolean = false
) {
    /** The name with its [tag], such as "Paramount+ (UK)". */
    val displayName: String get() = tag?.let { "$label ($it)" } ?: label
}

/**
 * Pure-Kotlin fuzzy matcher and list builder for the App Routing Configurator.
 *
 * Delegates core fuzzy field matching to [FuzzyTextMatcher] and ranks multi-token matches
 * across app display names, package names, and assigned profile metadata.
 */
object AppFuzzyMatcher {

    fun buildConfigurableAppList(
        installedApps: List<InstalledTvApp>,
        profiles: List<RegionalProfile>
    ): List<ConfigurableAppEntry> {
        val byPackage = linkedMapOf<String, ConfigurableAppEntry>()

        for (app in installedApps) {
            val pkg = app.packageName.trim()
            if (pkg.isEmpty() || pkg in byPackage) continue
            val assigned = ProfileRepository.findProfileForPackage(profiles, pkg)
            byPackage[pkg] = ConfigurableAppEntry(
                label = ProfilePresets.presetAppName(pkg) ?: app.label.trim().ifEmpty { pkg },
                packageName = pkg,
                isInstalled = true,
                assignedProfile = assigned
            )
        }

        // Include any mapped packages that are not currently installed on the device so users
        // can inspect, reassign, or unmap them too.
        for (profile in profiles) {
            for (rawPkg in profile.mappedPackages) {
                val pkg = rawPkg.trim()
                if (pkg.isEmpty() || pkg in byPackage) continue
                byPackage[pkg] = ConfigurableAppEntry(
                    label = ProfilePresets.friendlyAppName(pkg) ?: pkg,
                    packageName = pkg,
                    isInstalled = false,
                    assignedProfile = profile
                )
            }
        }

        // Installed apps first: the ones that aren't are only there to be reassigned or unmapped.
        return withDisambiguators(byPackage.values.toList())
            .sortedWith(
                compareBy<ConfigurableAppEntry>(
                    { !it.isInstalled },
                    { it.label.lowercase() },
                    { it.tag.orEmpty() },
                    { it.packageName.lowercase() }
                )
            )
    }

    /** Tells apps with the same name apart, by country or else by package name, among [entries]. */
    private fun withDisambiguators(entries: List<ConfigurableAppEntry>): List<ConfigurableAppEntry> {
        val identities = entries.map { AppIdentity(it.label, it.packageName) }
        val tags = computeDisambiguators(identities)
        val packageOnly = indistinguishablePackages(identities, tags)
        return entries.map { entry ->
            val showPackage = entry.packageName in packageOnly
            entry.copy(tag = tags[entry.packageName].takeUnless { showPackage }, showPackage = showPackage)
        }
    }

    /**
     * The apps to offer while adding one to a profile: installed apps and the streaming presets,
     * matched on their name or package name, leaving out those already in [mapped].
     */
    fun addAppSuggestions(
        installedApps: List<InstalledTvApp>,
        mapped: List<String>,
        query: String,
        limit: Int = MAX_ADD_SUGGESTIONS
    ): List<ConfigurableAppEntry> {
        if (query.isBlank()) return emptyList()
        val installed = buildConfigurableAppList(installedApps, emptyList())
        val installedPackages = installed.mapTo(mutableSetOf()) { it.packageName }
        val presets = ProfilePresets.streamingAppPresets
            .filter { it.packageName !in installedPackages }
            .map { ConfigurableAppEntry(it.label, it.packageName, isInstalled = false, assignedProfile = null) }
        val mappedSet = mapped.map { it.trim() }.toSet()
        // Told apart together: an installed app can share a preset's name (Paramount+ UK and US).
        val candidates = withDisambiguators(installed + presets).filter { it.packageName !in mappedSet }
        return filterAndRank(candidates, query)
            .take(limit)
    }

    /** Whether [text] reads as a package name (`com.example.app`), to add as typed. */
    fun looksLikePackageName(text: String): Boolean = PACKAGE_NAME_REGEX.matches(text.trim())

    fun filterAndRank(
        entries: List<ConfigurableAppEntry>,
        query: String,
        filterMode: AppFilterMode = AppFilterMode.ALL
    ): List<ConfigurableAppEntry> {
        val modeFiltered = when (filterMode) {
            AppFilterMode.ALL -> entries
            AppFilterMode.MAPPED -> entries.filter { it.assignedProfile != null }
            AppFilterMode.UNMAPPED -> entries.filter { it.assignedProfile == null }
        }

        val tokens = query.trim()
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }

        if (tokens.isEmpty()) {
            return modeFiltered
        }

        val scored = mutableListOf<Pair<ConfigurableAppEntry, Int>>()
        for (entry in modeFiltered) {
            val score = scoreEntry(entry, tokens)
            if (score != null) {
                scored.add(entry to score)
            }
        }

        return scored
            .sortedWith(
                compareByDescending<Pair<ConfigurableAppEntry, Int>> { it.second }
                    .thenByDescending { it.first.isInstalled }
                    .thenBy { it.first.label.lowercase() }
                    .thenBy { it.first.packageName.lowercase() }
            )
            .map { it.first }
    }

    internal fun scoreEntry(entry: ConfigurableAppEntry, tokens: List<String>): Int? {
        if (tokens.isEmpty()) return 0

        val profileMeta = entry.assignedProfile?.let { profile ->
            buildString {
                append(profile.name)
                append(' ')
                append(profile.regionCode)
                append(' ')
                append(profile.vpnBackend.displayName)
                if (!profile.tunnelName.isNullOrBlank()) {
                    append(' ')
                    append(profile.tunnelName)
                }
            }
        }

        var totalScore = 0
        for (token in tokens) {
            val labelScore = FuzzyTextMatcher.scoreField(entry.label, token)?.let { it + LABEL_FIELD_BONUS }
            val packageScore = FuzzyTextMatcher.scoreField(entry.packageName, token)?.let { it + PACKAGE_FIELD_BONUS }
            val profileScore = profileMeta?.let { FuzzyTextMatcher.scoreField(it, token) }

            val bestTokenScore = listOfNotNull(labelScore, packageScore, profileScore).maxOrNull()
                ?: return null
            totalScore += bestTokenScore
        }

        val joined = tokens.joinToString(" ")
        if (FuzzyTextMatcher.foldDiacritics(entry.label)
                .startsWith(FuzzyTextMatcher.foldDiacritics(joined), ignoreCase = true)
        ) {
            totalScore += FULL_LABEL_PREFIX_BONUS
        }

        return totalScore
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val PACKAGE_NAME_REGEX = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private const val MAX_ADD_SUGGESTIONS = 8
    private const val LABEL_FIELD_BONUS = 200
    private const val PACKAGE_FIELD_BONUS = 60
    private const val FULL_LABEL_PREFIX_BONUS = 150
}
