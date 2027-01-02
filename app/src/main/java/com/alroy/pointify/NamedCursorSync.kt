package com.alroy.pointify

import android.os.Build
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.core.AccountCopyBackup
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackup
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.core.validateProfileName
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val LocalNamedCursorSync = staticCompositionLocalOf<NamedCursorSync?> { null }

internal interface NamedProfileSyncDiagnostics {
    fun namedProfileStatusCode(error: Exception): String?
}

private enum class NamedProfileSyncPhase {
    LOCAL_STATE,
    BANK_READ,
    BANK_DECODE,
    LEGACY_READ,
    LEGACY_ENCODE,
    BANK_ENCODE,
    BANK_CREATE,
    CONCURRENT_BANK_READ,
    SELECTION_RESUME,
    PROFILE_SELECT,
    PROFILE_CREATE
}

private enum class NamedProfileSyncCode {
    ABORTED,
    ALREADY_EXISTS,
    CANCELLED,
    DATA_LOSS,
    DEADLINE_EXCEEDED,
    FAILED_PRECONDITION,
    INTERNAL,
    INVALID_ARGUMENT,
    NOT_FOUND,
    OUT_OF_RANGE,
    PERMISSION_DENIED,
    RESOURCE_EXHAUSTED,
    UNAUTHENTICATED,
    UNAVAILABLE,
    UNIMPLEMENTED,
    UNKNOWN,
    SIZE_LIMIT,
    REVISION_CONFLICT,
    NON_FIRESTORE
}

