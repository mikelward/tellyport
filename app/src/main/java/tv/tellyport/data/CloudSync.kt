package tv.tellyport.data

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.SetOptions
import com.mikelward.androidlog.safe
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import tv.tellyport.log.TellyportLog

/** Contract for optional cloud sync so UI and unit tests run cleanly without a live Firebase project. */
interface CloudSyncClient {
    val available: Boolean
    val user: StateFlow<SyncUser?>
    val status: StateFlow<SyncStatus>
    suspend fun signIn(activityContext: Context): SyncSignInResult
    suspend fun signOut(context: Context)
    suspend fun setSyncVpnSecrets(enabled: Boolean): Boolean
    suspend fun syncNow(): Boolean
}

/** Safe dormant implementation used when Firebase isn't configured or in unrelated tests. */
object NoOpCloudSyncClient : CloudSyncClient {
    override val available: Boolean = false
    override val user: StateFlow<SyncUser?> = MutableStateFlow(null)
    override val status: StateFlow<SyncStatus> = MutableStateFlow(SyncStatus.Idle)
    override suspend fun signIn(activityContext: Context): SyncSignInResult = SyncSignInResult.Unavailable
    override suspend fun signOut(context: Context) = Unit
    override suspend fun setSyncVpnSecrets(enabled: Boolean): Boolean = false
    override suspend fun syncNow(): Boolean = false
}

/** Atomic read/compare/write store + snapshot listeners for Tellyport's cloud documents. */
interface CloudSyncStore {
    suspend fun reconcileSettings(
        uid: String,
        local: CloudSyncSettingsBundle,
        localUpdatedAtMillis: Long,
        nowMillis: Long,
        localFieldUpdatedAt: Map<String, Long> = emptyMap()
    ): SyncDecision<CloudSyncSettingsBundle>

    suspend fun reconcileSecrets(
        uid: String,
        local: CloudSyncSecretsBundle,
        localUpdatedAtMillis: Long,
        expectedSecretsClearedAtMillis: Long,
        nowMillis: Long,
        localFieldUpdatedAt: Map<String, Long> = emptyMap()
    ): SecretsReconcileResult

    /**
     * Atomically deletes `users/{uid}/settings/tellyport_secrets` and publishes a strictly newer
     * `secretsClearedAtMillis` generation in `users/{uid}/settings/tellyport`, returning that generation.
     */
    suspend fun deleteSecrets(uid: String, clearedAtMillis: Long): Long

    fun observeSettings(uid: String, onRemoteChange: () -> Unit): () -> Unit = {}

    fun observeSecrets(uid: String, onRemoteChange: () -> Unit): () -> Unit = {}
}

/**
 * Firestore implementation storing:
 * - `users/{uid}/settings/tellyport` (secret-free profiles & preferences)
 * - `users/{uid}/settings/tellyport_secrets` (opt-in WireGuard configs, Mullvad account number & NordVPN key)
 */
