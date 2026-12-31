package tv.tellyport.data

import androidx.datastore.core.DataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FriendTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val hour = 60 * 60 * 1000L
    private val boston = FriendConnection("boston", "us-boston-1")
    private val sam = Friend(id = "sam", name = "Sam", connection = boston)
    private val alex = Friend(id = "alex", name = "Alex", state = InviteState.INVITED, invitedAtMillis = 5L)

    private var now = 1_000 * hour

    private fun repository(name: String = "store.json") = ProfileRepository(
        DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(SupervisorJob()),
            produceFile = { tempFolder.root.resolve(name) }
        ),
        clock = { now }
    )

    /** What syncing [repo] with [cloud] leaves in the cloud, applied to the device as the app does. */
    private suspend fun sync(
        repo: ProfileRepository,
        cloud: CloudDocument<CloudSyncSettingsBundle>?
    ): CloudDocument<CloudSyncSettingsBundle>? {
        val store = repo.getStoreSnapshot()
        val decision = CloudSyncReconciler.reconcileSettings(
            CloudSyncSettingsBundle.fromStore(store), store.settingsUpdatedAtMillis, cloud, now, store.settingsFieldUpdatedAt
        )
        // Through the JSON that's really stored, so what it drops is dropped here.
        fun saved(bundle: CloudSyncSettingsBundle, at: Long, stamps: Map<String, Long>) =
            CloudDocument(CloudSyncSettingsBundle.decode(CloudSyncSettingsBundle.encode(bundle.copy(fieldUpdatedAt = stamps)))!!, at, stamps)
        return when (decision) {
            is SyncDecision.NoChange -> cloud
            is SyncDecision.RemoteDeleted -> null
            is SyncDecision.Push -> {
                repo.markSettingsUpdatedAt(decision.updatedAtMillis, store.settingsUpdatedAtMillis, 0L, decision.fieldUpdatedAt)
                saved(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
            }
            is SyncDecision.Pull -> {
                repo.applyPulledSettings(decision.bundle, decision.updatedAtMillis, store.settingsUpdatedAtMillis, decision.fieldUpdatedAt)
                cloud
            }
            is SyncDecision.Merge -> {
                repo.applyPulledSettings(decision.bundle, decision.updatedAtMillis, store.settingsUpdatedAtMillis, decision.fieldUpdatedAt)
                saved(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
            }
        }
    }

    @Test
    fun editsToTwoFriendsOnTwoDevices_bothStay() = runTest {
        val phone = repository("phone.json")
        val tv = repository("tv.json")
        phone.saveFriend(sam)
        phone.saveFriend(alex)
        var cloud = sync(tv, sync(phone, null))
        assertEquals(setOf("Sam", "Alex"), tv.getStoreSnapshot().friends.map { it.name }.toSet())

        now += hour
        phone.saveFriend(alex.copy(note = "Waiting for a Raspberry Pi"))
        tv.saveFriend(sam.copy(place = "Boston"))
        cloud = sync(phone, cloud)
        cloud = sync(tv, cloud)
        cloud = sync(phone, cloud)

        listOf(phone, tv).forEach { repo ->
            val friends = repo.getStoreSnapshot().friends.associateBy { it.id }
            assertEquals("Boston", friends.getValue("sam").place)
            assertEquals("Waiting for a Raspberry Pi", friends.getValue("alex").note)
        }
        // Settled: another round changes nothing.
        assertEquals(cloud, sync(tv, cloud))
    }

    @Test
    fun aTvRecordingAResult_keepsANoteEditedOnThePhone() = runTest {
        val phone = repository("phone.json")
        val tv = repository("tv.json")
        phone.saveFriend(sam)
        var cloud = sync(tv, sync(phone, null))

        now += hour
        phone.saveFriend(sam.copy(note = "Away in July"))
        now += hour
        tv.recordConnectionResult(boston, worked = true, city = "Boston", countryCode = "US")
        cloud = sync(phone, cloud)
        cloud = sync(tv, cloud)
        cloud = sync(phone, cloud)

        listOf(phone, tv).forEach { repo ->
            val store = repo.getStoreSnapshot()
            assertEquals("Away in July", store.friends.single().note)
            assertEquals(now, store.friendChecks.getValue("sam").lastWorkedAtMillis)
            assertEquals("Boston", store.friendChecks.getValue("sam").city)
        }
        assertEquals(cloud, sync(tv, cloud))
    }

    @Test
    fun aDeletedFriend_isNotBroughtBackByAnotherDevice() = runTest {
        val phone = repository("phone.json")
        val tv = repository("tv.json")
        phone.saveFriend(sam)
        var cloud = sync(tv, sync(phone, null))
        now += hour
        phone.deleteFriend("sam")
        cloud = sync(phone, cloud)
        cloud = sync(tv, cloud)
        assertTrue(tv.getStoreSnapshot().friends.isEmpty())
        assertTrue(cloud!!.bundle.friends.isEmpty())
    }

    @Test
    fun aVersionThatDoesntKnowFriends_doesntLoseThem() = runTest {
        val phone = repository("phone.json")
        phone.saveFriend(sam)
        val cloud = sync(phone, null)!!
        // An older version drops the fields it doesn't know when it saves a change of its own.
        now += hour
        val rewritten = CloudDocument(
            cloud.bundle.copy(friends = emptyList(), useIpv6 = true, fieldUpdatedAt = null),
            now,
            cloud.fieldUpdatedAt.filterKeys { !it.startsWith("friend.") } + ("useIpv6" to now)
        )
        val healed = sync(phone, rewritten)!!
        assertEquals(listOf("Sam"), healed.bundle.friends.map { it.name })
        assertTrue(phone.getStoreSnapshot().useIpv6)
    }

    @Test
    fun recordingAResult_savesOnlyWhatsNew() = runTest {
        val repo = repository()
        repo.saveFriend(sam)
        repo.recordConnectionResult(boston, worked = true)
        val first = repo.getStoreSnapshot()
        // Opening another app a minute later isn't worth a sync.
        now += 60_000L
        repo.recordConnectionResult(boston, worked = true)
        assertEquals(first.settingsUpdatedAtMillis, repo.getStoreSnapshot().settingsUpdatedAtMillis)
        // Someone else's server isn't Sam's.
        repo.recordConnectionResult(boston.copy(name = "us-boston-2"), worked = false)
        assertEquals(first, repo.getStoreSnapshot())
        // Failing is news at once.
        repo.recordConnectionResult(boston, worked = false)
        assertEquals(now, repo.getStoreSnapshot().friendChecks.getValue("sam").failingSinceMillis)
    }

    @Test
    fun changingAFriendsConnection_forgetsHowTheOldOneDid() = runTest {
        val repo = repository()
        repo.saveFriend(sam)
        repo.recordConnectionResult(boston, worked = false)
        repo.saveFriend(sam.copy(connection = boston.copy(name = "us-boston-2")))
        assertTrue(repo.getStoreSnapshot().friendChecks.isEmpty())
    }

    @Test
    fun aCheck_failsSinceTheFirstFailure_untilItWorks() {
        val failing = FriendCheck(boston).with(worked = true, atMillis = 10L, city = "Boston", countryCode = "US")
            .with(worked = false, atMillis = 20L)
            .with(worked = false, atMillis = 30L)
        assertEquals(20L, failing.failingSinceMillis)
        assertEquals(30L, failing.lastFailedAtMillis)
        val working = failing.with(worked = true, atMillis = 40L)
        assertFalse(working.isFailing)
        assertEquals("Boston", working.city)
    }

    @Test
    fun mergingChecks_isTheSameEitherWay_andASuccessClearsEarlierFailures() {
        val failed = FriendCheck(boston, lastFailedAtMillis = 20L, failingSinceMillis = 12L)
        val worked = FriendCheck(boston, lastWorkedAtMillis = 30L, city = "Boston", countryCode = "US")
        val merged = FriendCheck.merge(failed, worked)
        assertEquals(merged, FriendCheck.merge(worked, failed))
        assertFalse(merged.isFailing)
        // One that worked in between: it has failed since after that, as far as anyone saw.
        val between = FriendCheck.merge(failed, worked.copy(lastWorkedAtMillis = 15L))
        assertEquals(20L, between.failingSinceMillis)
        assertEquals(between, FriendCheck.merge(between, failed))
    }
}