internal class NamedCursorSync(
    private val bound: PrivateCursorRemoteInventory,
    private val gateway: CloudBackupGateway,
    transport: NamedCursorCloudGateway,
    private val installed: PrivateCursorInstallationProfiles,
    private val images: LocalImages,
    private val scope: CoroutineScope,
    private val outbox: NamedCursorOutbox,
    private val networkAllowed: () -> Boolean
) {
    private val diagnostics = transport as? NamedProfileSyncDiagnostics
    private val repository = NamedCursorRepository(bound, transport, ::active)
    private val serial = Mutex()
    private val pendingUpdates = NamedCursorPendingUpdates { pending = it }
    private val replay = NamedCursorDrain(repository, outbox)
    private val choice = AtomicReference<PrivateCursorSelection?>()
    var profiles by mutableStateOf<List<NamedCursorProfile>?>(null)
        private set
    var selected by mutableStateOf<UUID?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var failureDetails by mutableStateOf<String?>(null)
        private set
    var pending by mutableStateOf(0)
        private set
    var pendingConflict by mutableStateOf(false)
        private set
    var queueFailed by mutableStateOf(false)
        private set
    var requiresEnrollment by mutableStateOf(false)
        private set

    fun active() = gateway.isCurrent(bound.session) &&
        gateway.privateCursorBinding(bound.session)?.account == bound.account

    fun allows(profile: UUID): Boolean = active() && choice.get()?.scope?.profileId == profile &&
        installed.matchesSelection(bound.account, profile) && active()

    suspend fun load() = serial.withLock {
        var phase = NamedProfileSyncPhase.LOCAL_STATE
        recoverOperation(onFailure = { error -> recordFailure(phase, error) }) {
            val remembered =
                withContext(Dispatchers.IO) { installed.rememberedScope(bound.account) }
            if (!active()) return@recoverOperation
            if (choice.get() == null && remembered != null) {
                choice.set(PrivateCursorSelection(remembered))
                selected = remembered.profileId
            }
            refreshPending(remembered)
            if (!networkAllowed()) return@recoverOperation
            phase = NamedProfileSyncPhase.BANK_READ
            val (revision, list) = repository.read { phase = NamedProfileSyncPhase.BANK_DECODE }
            if (!active()) return@recoverOperation
            profiles = list
            requiresEnrollment = revision == null && list.isEmpty() && remembered == null
            if (requiresEnrollment) initializeNewBank { phase = it }
            phase = NamedProfileSyncPhase.SELECTION_RESUME
            resumeKnownProfile(checkNotNull(profiles))
            failureDetails = null
            failed = false
        }
    }

    /** Retain fixed diagnostic categories only, never exception strings or account data. */
    private val recordFailure: (NamedProfileSyncPhase, Exception) -> Unit = { phase, error ->
        val status = diagnostics?.namedProfileStatusCode(error)
        val code = when (error) {
            is CloudBackupTooLargeException -> NamedProfileSyncCode.SIZE_LIMIT
            is NamedCursorRevisionConflict -> NamedProfileSyncCode.REVISION_CONFLICT
            else -> NamedProfileSyncCode.entries.firstOrNull { it.name == status }
                ?: NamedProfileSyncCode.NON_FIRESTORE
        }
        failureDetails = "${phase.name} / ${code.name}"
        Log.w("PointifyProfileSync", "phase=${phase.name} code=${code.name}")
        failed = true
    }

    /** Create the private account bank once; never turn an existing bank into a migration target. */
    private suspend fun initializeNewBank(reportPhase: (NamedProfileSyncPhase) -> Unit) {
        reportPhase(NamedProfileSyncPhase.LOCAL_STATE)
        check(requiresEnrollment && networkAllowed() && active())
        val id = withContext(Dispatchers.IO) { installed.defaultProfile(bound.account).profileId }
        val name = recoverOperation(onFailure = { "Device" }) {
            validateProfileName(Build.MODEL.trim().take(PointerLimits.MAX_NAME_LENGTH))
        }
        reportPhase(NamedProfileSyncPhase.LEGACY_READ)
        val legacy = gateway.review(bound.session)?.bytes
        reportPhase(NamedProfileSyncPhase.LEGACY_ENCODE)
        val initial = withContext(Dispatchers.IO) { legacy?.let(::encodeNamedLegacyMigration) }
        try {
            // The transaction and rules enforce a create-only revision and current account.
            createFrom(null, emptyList(), id, name, initial, reportPhase)
        } catch (_: NamedCursorRevisionConflict) {
            reportPhase(NamedProfileSyncPhase.CONCURRENT_BANK_READ)
            val (revision, concurrent) = repository.read()
            check(revision != null)
            profiles = concurrent
        }
        requiresEnrollment = false
    }

    /** Resume a verified selection, including an initialized profile after a lost response. */
    private suspend fun resumeKnownProfile(list: List<NamedCursorProfile>) {
        val current = choice.get()
        if (current != null) {
            if (list.any { it.id == current.scope.profileId }) awaitOutbox(current)
            return
        }
        val known = withContext(Dispatchers.IO) {
            installed.rememberedScope(bound.account, selection = false)
        }
        if (known != null && list.any { it.id == known.profileId }) {
            persistSelection(known.profileId, list)
        }
    }

    suspend fun select(id: UUID) = serial.withLock {
        recoverOperation(onFailure = { recordFailure(NamedProfileSyncPhase.PROFILE_SELECT, it) }) {
            val (_, list) = repository.read()
            persistSelection(id, list)
        }
    }

    suspend fun create(name: String) = serial.withLock {
        recoverOperation(onFailure = { recordFailure(NamedProfileSyncPhase.PROFILE_CREATE, it) }) {
            val (revision, list) = repository.read()
            check(revision != null && !requiresEnrollment)
            createFrom(revision, list, UUID.randomUUID(), validateProfileName(name))
        }
    }

    private suspend fun createFrom(
        revision: CloudBackupRevision?,
        list: List<NamedCursorProfile>,
        id: UUID,
        name: String,
        initial: ByteArray? = null,
        reportPhase: (NamedProfileSyncPhase) -> Unit = {}
    ) {
        val archive = initial ?: withContext(Dispatchers.IO) {
            encodeNamedArchive(StudioBackups.capture(StudioState())) { error("No images") }
        }
        val next = list + NamedCursorProfile(id, name, archive)
        reportPhase(NamedProfileSyncPhase.BANK_ENCODE)
        repository.write(revision, next, ::active) {
            reportPhase(NamedProfileSyncPhase.BANK_CREATE)
        }
        reportPhase(NamedProfileSyncPhase.SELECTION_RESUME)
        persistSelection(id, next)
    }

    val copyScope: (UUID) -> String = { accountDesignScope(bound.account, it.toString()) }

    val copySelection: (UUID) -> PrivateCursorSelection? = { profileId ->
        choice.get()?.takeIf { it.scope.profileId == profileId && active() && choice.get() === it }
    }

    val removeAccountMembers:
        suspend (PrivateCursorSelection, StudioBackupArchive, Set<String>) -> StudioBackupArchive? =
        { captured, expected, ids ->
            val profileId = captured.scope.profileId
            serial.withLock {
                val stillRunning = AtomicBoolean(true)
                fun authorized() = stillRunning.get() && networkAllowed() &&
                    choice.get() === captured && allows(profileId)
                if (!authorized() || !captured.memberSaves.begin(ids)) {
                    null
                } else {
                    try {
                        val observed = withContext(Dispatchers.IO) {
                            val result = NamedAccountMemberRemoval(
                                profileId,
                                { repository.read() },
                                { revision, list, check -> repository.write(revision, list, check) },
                                ::authorized,
                                { selectedIds ->
                                    outbox.pending(captured.scope).any { it.cursorId in selectedIds }
                                }
                            ).remove(expected, ids)
                            result?.singleOrNull { it.id == profileId }?.archive()?.let { result to it }
                        }
                        if (observed != null && authorized()) {
                            profiles = observed.first
                            observed.second
                        } else {
                            null
                        }
                    } finally {
                        stillRunning.set(false)
                        captured.memberSaves.finish(ids)
                    }
                }
            }
        }

    val backUpDeviceCopy: suspend (PrivateCursorSelection, AccountCopyBackup) -> Boolean = { captured, snapshot ->
        serial.withLock {
            val profileId = captured.scope.profileId
            fun authorized() = networkAllowed() && choice.get() === captured && allows(profileId)
            if (!authorized()) {
                false
            } else {
                val backup = DeviceCopyBackup(
                    repository,
                    outbox,
                    images,
                    captured.scope,
                    ::authorized
                )
                backup.save(snapshot)
            }
        }
    }

    /** Stage exactly what the original Save persisted before starting an independent network task. */
    fun captureSave(): (suspend (SavedPointer) -> Unit)? {
        val captured = choice.get()?.takeIf { active() } ?: return null
        val saveRevision = captured.memberSaves.capture()
        val baselineProfile = profiles?.singleOrNull { it.id == captured.scope.profileId }
        return { design ->
            recoverOperation(onFailure = { if (active()) queueFailed = true }) {
                serial.withLock {
                    fun current() = choice.get() === captured && allows(captured.scope.profileId) &&
                        captured.memberSaves.admits(design.id, saveRevision)
                    check(current())
                    pendingUpdates.update(::current) {
                        withContext(Dispatchers.IO) {
                            val baseline = namedCursorFingerprint(baselineProfile, design.id)
                            val bytes = packNamedCursor(design, images::exportBytes)
                            outbox.add(captured.scope, design.id, baseline, bytes, ::current)
                            outbox.pending(captured.scope).size
                        }
                    }
                    check(current())
                    queueFailed = false
                }
                if (networkAllowed()) scope.launch { load() }
            }
        }
    }

    private val refreshPending: suspend (PrivateCursorScope?) -> Unit = { scope ->
        pendingUpdates.update({ active() && choice.get()?.scope == scope }) {
            withContext(Dispatchers.IO) { scope?.let { outbox.pending(it).size } ?: 0 }
        }
    }

    private suspend fun awaitOutbox(captured: PrivateCursorSelection) {
        try {
            val result = replay.flush(captured.scope) {
                choice.get() === captured && allows(captured.scope.profileId)
            }
            if (active() && choice.get() === captured) {
                if (result.latest != null) profiles = result.latest
                pendingConflict = result.blocked
            }
        } finally {
            if (active() && choice.get() === captured) {
                refreshPending(captured.scope)
            }
        }
    }

    private suspend fun persistSelection(id: UUID, list: List<NamedCursorProfile>) {
        val target = bound.scope(id)
        val available = list.map { bound.scope(it.id) }.toSet()
        val saved = withContext(Dispatchers.IO) {
            active() && installed.rememberSelection(bound.account, target, available)
        }
        if (saved && active()) {
            profiles = list
            choice.set(PrivateCursorSelection(target))
            selected = target.profileId
            pendingConflict = false
            refreshPending(target)
            if (networkAllowed() && pending > 0) choice.get()?.let { awaitOutbox(it) }
            failureDetails = null
            failed = false
        }
    }
}