class FirestoreCloudSyncStore(
    private val firestore: () -> FirebaseFirestore = { FirebaseFirestore.getInstance() }
) : CloudSyncStore {
    private fun settingsDoc(uid: String) =
        firestore().collection("users").document(uid)
            .collection("settings").document("tellyport")

    private fun secretsDoc(uid: String) =
        firestore().collection("users").document(uid)
            .collection("settings").document("tellyport_secrets")

    override suspend fun reconcileSettings(
        uid: String,
        local: CloudSyncSettingsBundle,
        localUpdatedAtMillis: Long,
        nowMillis: Long,
        localFieldUpdatedAt: Map<String, Long>
    ): SyncDecision<CloudSyncSettingsBundle> {
        val ref = settingsDoc(uid)
        return firestore().runTransaction { tx ->
            val snap = tx.get(ref)
            val topLevelClearedAt = if (snap.exists()) snap.getLong(FIELD_SECRETS_CLEARED_AT) ?: 0L else 0L
            val decoded = if (snap.exists()) {
                snap.getString(FIELD_PAYLOAD)?.let(CloudSyncSettingsBundle::decode)?.normalized()
            } else {
                null
            }
            val remote = decoded?.let { bundle ->
                val updatedAt = snap.getLong(FIELD_UPDATED_AT) ?: 0L
                val mergedCleared = maxOf(bundle.secretsClearedAtMillis, topLevelClearedAt)
                CloudDocument(bundle.copy(secretsClearedAtMillis = mergedCleared), updatedAt, bundle.fieldUpdatedAt.orEmpty())
            }
            val remoteClearedAt = maxOf(remote?.bundle?.secretsClearedAtMillis ?: 0L, topLevelClearedAt)
            val effectiveLocal = if (remote == null && topLevelClearedAt > local.secretsClearedAtMillis) {
                local.copy(secretsClearedAtMillis = topLevelClearedAt)
            } else {
                local
            }
            val decision = CloudSyncReconciler.reconcileSettings(
                local = effectiveLocal,
                localUpdatedAtMillis = localUpdatedAtMillis,
                remote = remote,
                nowMillis = nowMillis,
                localFieldUpdatedAt = localFieldUpdatedAt
            )
            val writeEntry = when (decision) {
                is SyncDecision.Push -> Triple(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
                is SyncDecision.Merge -> Triple(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
                is SyncDecision.Pull -> if (decision.bundle.secretsClearedAtMillis > remoteClearedAt) {
                    Triple(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
                } else {
                    null
                }
                SyncDecision.NoChange -> null
            }
            if (writeEntry != null) {
                val (bundle, updatedAt, fieldStamps) = writeEntry
                tx.set(
                    ref,
                    mapOf(
                        FIELD_PAYLOAD to CloudSyncSettingsBundle.encode(bundle.copy(fieldUpdatedAt = fieldStamps.ifEmpty { null })),
                        FIELD_UPDATED_AT to updatedAt,
                        FIELD_VERSION to CloudSyncSettingsBundle.CURRENT_FORMAT_VERSION,
                        FIELD_SECRETS_CLEARED_AT to bundle.secretsClearedAtMillis
                    )
                )
                // Turned off while the cloud couldn't be reached: the copy goes with the answer.
                if (bundle.secretsClearedAtMillis > remoteClearedAt &&
                    bundle.secretsEnabledAtMillis <= bundle.secretsClearedAtMillis
                ) {
                    tx.delete(secretsDoc(uid))
                }
            }
            decision
        }.await()
    }

    override suspend fun reconcileSecrets(
        uid: String,
        local: CloudSyncSecretsBundle,
        localUpdatedAtMillis: Long,
        expectedSecretsClearedAtMillis: Long,
        nowMillis: Long,
        localFieldUpdatedAt: Map<String, Long>
    ): SecretsReconcileResult {
        val settingsRef = settingsDoc(uid)
        val secretsRef = secretsDoc(uid)
        return firestore().runTransaction { tx ->
            val settingsSnap = tx.get(settingsRef)
            val secretsSnap = tx.get(secretsRef)
            val remoteClearedAt = if (settingsSnap.exists()) {
                val topLevel = settingsSnap.getLong(FIELD_SECRETS_CLEARED_AT) ?: 0L
                val fromPayload = settingsSnap.getString(FIELD_PAYLOAD)
                    ?.let(CloudSyncSettingsBundle::decode)
                    ?.secretsClearedAtMillis ?: 0L
                maxOf(topLevel, fromPayload)
            } else {
                0L
            }
            if (remoteClearedAt > expectedSecretsClearedAtMillis) {
                return@runTransaction SecretsReconcileResult.Cleared(remoteClearedAt)
            }
            val remote = if (secretsSnap.exists()) {
                val payload = secretsSnap.getString(FIELD_PAYLOAD)
                val updatedAt = secretsSnap.getLong(FIELD_UPDATED_AT) ?: 0L
                payload?.let(CloudSyncSecretsBundle::decode)?.let { bundle ->
                    CloudDocument(bundle, updatedAt, bundle.fieldUpdatedAt.orEmpty())
                }
            } else {
                null
            }
            val decision = CloudSyncReconciler.reconcileSecrets(
                local = local,
                localUpdatedAtMillis = localUpdatedAtMillis,
                remote = remote,
                nowMillis = nowMillis,
                localFieldUpdatedAt = localFieldUpdatedAt
            )
            val writeEntry = when (decision) {
                is SyncDecision.Push -> Triple(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
                is SyncDecision.Merge -> Triple(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
                SyncDecision.NoChange, is SyncDecision.Pull -> null
            }
            if (writeEntry != null) {
                val (bundle, updatedAt, fieldStamps) = writeEntry
                tx.set(
                    secretsRef,
                    mapOf(
                        FIELD_PAYLOAD to CloudSyncSecretsBundle.encode(bundle.copy(fieldUpdatedAt = fieldStamps.ifEmpty { null })),
                        FIELD_UPDATED_AT to updatedAt,
                        FIELD_VERSION to CloudSyncSecretsBundle.CURRENT_FORMAT_VERSION
                    )
                )
            }
            SecretsReconcileResult.Decision(decision)
        }.await()
    }

    override suspend fun deleteSecrets(uid: String, clearedAtMillis: Long): Long {
        val settingsRef = settingsDoc(uid)
        val secretsRef = secretsDoc(uid)
        return firestore().runTransaction { tx ->
            val settingsSnap = tx.get(settingsRef)
            val existingPayload = if (settingsSnap.exists()) settingsSnap.getString(FIELD_PAYLOAD) else null
            val existingBundle = existingPayload?.let(CloudSyncSettingsBundle::decode)?.normalized()
            val existingTopLevel = if (settingsSnap.exists()) settingsSnap.getLong(FIELD_SECRETS_CLEARED_AT) ?: 0L else 0L
            val existingCleared = maxOf(existingBundle?.secretsClearedAtMillis ?: 0L, existingTopLevel)
            val effectiveCleared = maxOf(
                existingCleared + 1L,
                (existingBundle?.secretsEnabledAtMillis ?: 0L) + 1L,
                clearedAtMillis
            )
            if (existingBundle != null) {
                val updatedBundle = existingBundle.copy(secretsClearedAtMillis = effectiveCleared)
                val existingUpdatedAt = settingsSnap.getLong(FIELD_UPDATED_AT) ?: 0L
                tx.set(
                    settingsRef,
                    mapOf(
                        FIELD_PAYLOAD to CloudSyncSettingsBundle.encode(updatedBundle),
                        FIELD_UPDATED_AT to existingUpdatedAt,
                        FIELD_VERSION to CloudSyncSettingsBundle.CURRENT_FORMAT_VERSION,
                        FIELD_SECRETS_CLEARED_AT to effectiveCleared
                    )
                )
            } else {
                tx.set(
                    settingsRef,
                    mapOf(FIELD_SECRETS_CLEARED_AT to effectiveCleared),
                    SetOptions.merge()
                )
            }
            tx.delete(secretsRef)
            effectiveCleared
        }.await()
    }

    override fun observeSettings(uid: String, onRemoteChange: () -> Unit): () -> Unit {
        val reg = settingsDoc(uid).addSnapshotListener(MetadataChanges.INCLUDE) { snap, error ->
            if (error != null) {
                TellyportLog.failure(error, "sync: remote settings listener error")
                return@addSnapshotListener
            }
            // Server-confirmed snapshots (including nonexistent docs) signal reconnection so failed first uploads retry.
            if (snap != null && shouldNotifySnapshot(snap.metadata.hasPendingWrites(), snap.metadata.isFromCache)) {
                onRemoteChange()
            }
        }
        return { reg.remove() }
    }

    override fun observeSecrets(uid: String, onRemoteChange: () -> Unit): () -> Unit {
        val reg = secretsDoc(uid).addSnapshotListener(MetadataChanges.INCLUDE) { snap, error ->
            if (error != null) {
                TellyportLog.failure(error, "sync: remote secrets listener error")
                return@addSnapshotListener
            }
            if (snap != null && shouldNotifySnapshot(snap.metadata.hasPendingWrites(), snap.metadata.isFromCache)) {
                onRemoteChange()
            }
        }
        return { reg.remove() }
    }

    internal companion object {
        const val FIELD_PAYLOAD = "payload"
        const val FIELD_UPDATED_AT = "updatedAtMillis"
        const val FIELD_VERSION = "version"
        const val FIELD_SECRETS_CLEARED_AT = "secretsClearedAtMillis"

        internal fun shouldNotifySnapshot(hasPendingWrites: Boolean, isFromCache: Boolean): Boolean =
            !hasPendingWrites && !isFromCache
    }
}

/**
 * Optional Firebase Auth (Sign in with Google via Credential Manager) + Cloud Firestore sync.
 *
 * When `app/google-services.json` was absent at build time, [available] is false and every method
 * is a safe no-op so CI, fresh clones, and local-only builds work without a Firebase project.
 */
class FirebaseTellyportSync(
    private val context: Context,
    private val repository: ProfileRepository,
    private val scope: CoroutineScope,
    private val onBeforeRemovingProfiles: suspend (Set<String>) -> Unit = {},
    private val onSyncedMullvadAccount: suspend (String) -> tv.tellyport.vpn.MullvadSignInError? = { null },
    private val store: CloudSyncStore = FirestoreCloudSyncStore(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
    private val firebaseAvailable: () -> Boolean = { FirebaseApp.getApps(context).isNotEmpty() },
    private val webClientId: () -> String? = { defaultWebClientId(context) },
    private val auth: () -> FirebaseAuth = { FirebaseAuth.getInstance() },
    private val credentialManager: (Context) -> CredentialManager = { CredentialManager.create(it) }
) : CloudSyncClient {
    override val available: Boolean
        get() = !webClientId().isNullOrBlank() && firebaseAvailable()

    private val _user = MutableStateFlow<SyncUser?>(null)
    override val user: StateFlow<SyncUser?> = _user.asStateFlow()

    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    override val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val syncLock = Mutex()
    private val observerLock = Any()
    private val authGeneration = AtomicLong(0L)
    private var observedUid: String? = null
    private var stopSettingsObserver: (() -> Unit)? = null
    private var stopSecretsObserver: (() -> Unit)? = null
    @Volatile
    private var lastTransientMullvadFailure: Pair<String, Long>? = null

    /** Starts listening to auth state, remote Firestore updates, and local setting/secret changes. */
    fun start() {
        val hasFirebase = firebaseAvailable()
        val hasWebClientId = !webClientId().isNullOrBlank()
        if (!hasFirebase || !hasWebClientId) {
            TellyportLog.event("sync: dormant (firebase=%s, webClientId=%s)", safe(hasFirebase), safe(hasWebClientId))
            return
        }
        try {
            auth().addAuthStateListener { firebaseAuth ->
                val current = firebaseAuth.currentUser?.let { SyncUser(it.uid, it.email) }
                onAuthUserChanged(current)
            }
            scope.launch(io) {
                repository.store
                    .map { it.settingsUpdatedAtMillis }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect {
                        if (_user.value != null) syncInBackground()
                    }
            }
            scope.launch(io) {
                repository.store
                    .map { it.secretsUpdatedAtMillis }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect {
                        if (_user.value != null && repository.getSyncVpnSecretsSnapshot()) syncInBackground()
                    }
            }
        } catch (e: Exception) {
            TellyportLog.failure(e, "sync: couldn't start Firebase listener")
        }
    }

    internal fun onAuthUserChanged(current: SyncUser?, triggerInitialSync: Boolean = true) {
        val changed: Boolean
        synchronized(observerLock) {
            changed = current?.uid != observedUid
            if (changed) {
                authGeneration.incrementAndGet()
                stopSettingsObserver?.invoke()
                stopSettingsObserver = null
                stopSecretsObserver?.invoke()
                stopSecretsObserver = null
                observedUid = current?.uid
                lastTransientMullvadFailure = null
                _user.value = current
                if (current != null) {
                    val uid = current.uid
                    stopSettingsObserver = store.observeSettings(uid) {
                        if (_user.value?.uid == uid) {
                            scope.launch(io) { syncInBackground() }
                        }
                    }
                } else {
                    _status.value = SyncStatus.Idle
                }
            } else if (current != _user.value) {
                _user.value = current
            }
        }
        if (changed && current != null && triggerInitialSync) {
            scope.launch(io) {
                if (repository.getSyncVpnSecretsSnapshot()) {
                    attachSecretsObserver(current.uid)
                }
                syncInBackground()
            }
        }
    }

    private fun attachSecretsObserver(uid: String) {
        synchronized(observerLock) {
            if (observedUid != uid || stopSecretsObserver != null) return
            stopSecretsObserver = store.observeSecrets(uid) {
                if (_user.value?.uid == uid) {
                    scope.launch(io) { syncInBackground() }
                }
            }
        }
    }

    private fun detachSecretsObserver() {
        synchronized(observerLock) {
            stopSecretsObserver?.invoke()
            stopSecretsObserver = null
        }
    }

    private fun currentAuthSession(): Pair<String, Long>? = synchronized(observerLock) {
        val uid = _user.value?.uid ?: return null
        uid to authGeneration.get()
    }

    private fun updateStatusIfCurrent(expectedGeneration: Long, newStatus: SyncStatus): Boolean =
        synchronized(observerLock) {
            if (authGeneration.get() != expectedGeneration) return false
            _status.value = newStatus
            true
        }

    override suspend fun signIn(activityContext: Context): SyncSignInResult {
        val clientId = webClientId()
        if (!available || clientId.isNullOrBlank()) return SyncSignInResult.Unavailable
        return try {
            val googleOption = GetSignInWithGoogleOption.Builder(clientId).build()
            val request = GetCredentialRequest.Builder().addCredentialOption(googleOption).build()
            val response = credentialManager(activityContext).getCredential(activityContext, request)
            val custom = response.credential as? CustomCredential
                ?: return SyncSignInResult.Failed
            if (custom.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                return SyncSignInResult.Failed
            }
            val idToken = GoogleIdTokenCredential.createFrom(custom.data).idToken
            val firebaseCredential = GoogleAuthProvider.getCredential(idToken, null)
            val authResult = auth().signInWithCredential(firebaseCredential).await()
            val signedInUser = (authResult.user ?: auth().currentUser)?.let { SyncUser(it.uid, it.email) }
            onAuthUserChanged(signedInUser, triggerInitialSync = false)
            TellyportLog.event("sync: signed in")
            syncInBackground()
            SyncSignInResult.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: GetCredentialCancellationException) {
            val message = e.message.orEmpty()
            if (message.contains("status code", ignoreCase = true) || message.contains("developer", ignoreCase = true)) {
                TellyportLog.failure(e, "sync: sign-in refused by Play services")
                SyncSignInResult.Refused
            } else {
                SyncSignInResult.Canceled
            }
        } catch (e: NoCredentialException) {
            TellyportLog.failure(e, "sync: no Google account on device")
            SyncSignInResult.NoAccount
        } catch (e: GetCredentialException) {
            TellyportLog.failure(e, "sync: credential manager sign-in failed")
            SyncSignInResult.Failed
        } catch (e: Exception) {
            TellyportLog.failure(e, "sync: Firebase sign-in failed")
            SyncSignInResult.Failed
        }
    }

    override suspend fun signOut(context: Context) {
        if (!available) return
        try {
            auth().signOut()
            try {
                credentialManager(context).clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                TellyportLog.failure(e, "sync: clearing credential state failed")
            }
            repository.forgetSyncAccount()
            onAuthUserChanged(null)
            TellyportLog.event("sync: signed out")
        } catch (e: Exception) {
            TellyportLog.failure(e, "sync: sign-out failed")
        }
    }

    /**
     * Enables or disables syncing VPN sign-ins, on every device of the account.
     * Turning it off removes the `tellyport_secrets` cloud document; turning it on immediately syncs.
     */
    override suspend fun setSyncVpnSecrets(enabled: Boolean): Boolean = withContext(io) {
        if (!enabled) {
            detachSecretsObserver()
            lastTransientMullvadFailure = null
            repository.setSyncVpnSecrets(false)
            TellyportLog.event("sync: VPN secrets sync turned off")
            val (uid, generation) = currentAuthSession() ?: return@withContext true
            return@withContext try {
                syncLock.withLock {
                    if (authGeneration.get() != generation) return@withLock false
                    val localClearedAt = repository.getStoreSnapshot().secretsClearedAtMillis
                    val clearedAt = store.deleteSecrets(uid, maxOf(now(), localClearedAt + 1L))
                    if (authGeneration.get() != generation) return@withLock false
                    repository.recordSecretsCleared(clearedAt)
                    TellyportLog.event("sync: deleted remote VPN secrets")
                    syncForUid(uid, generation)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TellyportLog.failure(e, "sync: failed to delete remote VPN secrets")
                false
            }
        }

        syncLock.withLock {
            lastTransientMullvadFailure = null
            repository.setSyncVpnSecrets(true)
            TellyportLog.event("sync: VPN secrets sync turned on")
            val (uid, generation) = currentAuthSession() ?: return@withLock true
            syncForUid(uid, generation, retrySuppressedMullvad = true)
        }
    }

    override suspend fun syncNow(): Boolean {
        val (uid, generation) = currentAuthSession() ?: return false
        return syncLock.withLock {
            syncForUid(uid, generation, retrySuppressedMullvad = true)
        }
    }

    internal suspend fun syncInBackground(): Boolean {
        val (uid, generation) = currentAuthSession() ?: return false
        return syncLock.withLock {
            syncForUid(uid, generation, retrySuppressedMullvad = false)
        }
    }

    internal suspend fun syncForUid(
        uid: String,
        expectedGeneration: Long = authGeneration.get(),
        retrySuppressedMullvad: Boolean = false
    ): Boolean = withContext(io) {
        if (!updateStatusIfCurrent(expectedGeneration, SyncStatus.Syncing)) return@withContext false
        try {
            val nowMillis = now()
            if (!reconcileSettingsLoop(uid, expectedGeneration, nowMillis)) {
                return@withContext false
            }
            val syncSecretsEnabled = repository.getSyncVpnSecretsSnapshot()
            if (!syncSecretsEnabled) {
                detachSecretsObserver()
            } else {
                // Another device may have just turned it on for the account.
                attachSecretsObserver(uid)
                if (!reconcileSecretsLoop(uid, expectedGeneration, nowMillis)) return@withContext false
            }
            if (!updateStatusIfCurrent(expectedGeneration, SyncStatus.Synced(nowMillis))) {
                return@withContext false
            }
            val latest = repository.getStoreSnapshot()
            if (latest.syncVpnSecrets) {
                val localAccount = latest.mullvad?.accountNumber?.let { tv.tellyport.vpn.normalizeMullvadAccount(it) }
                val pendingMullvadAccount = latest.syncedMullvadAccountNumber?.takeIf { it != localAccount }
                if (!pendingMullvadAccount.isNullOrBlank()) {
                    maybeRegisterSyncedMullvad(pendingMullvadAccount, expectedGeneration, retrySuppressedMullvad)
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TellyportLog.failure(e, "sync: sync failed")
            updateStatusIfCurrent(expectedGeneration, SyncStatus.Failed)
            false
        }
    }

    private suspend fun reconcileSettingsLoop(
        uid: String,
        expectedGeneration: Long,
        nowMillis: Long
    ): Boolean {
        repeat(2) {
            if (authGeneration.get() != expectedGeneration) return false
            val snapshot = repository.getStoreSnapshot()
            val localStamp = snapshot.settingsUpdatedAtMillis
            val localFieldStamps = snapshot.settingsFieldUpdatedAt
            val decision = store.reconcileSettings(
                uid = uid,
                local = CloudSyncSettingsBundle.fromStore(snapshot),
                localUpdatedAtMillis = localStamp,
                nowMillis = nowMillis,
                localFieldUpdatedAt = localFieldStamps
            )
            if (authGeneration.get() != expectedGeneration) return false
            when (decision) {
                SyncDecision.NoChange -> return true
                is SyncDecision.Push -> {
                    if (localStamp != decision.updatedAtMillis ||
                        localFieldStamps != decision.fieldUpdatedAt ||
                        decision.bundle.secretsClearedAtMillis > snapshot.secretsClearedAtMillis ||
                        decision.bundle.secretsEnabledAtMillis > snapshot.secretsEnabledAtMillis
                    ) {
                        repository.markSettingsUpdatedAt(
                            updatedAtMillis = decision.updatedAtMillis,
                            expectedUpdatedAtMillis = localStamp,
                            secretsClearedAtMillis = decision.bundle.secretsClearedAtMillis,
                            secretsEnabledAtMillis = decision.bundle.secretsEnabledAtMillis,
                            fieldUpdatedAt = decision.fieldUpdatedAt
                        )
                    }
                    TellyportLog.event("sync: uploaded settings")
                    return true
                }
                is SyncDecision.Pull, is SyncDecision.Merge -> {
                    val bundle = if (decision is SyncDecision.Pull) decision.bundle else (decision as SyncDecision.Merge).bundle
                    val updatedAt = if (decision is SyncDecision.Pull) decision.updatedAtMillis else (decision as SyncDecision.Merge).updatedAtMillis
                    val fieldStamps = if (decision is SyncDecision.Pull) decision.fieldUpdatedAt else (decision as SyncDecision.Merge).fieldUpdatedAt
                    val event = if (decision is SyncDecision.Pull) "sync: downloaded settings" else "sync: merged settings"
                    val incomingIds = bundle.profiles.mapTo(HashSet()) { it.id }
                    val removedIds = buildSet {
                        snapshot.profiles.forEach { if (it.id !in incomingIds) add(it.id) }
                        snapshot.activeSession?.profileId?.let { if (it !in incomingIds) add(it) }
                    }
                    if (removedIds.isNotEmpty()) {
                        onBeforeRemovingProfiles(removedIds)
                        if (authGeneration.get() != expectedGeneration) return false
                    }
                    when (repository.applyPulledSettings(bundle, updatedAt, expectedUpdatedAtMillis = localStamp, fieldUpdatedAt = fieldStamps)) {
                        ProfileRepository.PullApplyResult.APPLIED -> {
                            TellyportLog.event(event)
                            return true
                        }
                        ProfileRepository.PullApplyResult.STALE -> {
                            TellyportLog.event("sync: local settings changed during pull, reconciling again")
                        }
                        ProfileRepository.PullApplyResult.FAILED -> {
                            updateStatusIfCurrent(expectedGeneration, SyncStatus.Failed)
                            return false
                        }
                    }
                }
            }
        }
        updateStatusIfCurrent(expectedGeneration, SyncStatus.Failed)
        return false
    }

    private suspend fun reconcileSecretsLoop(
        uid: String,
        expectedGeneration: Long,
        nowMillis: Long
    ): Boolean {
        repeat(2) {
            if (authGeneration.get() != expectedGeneration) return false
            val snapshot = repository.getStoreSnapshot()
            val localStamp = snapshot.secretsUpdatedAtMillis
            val localFieldStamps = snapshot.secretsFieldUpdatedAt
            val result = store.reconcileSecrets(
                uid = uid,
                local = CloudSyncSecretsBundle.fromStore(snapshot),
                localUpdatedAtMillis = localStamp,
                expectedSecretsClearedAtMillis = snapshot.secretsClearedAtMillis,
                nowMillis = nowMillis,
                localFieldUpdatedAt = localFieldStamps
            )
            if (authGeneration.get() != expectedGeneration) return false
            when (result) {
                is SecretsReconcileResult.Cleared -> {
                    detachSecretsObserver()
                    lastTransientMullvadFailure = null
                    repository.recordSecretsCleared(result.clearedAtMillis)
                    TellyportLog.event("sync: remote VPN secrets cleared, disabling local secrets sync")
                    return true
                }
                is SecretsReconcileResult.Decision -> when (val decision = result.decision) {
                    SyncDecision.NoChange -> {
                        if (!CloudSyncSecretsBundle.hasConfiguredValues(CloudSyncSecretsBundle.fromStore(snapshot))) {
                            TellyportLog.event("sync: no VPN secrets here or in the cloud")
                        }
                        return true
                    }
                    is SyncDecision.Push -> {
                        if (localStamp != decision.updatedAtMillis || localFieldStamps != decision.fieldUpdatedAt) {
                            repository.markSecretsUpdatedAt(
                                updatedAtMillis = decision.updatedAtMillis,
                                expectedUpdatedAtMillis = localStamp,
                                fieldUpdatedAt = decision.fieldUpdatedAt
                            )
                        }
                        TellyportLog.event("sync: uploaded VPN secrets")
                        return true
                    }
                    is SyncDecision.Pull, is SyncDecision.Merge -> {
                        val bundle = if (decision is SyncDecision.Pull) decision.bundle else (decision as SyncDecision.Merge).bundle
                        val updatedAt = if (decision is SyncDecision.Pull) decision.updatedAtMillis else (decision as SyncDecision.Merge).updatedAtMillis
                        val fieldStamps = if (decision is SyncDecision.Pull) decision.fieldUpdatedAt else (decision as SyncDecision.Merge).fieldUpdatedAt
                        val event = if (decision is SyncDecision.Pull) "sync: downloaded VPN secrets" else "sync: merged VPN secrets"
                        when (repository.applyPulledSecrets(bundle, updatedAt, expectedUpdatedAtMillis = localStamp, fieldUpdatedAt = fieldStamps)) {
                            ProfileRepository.PullApplyResult.APPLIED -> {
                                TellyportLog.event(event)
                                return true
                            }
                            ProfileRepository.PullApplyResult.STALE -> {
                                TellyportLog.event("sync: local VPN secrets changed during pull, reconciling again")
                            }
                            ProfileRepository.PullApplyResult.FAILED -> {
                                updateStatusIfCurrent(expectedGeneration, SyncStatus.Failed)
                                return false
                            }
                        }
                    }
                }
            }
        }
        updateStatusIfCurrent(expectedGeneration, SyncStatus.Failed)
        return false
    }

    private suspend fun maybeRegisterSyncedMullvad(
        accountNumber: String,
        expectedGeneration: Long,
        retrySuppressed: Boolean
    ) {
        if (authGeneration.get() != expectedGeneration) return
        val storeSnapshot = repository.getStoreSnapshot()
        val localAccount = storeSnapshot.mullvad?.accountNumber?.let { tv.tellyport.vpn.normalizeMullvadAccount(it) }
        if (localAccount == accountNumber) return
        if (!retrySuppressed) {
            if (storeSnapshot.mullvadAutoRegisterFailedAccount == accountNumber) return
            val lastTransient = lastTransientMullvadFailure
            if (lastTransient != null &&
                lastTransient.first == accountNumber &&
                (now() - lastTransient.second) in 0 until TRANSIENT_MULLVAD_RETRY_COOLDOWN_MS
            ) {
                return
            }
        }
        val error = try {
            onSyncedMullvadAccount(accountNumber)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TellyportLog.failure(e, "sync: auto-registering synced Mullvad account failed")
            tv.tellyport.vpn.MullvadSignInError.UNAVAILABLE
        }
        if (authGeneration.get() != expectedGeneration) return
        when {
            error == null -> {
                lastTransientMullvadFailure = null
                repository.clearMullvadAutoRegisterFailedAccount(accountNumber)
            }
            error.isPermanent -> {
                lastTransientMullvadFailure = null
                repository.recordMullvadAutoRegisterFailedAccount(accountNumber)
            }
            else -> {
                lastTransientMullvadFailure = accountNumber to now()
                repository.clearMullvadAutoRegisterFailedAccount(accountNumber)
            }
        }
    }

    companion object {
        internal const val TRANSIENT_MULLVAD_RETRY_COOLDOWN_MS = 60_000L

        internal fun defaultWebClientId(context: Context): String? {
            val id = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
            if (id == 0) return null
            return context.getString(id).trim().ifEmpty { null }
        }
    }
}
