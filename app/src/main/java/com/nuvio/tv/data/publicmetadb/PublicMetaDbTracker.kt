package com.nuvio.tv.data.publicmetadb

import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.core.tracking.TrackingListManagementCapabilities
import com.nuvio.tv.core.tracking.TrackingListManager
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.core.tracking.buildTrackingMediaReference
import com.nuvio.tv.core.tracking.parseTrackingExternalIds
import com.nuvio.tv.data.enhanced.AnimeIdMapper
import com.nuvio.tv.data.enhanced.HttpMethod
import com.nuvio.tv.data.enhanced.RemoteLibrary
import com.nuvio.tv.data.enhanced.RemoteLibraryItem
import com.nuvio.tv.data.enhanced.RemoteLibrarySnapshot
import com.nuvio.tv.data.enhanced.RemoteMembershipResolution
import com.nuvio.tv.data.enhanced.RemoteProgress
import com.nuvio.tv.data.enhanced.RemoteProgressEntry
import com.nuvio.tv.data.enhanced.RemoteProgressSnapshot
import com.nuvio.tv.data.enhanced.RemoteTracker
import com.nuvio.tv.data.enhanced.TrackerHttpClient
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.domain.model.LibraryListPrivacy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PublicMetaDbTracker(
    val store: PublicMetaDbAuthStore,
    storage: PublicMetaDbSyncStorage,
    http: TrackerHttpClient,
    animeIds: AnimeIdMapper,
    tmdb: TmdbService,
    tmdbApiKey: String,
    activeProfileId: StateFlow<Int>,
    private val coroutineScope: CoroutineScope,
) : RemoteTracker {
    override val providerId = TrackingProviderId.PUBLICMETADB
    override val displayName = "PublicMetaDB"
    private val api = PublicMetaDbApiClient(store, http)
    private val sync = PublicMetaDbSyncRepository(storage, store, api, activeProfileId, coroutineScope, http, tmdbApiKey)
    private val resolver = PublicMetaDbIdResolver(api, sync, animeIds, tmdb)
    private val writes = PublicMetaDbTrackingWrites(sync, api, resolver)
    override val remoteProgress =
        PublicMetaDbTrackingProgressProvider(sync, writes, store, activeProfileId, coroutineScope, ::ensureLoaded)
    override val remoteLibrary = PublicMetaDbTrackingLibraryProvider(sync, api, writes, ::ensureLoaded)
    override val remoteRatings = PublicMetaDbRatingsProvider(sync, api, writes, animeIds)
    override val remoteScrobbler = writes
    override val remoteHistory = writes
    val authState: StateFlow<PublicMetaDbAuthState> = store.state
    override val isAuthenticated: StateFlow<Boolean> = combine(store.state, activeProfileId) { state, profileId ->
        state.isAuthenticated && state.scope.profileId == profileId
    }.stateIn(coroutineScope, SharingStarted.Eagerly, store.state.value.isAuthenticated && store.scope().profileId == activeProfileId.value)

    suspend fun connect(apiKey: String): Boolean {
        ensureLoaded()
        val scope = store.scope()
        val key = apiKey.trim()
        if (key.isEmpty()) {
            store.setError(PublicMetaDbAuthError.MISSING_KEY, scope)
            return false
        }
        store.setBusy(true, scope)
        try {
            val result = api.verify(key)
            if (!store.isCurrent(scope)) return false
            val error = when (result) {
                PublicMetaDbKeyCheck.VALID -> null
                PublicMetaDbKeyCheck.INVALID -> PublicMetaDbAuthError.INVALID_KEY
                PublicMetaDbKeyCheck.RATE_LIMITED -> PublicMetaDbAuthError.RATE_LIMITED
                PublicMetaDbKeyCheck.BLOCKED -> PublicMetaDbAuthError.BLOCKED
                PublicMetaDbKeyCheck.FAILED -> PublicMetaDbAuthError.REQUEST_FAILED
            }
            if (error != null) {
                store.setError(error, scope)
                return false
            }
            if (!store.authorize(key, System.currentTimeMillis(), scope)) return false
            sync.refreshAsync(TrackingRefreshIntent.INVALIDATED)
            return true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            store.setError(PublicMetaDbAuthError.REQUEST_FAILED, scope)
            return false
        } finally {
            store.setBusy(false, store.scope())
        }
    }

    fun clearError() {
        store.setError(null, store.scope())
    }

    fun disconnect() {
        store.clearAuth(store.scope())
        resolver.clear()
    }

    fun syncNow() {
        coroutineScope.launch {
            try {
                sync.refresh(TrackingRefreshIntent.USER_INITIATED)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
    }

    private fun ensureLoaded() = Unit
}

class PublicMetaDbTrackingProgressProvider(
    private val sync: PublicMetaDbSyncRepository,
    private val writes: PublicMetaDbTrackingWrites,
    auth: PublicMetaDbAuthStore,
    activeProfile: StateFlow<Int>,
    private val coroutineScope: CoroutineScope,
    private val ensureAccountLoaded: () -> Unit,
) : RemoteProgress {
    override val providerId = TrackingProviderId.PUBLICMETADB
    override val changes = combine(sync.projectionState, sync.localPlayback, auth.state, activeProfile) { _, _, _, _ -> Unit }

    override fun showIdSiblings(): Map<String, Set<String>> = sync.currentProjection().showIdSiblings

    override fun continueWatchingCutoffEpochMs(daysCap: Int, nowEpochMs: Long): Long? {
        if (daysCap == TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL) return null
        return nowEpochMs - daysCap.toLong() * MILLIS_PER_DAY
    }

    override fun ensureLoaded() = ensureAccountLoaded()

    override suspend fun refresh(intent: TrackingRefreshIntent) {
        ensureAccountLoaded()
        sync.refresh(intent)
    }

    override fun watchedItems() = sync.currentProjection().watchedItems

    override fun watchedKeys() = sync.currentProjection().watchedKeys

    override fun tracks(contentId: String): Boolean =
        parseTrackingExternalIds(contentId).let { it.imdb != null || it.tmdb != null || it.tvdb != null }

    override fun snapshot(): RemoteProgressSnapshot {
        val projection = sync.currentProjection()
        val state = sync.state.value.takeIf { it.scope == runCatching { sync.currentScope() }.getOrNull() }
        return RemoteProgressSnapshot(
            entries = projection.progressEntries(sync.currentLocalPlayback()),
            hasLoadedRemoteProgress = state?.hasLoaded == true,
            errorMessage = state?.error?.let(::publicMetaDbSyncErrorMessage),
        )
    }

    override suspend fun removeProgress(entries: Collection<RemoteProgressEntry>) {
        if (entries.isEmpty()) return
        val scope = sync.currentScope()
        val points = removeLocally(scope, entries)
        points.forEach { point ->
            try {
                writes.deleteResumeById(scope, point)
            } catch (error: CancellationException) {
                throw error
            } catch (error: PublicMetaDbAuthException) {
                throw error
            } catch (_: Exception) {
            }
        }
    }

    override fun applyOptimisticProgress(entry: RemoteProgressEntry) {
        if (entry.source.startsWith("publicmetadb")) return
        val scope = runCatching { sync.currentScope() }.getOrNull() ?: return
        val local = entry.copy(source = PUBLICMETADB_SOURCE_LOCAL)
        coroutineScope.launch {
            try {
                sync.upsertLocalPlayback(scope, local)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun removeLocally(
        scope: PublicMetaDbAuthScope,
        entries: Collection<RemoteProgressEntry>,
    ): List<PublicMetaDbResumePoint> {
        sync.removeLocalPlayback(scope, entries)
        val projection = sync.currentProjection()
        val points = entries.mapNotNull { entry -> projection.resumeFor(entry) }.distinct()
        points.forEach { point -> sync.applyResume(scope, null) { it == point } }
        val dismissed = entries
            .filter { it.source == PUBLICMETADB_SOURCE_PROGRESS }
            .mapNotNull { entry ->
                projection.resolve(entry.parentMetaId, "series")?.let { ref -> publicMetaDbShowKey(ref.tmdbId) to entry.lastUpdatedEpochMs }
            }
            .toMap()
        sync.dismiss(scope, dismissed)
        return points
    }

    private companion object {
        const val MILLIS_PER_DAY = 24L * 60L * 60L * 1_000L
    }
}

class PublicMetaDbTrackingLibraryProvider(
    private val sync: PublicMetaDbSyncRepository,
    private val api: PublicMetaDbApiClient,
    private val writes: PublicMetaDbTrackingWrites,
    private val ensureAccountLoaded: () -> Unit,
) : RemoteLibrary {
    override val providerId = TrackingProviderId.PUBLICMETADB
    override val changes: Flow<Unit> = combine(sync.projectionState, sync.state) { _, _ -> Unit }
    override val listManager: TrackingListManager = PublicMetaDbListManager(sync, api)

    override fun ensureLoaded() = ensureAccountLoaded()

    override fun prepare() {
        sync.refreshAsync(TrackingRefreshIntent.AUTOMATIC)
    }

    override suspend fun refresh(intent: TrackingRefreshIntent) = sync.refresh(intent)

    override fun snapshot(): RemoteLibrarySnapshot {
        val projection = sync.currentProjection()
        val state = sync.state.value.takeIf { it.scope == runCatching { sync.currentScope() }.getOrNull() }
        return RemoteLibrarySnapshot(
            items = projection.libraryItems,
            sections = projection.librarySections,
            tabs = projection.tabs,
            hasLoaded = state?.hasLoaded == true,
            isLoading = state?.isLoading == true,
            errorMessage = state?.error?.let(::publicMetaDbSyncErrorMessage),
        )
    }

    override fun contains(contentId: String, contentType: String?): Boolean {
        val projection = sync.currentProjection()
        val ref = projection.resolve(contentId, contentType) ?: return false
        return projection.membershipKeys(ref).isNotEmpty()
    }

    override fun find(contentId: String): RemoteLibraryItem? = sync.currentProjection().libraryItem(contentId)

    override suspend fun membership(item: RemoteLibraryItem): Map<String, Boolean> {
        val projection = sync.currentProjection()
        val ref = projection.resolve(item.id, item.type)
            ?: item.tmdbId?.let { PublicMetaDbTitleRef(normalizePublicMetaDbMediaType(item.type), it.toLong()) }
        val keys = ref?.let(projection::membershipKeys).orEmpty()
        return projection.tabs.associate { tab -> tab.key to (tab.key in keys) }
    }

    override fun toggledDefaultMembership(currentMembership: Map<String, Boolean>): Map<String, Boolean> {
        val key = sync.currentProjection().watchlistKey
        return currentMembership.toMutableMap().apply {
            this[key] = currentMembership[key] != true
        }
    }

    override suspend fun applyMembership(
        profileId: Int,
        item: RemoteLibraryItem,
        desiredMembership: Map<String, Boolean>,
        destructiveRemovalConfirmed: Boolean,
    ): RemoteMembershipResolution? {
        val scope = sync.currentScope()
        if (scope.profileId != profileId) throw CancellationException("PublicMetaDB profile changed")
        val target = target(item) ?: throw IllegalStateException("This title could not be found on PublicMetaDB")
        val projection = sync.currentProjection()
        val currentKeys = projection.membershipKeys(target.ref)
        desiredMembership.forEach { (key, desired) ->
            val isMember = key in currentKeys
            when {
                desired && !isMember -> {
                    val listId = publicMetaDbListId(key)
                        ?: if (key == PUBLICMETADB_PENDING_WATCHLIST_KEY) writes.ensureWatchlist(scope).id else null
                    if (listId != null) writes.addToList(scope, listId, target)
                }
                !desired && isMember -> publicMetaDbListId(key)?.let { listId -> writes.removeFromList(scope, listId, target) }
            }
        }
        sync.refreshAsync(TrackingRefreshIntent.INVALIDATED)
        return null
    }

    private suspend fun target(item: RemoteLibraryItem): PublicMetaDbTarget? {
        val projection = sync.currentProjection()
        val ref = projection.resolve(item.id, item.type)
            ?: item.tmdbId?.let { PublicMetaDbTitleRef(normalizePublicMetaDbMediaType(item.type), it.toLong()) }
        if (ref != null) {
            val media = projection.mediaFor(ref)
            return PublicMetaDbTarget(
                tmdbId = ref.tmdbId,
                isMovie = ref.isMovie,
                imdb = media.imdb ?: item.imdbId?.takeIf { it.startsWith("tt", ignoreCase = true) },
                title = media.title ?: item.name,
                year = media.year ?: item.releaseInfo?.take(4)?.toIntOrNull(),
            )
        }
        return writes.resolve(
            buildTrackingMediaReference(
                contentType = if (publicMetaDbTypeMatches(PublicMetaDbMediaType.MOVIE, item.type)) "movie" else "series",
                parentMetaId = item.imdbId?.takeIf { it.startsWith("tt", ignoreCase = true) } ?: item.id,
                title = item.name,
                releaseInfo = item.releaseInfo,
            ),
        )?.copy(season = null, episode = null)
    }
}

class PublicMetaDbListManager(
    private val sync: PublicMetaDbSyncRepository,
    private val api: PublicMetaDbApiClient,
) : TrackingListManager {
    override val capabilities = TrackingListManagementCapabilities(
        privacyOptions = listOf(LibraryListPrivacy.PRIVATE, LibraryListPrivacy.PUBLIC),
        supportsDescription = true,
    )

    override suspend fun createList(name: String, description: String?, privacy: LibraryListPrivacy) {
        val scope = sync.currentScope()
        val response = api.post(
            scope,
            "/api/external/lists",
            buildJsonObject {
                put("name", name.trim())
                put("description", description?.trim().orEmpty())
                put("is_public", privacy == LibraryListPrivacy.PUBLIC)
                put("type", PublicMetaDbListType.CUSTOM)
            },
        )
        response.itemId()?.let { id ->
            sync.applyLists(scope) { lists ->
                lists.filterNot { it.id == id } + PublicMetaDbList(
                    id = id,
                    name = name.trim(),
                    description = description?.trim()?.takeIf(String::isNotEmpty),
                    isPublic = privacy == LibraryListPrivacy.PUBLIC,
                )
            }
        }
        sync.refresh(TrackingRefreshIntent.INVALIDATED)
    }

    override suspend fun updateList(key: String, name: String, description: String?, privacy: LibraryListPrivacy) {
        val scope = sync.currentScope()
        val listId = publicMetaDbListId(key) ?: throw IllegalArgumentException("This list is no longer available")
        val body = buildJsonObject {
            put("name", name.trim())
            put("description", description?.trim().orEmpty())
            put("is_public", privacy == LibraryListPrivacy.PUBLIC)
        }
        val path = "/api/external/lists/${PublicMetaDbApiClient.pathSegment(listId)}"
        val response = api.request(scope, HttpMethod.Patch, path, body, allowNotFound = true)
        if (response.status == 404) api.request(scope, HttpMethod.Put, path, body)
        sync.applyLists(scope) { lists ->
            lists.map { list ->
                if (list.id == listId) {
                    list.copy(
                        name = name.trim(),
                        description = description?.trim()?.takeIf(String::isNotEmpty),
                        isPublic = privacy == LibraryListPrivacy.PUBLIC,
                    )
                } else {
                    list
                }
            }
        }
        sync.refresh(TrackingRefreshIntent.INVALIDATED)
    }

    override suspend fun deleteList(key: String) {
        val scope = sync.currentScope()
        val listId = publicMetaDbListId(key) ?: throw IllegalArgumentException("This list is no longer available")
        val list = sync.currentProjection().lists.firstOrNull { it.id == listId }
        require(list?.type != PublicMetaDbListType.WATCHLIST) { "Your PublicMetaDB watchlist cannot be deleted" }
        api.delete(scope, "/api/external/lists/${PublicMetaDbApiClient.pathSegment(listId)}")
        sync.applyLists(scope) { lists -> lists.filterNot { it.id == listId } }
        sync.refresh(TrackingRefreshIntent.INVALIDATED)
    }
}