/** Serialize local outbox count reads and publication, never network or replay. */
internal class NamedCursorPendingUpdates(private val publish: (Int) -> Unit) {
    private val local = Mutex()

    suspend fun update(current: () -> Boolean, read: suspend () -> Int) = local.withLock {
        val count = read()
        if (current()) publish(count)
    }
}

private data class NamedCursorFlush(
    val blocked: Boolean,
    val latest: List<NamedCursorProfile>? = null
)

private class NamedCursorDrain(
    private val repository: NamedCursorRepository,
    private val outbox: NamedCursorOutbox
) {
    suspend fun flush(scope: PrivateCursorScope, authorized: () -> Boolean): NamedCursorFlush {
        val queued = withContext(Dispatchers.IO) { outbox.pending(scope) }
        var latest: List<NamedCursorProfile>? = null
        val blocked = mutableSetOf<String>()
        for (item in queued) {
            if (item.cursorId in blocked) continue
            val applied = applyWithOneRetry(scope, item, authorized)
            if (applied == null) {
                blocked += item.cursorId
            } else {
                latest = applied
                withContext(Dispatchers.IO) { if (authorized()) outbox.acknowledge(scope, item.id) }
            }
        }
        return NamedCursorFlush(blocked.isNotEmpty(), latest)
    }

    private suspend fun applyWithOneRetry(
        scope: PrivateCursorScope,
        item: PendingNamedCursor,
        authorized: () -> Boolean
    ): List<NamedCursorProfile>? = try {
        apply(scope, item, authorized)
    } catch (_: NamedCursorRevisionConflict) {
        apply(scope, item, authorized)
    }

    private suspend fun apply(
        scope: PrivateCursorScope,
        item: PendingNamedCursor,
        authorized: () -> Boolean
    ): List<NamedCursorProfile>? {
        if (!withContext(Dispatchers.IO) { authorized() }) return null
        val (revision, list) = repository.read()
        return list.singleOrNull { it.id == scope.profileId }?.let { target ->
            when (val plan = withContext(Dispatchers.IO) { prepareNamedReplay(target, item) }) {
                NamedCursorReplay.AlreadyPresent -> list
                NamedCursorReplay.ChangedRemotely -> null
                is NamedCursorReplay.Write -> list.map {
                    if (it.id ==
                        target.id
                    ) {
                        plan.profile
                    } else {
                        it
                    }
                }.also {
                    repository.write(revision, it, authorized)
                }
            }
        }
    }
}

