package tv.tellyport.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayUpdateCheckerTest {

    @Test
    fun returnsHighestNonDraftNumericReleaseWhenNewerThanInstalled() = runBlocking {
        val payload = """
            [
              {"tag_name": "v99", "draft": true, "html_url": "https://github.com/mikelward/tellyport/releases/tag/v99"},
              {"tag_name": "v63", "draft": false, "prerelease": true, "html_url": "https://github.com/mikelward/tellyport/releases/tag/v63"},
              {"tag_name": "v65", "draft": false, "prerelease": true, "html_url": "https://github.com/mikelward/tellyport/releases/tag/v65"},
              {"tag_name": "beta-1", "draft": false, "html_url": "https://github.com/mikelward/tellyport/releases/tag/beta-1"}
            ]
        """.trimIndent()
        val checker = PlayUpdateChecker(
            ioDispatcher = Dispatchers.Unconfined,
            httpGet = { payload }
        )

        val result = checker.checkForUpdate(currentVersionCode = 62)

        assertEquals(
            UpdateCheckResult.Available(
                AvailableAppUpdate(
                    latestVersionCode = 65,
                    tagName = "v65",
                    releaseUrl = "https://github.com/mikelward/tellyport/releases/tag/v65"
                )
            ),
            result
        )
    }

    @Test
    fun returnsUpToDateWhenInstalledVersionMatchesOrExceedsLatestRelease() = runBlocking {
        val payload = """
            [
              {"tag_name": "v62", "draft": false, "prerelease": true, "html_url": "https://github.com/mikelward/tellyport/releases/tag/v62"}
            ]
        """.trimIndent()
        val checker = PlayUpdateChecker(
            ioDispatcher = Dispatchers.Unconfined,
            httpGet = { payload }
        )

        assertEquals(UpdateCheckResult.UpToDate, checker.checkForUpdate(currentVersionCode = 62))
        assertEquals(UpdateCheckResult.UpToDate, checker.checkForUpdate(currentVersionCode = 63))
    }

    @Test
    fun returnsFailedOnNetworkFailureOrMalformedJson() = runBlocking {
        val failingChecker = PlayUpdateChecker(
            ioDispatcher = Dispatchers.Unconfined,
            httpGet = { throw RuntimeException("offline") }
        )
        assertEquals(UpdateCheckResult.Failed, failingChecker.checkForUpdate(currentVersionCode = 62))

        val malformedChecker = PlayUpdateChecker(
            ioDispatcher = Dispatchers.Unconfined,
            httpGet = { "not valid json" }
        )
        assertEquals(UpdateCheckResult.Failed, malformedChecker.checkForUpdate(currentVersionCode = 62))
    }
}
