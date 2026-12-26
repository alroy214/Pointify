package com.alroy.pointify

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alroy.pointify.community.LocalPublicationLink
import com.alroy.pointify.community.OwnPublication
import com.alroy.pointify.community.OwnPublicationsController
import com.alroy.pointify.community.PublicationOutcome
import com.alroy.pointify.community.PublicationStatus
import com.alroy.pointify.core.SavedPointer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

private const val LINK_PREFS = "owned_publication_links"
private val publicationPendingLock = Any()
private fun linkKey(uid: String, localId: String) = "$uid:$localId"

internal fun savePublishedLibraryLink(
    context: Context,
    uid: String,
    localId: String,
    revision: String,
    publication: PublicationOutcome.Published
) {
    val incarnation = publication.incarnation ?: return
    val link = JSONObject()
        .put("revision", revision)
        .put("id", publication.id)
        .put("incarnation", incarnation)
    context.getSharedPreferences(LINK_PREFS, Context.MODE_PRIVATE)
        .edit().putString(linkKey(uid, localId), link.toString()).apply()
}

@Composable
internal fun linkedLibraryLabels(
    state: NativeHostState,
    profiles: List<SavedPointer>
): Map<String, Int> {
    val owner = state.owner
    val account = owner?.account?.state?.collectAsStateWithLifecycle()?.value
    val uid = if (account != null && !account.busy) owner?.expertSubmissionOwner() else null
    val controller = state.controllers?.ownPublications
    val labels = if (uid != null && controller != null) {
        val reachable = rememberValidatedNetwork(LocalContext.current)
        LinkedLibraryLabelsForOwner(uid, state, profiles, controller, reachable)
    } else {
        emptyMap()
    }
    return labels + profiles.mapNotNull { profile ->
        val phase = state.studioShares.phase(uid, profile) ?: return@mapNotNull null
        if (profile.id in labels && phase != StudioSharePhase.Publishing) return@mapNotNull null
        profile.id to phase.label
    }.toMap()
}

@Composable
private fun LinkedLibraryLabelsForOwner(
    uid: String,
    state: NativeHostState,
    profiles: List<SavedPointer>,
    controller: OwnPublicationsController,
    reachable: Boolean
): Map<String, Int> {
    val context = LocalContext.current
    var verified by remember(context, uid) {
        mutableStateOf(emptyMap<String, SavedPointer>() to emptyMap<String, LocalPublicationLink>())
    }
    val linkRevision = state.libraryLinkRevision
    LaunchedEffect(context, uid, profiles, linkRevision) {
        verified = withContext(Dispatchers.IO) {
            profiles.associateBy { it.id } to readLinks(context, uid, profiles, state.bridge)
        }
    }
    val snapshot by controller.state.collectAsStateWithLifecycle()
    val links = verified.second
    var hasConnected by remember(uid, controller) { mutableStateOf(false) }
    var wasReachable by remember(uid, controller) { mutableStateOf(false) }
    LaunchedEffect(uid, controller, reachable, links.isNotEmpty(), state.librarySurfaceVisible) {
        if (!reachable) wasReachable = false
        if (state.librarySurfaceVisible && reachable && links.isNotEmpty()) {
            if (hasConnected && !wasReachable) {
                controller.publicationsChanged()
            } else {
                controller.ensureLoaded()
            }
            hasConnected = true
            wasReachable = true
        }
    }
    // The existing exact publication callbacks reconcile the controller after a mutation.
    // Keep unchanged local labels while that read is pending; never show another owner or old revision.
    val currentProfiles = profiles.associateBy { it.id }
    val matching = links.filterKeys { localId ->
        currentProfiles[localId]?.let { it == verified.first[localId] } == true
    }
    val ready = reachable && snapshot.loaded && snapshot.failure == null
    return if (ready) publicationLabels(matching, snapshot.items) else emptyMap()
}

private fun publicationLabels(
    links: Map<String, LocalPublicationLink>,
    rows: List<OwnPublication>
): Map<String, Int> {
    val byId = rows.associateBy { it.id }
    return links.mapNotNull { (localId, link) ->
        val row = byId[link.id] ?: return@mapNotNull null
        val label = when (link.statusOf(row, link.revision)) {
            PublicationStatus.PUBLISHED -> R.string.library_community_published
            PublicationStatus.HIDDEN -> R.string.library_community_hidden
            else -> null
        }
        label?.let { localId to it }
    }.toMap()
}

internal fun readLinks(
    context: Context,
    uid: String,
    profiles: List<SavedPointer>,
    bridge: NativeCommunityStudioBridge
): Map<String, LocalPublicationLink> {
    val prefs = context.getSharedPreferences(LINK_PREFS, Context.MODE_PRIVATE)
    return profiles.filter { it.canPublishFromStudio }.mapNotNull { profile ->
        val raw = prefs.getString(linkKey(uid, profile.id), null) ?: return@mapNotNull null
        val link = decodeLink(raw) ?: return@mapNotNull null
        (profile.id to link).takeIf { link.revision == "studio:" + bridge.sourceRevision(profile) }
    }.toMap()
}

internal fun readStoredPublicationLink(
    context: Context,
    uid: String,
    localId: String
): StoredPublicationLink {
    val raw = context.getSharedPreferences(LINK_PREFS, Context.MODE_PRIVATE)
        .getString(linkKey(uid, localId), null)
    return when {
        raw == null -> StoredPublicationLink.Missing
        raw == "pending" -> StoredPublicationLink.Pending
        else -> decodeLink(raw)?.let { StoredPublicationLink.Known(it) }
            ?: StoredPublicationLink.Unverifiable
    }
}

internal fun markStudioPublicationPending(context: Context, uid: String, localId: String) {
    // Check and reserve atomically by stable saved ID before any possible network mutation.
    synchronized(publicationPendingLock) {
        val prefs = context.getSharedPreferences(LINK_PREFS, Context.MODE_PRIVATE)
        val key = linkKey(uid, localId)
        check(!prefs.contains(key)) { "Verify the existing publication first" }
        check(prefs.edit().putString(key, "pending").commit())
    }
}

internal fun hasStoredPublicationLink(context: Context, uid: String, localId: String): Boolean =
    readStoredPublicationLink(context, uid, localId) != StoredPublicationLink.Missing

private fun decodeLink(raw: String): LocalPublicationLink? = try {
    val json = JSONObject(raw)
    LocalPublicationLink(
        json.getString("id"),
        json.getString("incarnation"),
        json.getString("revision")
    )
} catch (_: JSONException) {
    null
}

@Composable
internal fun rememberValidatedNetwork(context: Context): Boolean {
    val manager = remember(context) { context.getSystemService(ConnectivityManager::class.java) }
    var validated by remember(manager) { mutableStateOf(false) }
    DisposableEffect(manager) {
        fun refresh() {
            val active = manager?.activeNetwork
            val capabilities = active?.let { manager?.getNetworkCapabilities(it) }
            validated =
                capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                refresh()
        }
        manager?.registerDefaultNetworkCallback(callback)
        refresh()
        onDispose { manager?.unregisterNetworkCallback(callback) }
    }
    return validated
}