private class DeviceCopyBackup(
    private val repository: NamedCursorRepository,
    private val outbox: NamedCursorOutbox,
    private val images: LocalImages,
    private val scope: PrivateCursorScope,
    private val authorized: () -> Boolean
) {
    private data class Witness(val local: String, val remote: String?)

    suspend fun save(copy: AccountCopyBackup): Boolean {
        val (revision, list) = repository.read()
        val profile = list.singleOrNull { it.id == scope.profileId }
        val witness = if (revision != null && profile != null) witness(profile, copy) else null
        val stillAuthorized = witness != null && authorized()
        return if (revision != null && profile != null && stillAuthorized) {
            saveAndReadBack(revision, list, profile, copy, checkNotNull(witness))
        } else {
            false
        }
    }

    private suspend fun witness(profile: NamedCursorProfile, copy: AccountCopyBackup): Witness? =
        withContext(Dispatchers.IO) {
            val id = copy.source.id
            val original = packNamedCursor(copy.source, copy.sourceImages::getValue)
            val source = digestNamedPayload(original)
            val local = digestNamedPayload(packNamedCursor(copy.current, images::exportBytes))
            val remote = namedCursorFingerprint(profile, id)
            Witness(local, remote).takeIf {
                outbox.pending(scope).none { pending -> pending.cursorId == id } &&
                    (remote == source || remote == local)
            }
        }

    private suspend fun saveAndReadBack(
        revision: CloudBackupRevision,
        list: List<NamedCursorProfile>,
        profile: NamedCursorProfile,
        copy: AccountCopyBackup,
        witness: Witness
    ): Boolean {
        if (witness.remote != witness.local) {
            val updated = withContext(Dispatchers.IO) {
                updateNamedCursor(profile, copy.current, images::exportBytes)
            }
            val next = list.map { if (it.id == scope.profileId) updated else it }
            repository.write(revision, next, authorized)
        }
        val (confirmedRevision, confirmed) = repository.read()
        return withContext(Dispatchers.IO) {
            val id = copy.source.id
            val actual = confirmed.singleOrNull { it.id == scope.profileId }
            authorized() && confirmedRevision != null &&
                outbox.pending(scope).none { it.cursorId == id } &&
                namedCursorFingerprint(actual, id) == witness.local
        }
    }
}

