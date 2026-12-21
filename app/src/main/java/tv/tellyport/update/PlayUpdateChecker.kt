package tv.tellyport.update

import com.mikelward.androidlog.safe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tv.tellyport.log.TellyportLog
import java.net.HttpURLConnection
import java.net.URL

/**
 * Metadata for a newer release published on GitHub Releases (and uploaded to Google Play
 * with the same numeric `versionCode`).
 */
data class AvailableAppUpdate(
    val latestVersionCode: Int,
    val tagName: String,
    val releaseUrl: String
)

/** Outcome of checking GitHub Releases for a newer build. */
sealed interface UpdateCheckResult {
    data class Available(val update: AvailableAppUpdate) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data object Failed : UpdateCheckResult
}

@Serializable
private data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val draft: Boolean = false,
    @SerialName("html_url") val htmlUrl: String = ""
)

/**
 * Checks GitHub Releases for a newer `v<versionCode>` release than the installed build.
 *
 * Google Play's In-App Updates API is not supported on Android TV / Google TV, while Tellyport's
 * CI publishes each Play release under a matching `v<versionCode>` GitHub prerelease tag.
 * Sends no user, profile, or device identifiers.
 */
class PlayUpdateChecker(
    private val releasesEndpoint: String = DEFAULT_RELEASES_ENDPOINT,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val httpGet: (String) -> String? = ::defaultHttpGet
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun checkForUpdate(currentVersionCode: Int): UpdateCheckResult = withContext(ioDispatcher) {
        if (currentVersionCode <= 0) {
            return@withContext UpdateCheckResult.Failed
        }
        val body = try {
            httpGet(releasesEndpoint)
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "update: Failed to fetch GitHub releases")
            return@withContext UpdateCheckResult.Failed
        }
        if (body.isNullOrBlank()) {
            return@withContext UpdateCheckResult.Failed
        }
        parseNewerRelease(body, currentVersionCode)
    }

    internal fun parseNewerRelease(jsonBody: String, currentVersionCode: Int): UpdateCheckResult {
        val releases = try {
            json.decodeFromString<List<GitHubReleaseDto>>(jsonBody)
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "update: Failed to parse GitHub releases JSON")
            return UpdateCheckResult.Failed
        }

        val newest = releases
            .asSequence()
            .filter { !it.draft }
            .mapNotNull { release ->
                val code = parseVersionCodeTag(release.tagName) ?: return@mapNotNull null
                AvailableAppUpdate(
                    latestVersionCode = code,
                    tagName = release.tagName.trim(),
                    releaseUrl = release.htmlUrl.ifBlank { "$FALLBACK_RELEASE_BASE_URL/${release.tagName.trim()}" }
                )
            }
            .maxByOrNull { it.latestVersionCode }
            ?: return UpdateCheckResult.UpToDate

        return if (newest.latestVersionCode > currentVersionCode) {
            UpdateCheckResult.Available(newest)
        } else {
            UpdateCheckResult.UpToDate
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 5_000
        private val VERSION_TAG_REGEX = Regex("^v([0-9]+)$")

        const val DEFAULT_RELEASES_ENDPOINT =
            "https://api.github.com/repos/mikelward/tellyport/releases?per_page=10"
        private const val FALLBACK_RELEASE_BASE_URL =
            "https://github.com/mikelward/tellyport/releases/tag"

        internal fun parseVersionCodeTag(tagName: String): Int? {
            val match = VERSION_TAG_REGEX.matchEntire(tagName.trim()) ?: return null
            return match.groupValues[1].toIntOrNull()
        }

        private fun defaultHttpGet(url: String): String? {
            var connection: HttpURLConnection? = null
            return try {
                connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "Tellyport")
                }
                val status = connection.responseCode
                if (status !in 200..299) {
                    TellyportLog.warning("update: GitHub releases returned HTTP %d", safe(status))
                    return null
                }
                connection.inputStream.bufferedReader().use { it.readText() }
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "update: HTTP error checking GitHub releases")
                null
            } finally {
                connection?.disconnect()
            }
        }
    }
}
