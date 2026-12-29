package com.nuvio.tv.data.enhanced

import com.nuvio.tv.core.tracking.LibraryMembershipLookup
import com.nuvio.tv.core.tracking.TrackingLibraryProvider
import com.nuvio.tv.core.tracking.TrackingLibrarySorter
import com.nuvio.tv.core.tracking.TrackingListManager
import com.nuvio.tv.core.tracking.TrackingMembershipRemovalConfirmation
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.domain.model.ListMembershipSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** Shows the lists of a [RemoteTracker] as a library source of this app. */
class EnhancedTrackingLibraryProvider(
    private val tracker: RemoteTracker,
    private val activeProfileId: StateFlow<Int>
) : TrackingLibraryProvider {
    private val remote = tracker.remoteLibrary
    private val listKeyPrefix = "${tracker.providerId.storageId}:"

    override val providerId = tracker.providerId
    override val listManager: TrackingListManager? = remote.listManager
    override val listSorter: TrackingLibrarySorter? = remote.listSorter
    override val isAuthenticated: Flow<Boolean> = tracker.isAuthenticated
    override val isRefreshing: Flow<Boolean> = observe { remote.snapshot().isLoading }
    override val items: Flow<List<LibraryEntry>> = observe {
        remote.snapshot().items
            // One title can sit in several lists; the app wants one entry that names them all.
            .groupBy(::libraryDisplayItemKey)
            .map { (_, copies) ->
                copies.first().toLibraryEntry(
                    listKeys = copies.flatMapTo(linkedSetOf()) { it.listKeys },
                    listRanks = copies.fold(emptyMap<String, Int>()) { ranks, copy -> ranks + copy.listRanks }
                )
            }
    }
    override val tabs: Flow<List<LibraryListTab>> = observe {
        remote.snapshot().tabs.map(RemoteLibraryTab::toLibraryListTab)
    }

    override fun recognizesListKey(key: String): Boolean = key.startsWith(listKeyPrefix)

    override fun observeMembership(itemId: String, itemType: String): Flow<Set<String>> {
        val item = RemoteLibraryItem(id = itemId, type = itemType, name = "", savedAtEpochMs = 0L)
        return observe { remote.membership(item).filterValues { it }.keys.toSet() }
    }

    override fun observeMembershipLookup(): Flow<LibraryMembershipLookup> = remote.changes
        .onStart { load() }
        .map { LibraryMembershipLookup { itemId, itemType -> remote.contains(itemId, itemType) } }

    override fun toggledDefaultMembership(currentMembership: Map<String, Boolean>): Map<String, Boolean> =
        remote.toggledDefaultMembership(currentMembership)

    override suspend fun getMembershipSnapshot(item: LibraryEntryInput): ListMembershipSnapshot {
        load()
        return ListMembershipSnapshot(remote.membership(item.toRemoteItem()))
    }

    override suspend fun membershipRemovalConfirmation(
        item: LibraryEntryInput,
        changes: ListMembershipChanges
    ): TrackingMembershipRemovalConfirmation? =
        remote.membershipRemovalConfirmation(item.toRemoteItem(), changes.desiredMembership)

    override suspend fun applyMembershipChanges(
        item: LibraryEntryInput,
        changes: ListMembershipChanges,
        destructiveRemovalConfirmed: Boolean
    ) {
        remote.applyMembership(
            profileId = activeProfileId.value,
            item = item.toRemoteItem(),
            desiredMembership = changes.desiredMembership,
            destructiveRemovalConfirmed = destructiveRemovalConfirmed
        )
    }

    override suspend fun refresh(intent: TrackingRefreshIntent) = remote.refresh(intent)

    private fun load() {
        remote.ensureLoaded()
        remote.prepare()
    }

    private fun <T> observe(read: suspend () -> T): Flow<T> = remote.changes
        .onStart { load() }
        .map { read() }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
}

private fun RemoteLibraryItem.toLibraryEntry(listKeys: Set<String>, listRanks: Map<String, Int>) = LibraryEntry(
    id = id,
    type = type,
    name = name,
    poster = poster,
    posterShape = posterShape,
    background = banner,
    logo = logo,
    description = description,
    releaseInfo = releaseInfo,
    imdbRating = imdbRating?.toFloatOrNull(),
    genres = genres,
    addonBaseUrl = null,
    listKeys = listKeys,
    listRanks = listRanks,
    listedAt = savedAtEpochMs,
    imdbId = imdbId,
    tmdbId = tmdbId,
    mediaCategory = mediaCategory,
    rawPosterUrl = rawPosterUrl,
    trackingProviderId = trackingProviderId,
    trackingProviderItemId = trackingProviderItemId,
    trackingSourceUrl = trackingSourceUrl
)

private fun RemoteLibraryTab.toLibraryListTab() = LibraryListTab(
    key = key,
    title = title,
    type = when (kind) {
        RemoteLibraryTabKind.WATCHLIST -> LibraryListTab.Type.WATCHLIST
        RemoteLibraryTabKind.PERSONAL -> LibraryListTab.Type.PERSONAL
        RemoteLibraryTabKind.STATUS -> LibraryListTab.Type.STATUS
        RemoteLibraryTabKind.EXTERNAL -> LibraryListTab.Type.EXTERNAL
    },
    description = description,
    privacy = privacy,
    trackingProviderId = providerId?.storageId,
    selectionGroup = selectionGroup,
    supportedContentTypes = supportedContentTypes,
    isMembershipDestination = isMembershipDestination,
    status = status
)

private fun LibraryEntryInput.toRemoteItem() = RemoteLibraryItem(
    id = itemId,
    type = itemType,
    name = title,
    poster = poster,
    banner = background,
    logo = logo,
    description = description,
    releaseInfo = releaseInfo ?: year?.toString(),
    imdbRating = imdbRating?.toString(),
    genres = genres,
    posterShape = posterShape,
    imdbId = imdbId,
    tmdbId = tmdbId,
    savedAtEpochMs = 0L
)