private class NamedCursorRepository(
    private val bound: PrivateCursorRemoteInventory,
    private val transport: NamedCursorCloudGateway,
    private val active: () -> Boolean
) {
    suspend fun read(
        onDecode: () -> Unit = {}
    ): Pair<CloudBackupRevision?, List<NamedCursorProfile>> {
        check(active())
        val remote = transport.reviewNamedProfiles(bound.session)
        if (remote != null) onDecode()
        val list =
            withContext(Dispatchers.IO) {
                remote?.let { NamedCursorBank.read(it.bytes, bound.account) }.orEmpty()
            }
        check(active())
        return remote?.revision to list
    }

    suspend fun write(
        revision: CloudBackupRevision?,
        list: List<NamedCursorProfile>,
        authorized: () -> Boolean,
        onWrite: () -> Unit = {}
    ) {
        val bytes = withContext(Dispatchers.IO) {
            check(authorized())
            NamedCursorBank.write(list, bound.account)
        }
        onWrite()
        transport.saveNamedProfiles(bound.session, revision, bytes, authorized)
    }
}

private fun PrivateCursorRemoteInventory.scope(id: UUID) =
    PrivateCursorScope(account.uid, account.createdAtMillis, id)

private fun PrivateCursorInstallationProfiles.matchesSelection(
    account: PrivateCursorAccount,
    id: UUID
): Boolean = recoverOperation(onFailure = { false }) {
    val scope = PrivateCursorScope(account.uid, account.createdAtMillis, id)
    restoreSelection(account, setOf(scope)) == scope
}

internal fun updateNamedCursor(
    profile: NamedCursorProfile,
    editorEntry: SavedPointer,
    imageBytes: (String) -> ByteArray
): NamedCursorProfile {
    val before = profile.archive.inputStream().use(StudioBackupFiles::read)
    val pointers = before.metadata.saved.filterNot { it.id == editorEntry.id } + editorEntry
    val newImage = editorEntry.design.imageId
    val bytes = newImage?.let(imageBytes)
    val prior = newImage?.let(before.images::get)
    if (bytes != null && prior != null) require(bytes.contentEquals(prior))
    val metadata = before.metadata.copy(
        version = StudioBackups.versionFor(pointers),
        saved = pointers,
        linkedImageIds = pointers.mapNotNull { it.design.imageId }.toSet()
    )
    return profile.copy(
        archive = encodeNamedArchive(metadata) { id ->
            if (id == newImage) checkNotNull(bytes) else before.images.getValue(id)
        }
    )
}

internal fun encodeNamedLegacyMigration(bytes: ByteArray): ByteArray {
    require(bytes.size in 1..MAX_CLOUD_BACKUP_BYTES)
    val old = bytes.inputStream().use(StudioBackupFiles::read)
    val cursorsOnly = StudioBackups.capture(StudioState(saved = old.metadata.saved))
    return encodeNamedArchive(cursorsOnly) { old.images.getValue(it) }
}

internal fun encodeNamedArchive(
    metadata: StudioBackup,
    imageBytes: (String) -> ByteArray
): ByteArray = ByteArrayOutputStream().also {
    StudioBackupFiles.write(it, metadata, imageBytes, MAX_CLOUD_BACKUP_BYTES) {
        CloudBackupTooLargeException()
    }
}.toByteArray()

internal fun NamedCursorProfile.archive(): StudioBackupArchive =
    archive.inputStream().use(StudioBackupFiles::read)

@Composable
internal fun NamedCursorSyncHost(
    images: LocalImages,
    online: Boolean = true,
    content: @Composable () -> Unit
) {
    val gateway = LocalCloudBackupGateway.current
    val transport = LocalNamedCursorCloudGateway.current
    if (gateway == null || transport == null) {
        content()
        return
    }
    val identity by gateway.session.collectAsStateWithLifecycle()
    val bound = identity?.let(gateway::privateCursorBinding)
    val context = LocalContext.current.applicationContext
    val installed = remember(context) { PrivateCursorInstallationProfiles(context) }
    val outbox = remember(context) { NamedCursorOutbox(context) }
    val usableNetwork = rememberUpdatedState(online)
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sync =
        remember(gateway, transport, identity, bound?.account, installed, images, scope, outbox) {
            bound?.let {
                NamedCursorSync(it, gateway, transport, installed, images, scope, outbox) {
                    usableNetwork.value
                }
            }
        }
    LaunchedEffect(sync, lifecycle, online) {
        if (sync != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { sync.load() }
    }
    CompositionLocalProvider(
        LocalNamedCursorSync provides sync?.takeIf {
            it.active()
        },
        content = content
    )
}
