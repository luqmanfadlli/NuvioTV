package com.nuvio.tv.data.enhanced

import com.nuvio.tv.core.tracking.TRACKING_COMPLETION_BAR_PERCENT
import com.nuvio.tv.core.tracking.TrackingCapability
import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingHistoryWriter
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingMutationResult
import com.nuvio.tv.core.tracking.TrackingProvider
import com.nuvio.tv.core.tracking.TrackingProviderDescriptor
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import com.nuvio.tv.core.tracking.TrackingScrobbler
import kotlinx.coroutines.flow.StateFlow

/** Registers a [RemoteTracker] as a tracking provider of this app. */
class EnhancedTrackingProvider(
    tracker: RemoteTracker,
    activeProfileId: StateFlow<Int>
) : TrackingProvider {
    override val descriptor = TrackingProviderDescriptor(
        id = tracker.providerId,
        displayName = tracker.displayName,
        capabilities = setOf(
            TrackingCapability.AUTHENTICATION,
            TrackingCapability.LIBRARY_READ,
            TrackingCapability.LIBRARY_WRITE,
            TrackingCapability.WATCHED_READ,
            TrackingCapability.WATCHED_WRITE,
            TrackingCapability.PROGRESS_READ,
            TrackingCapability.PROGRESS_WRITE,
            TrackingCapability.SCROBBLE,
            TrackingCapability.RATINGS
        )
    )
    override val isAuthenticated = tracker.isAuthenticated
    override val scrobbler: TrackingScrobbler = EnhancedTrackingScrobbler(tracker, activeProfileId)
}

private class EnhancedTrackingScrobbler(
    private val tracker: RemoteTracker,
    private val activeProfileId: StateFlow<Int>
) : TrackingScrobbler {
    override val providerId = tracker.providerId

    /** One playback can end more than once when it is interrupted near its end; it is one watch. */
    @Volatile
    private var lastCompletedPlaybackId = 0L

    override suspend fun scrobble(action: TrackingScrobbleAction, event: TrackingScrobbleEvent) {
        if (!tracker.isAuthenticated.value) return
        val completes = action == TrackingScrobbleAction.STOP &&
            event.progressPercent >= TRACKING_COMPLETION_BAR_PERCENT &&
            event.playbackId != 0L
        if (completes && event.playbackId == lastCompletedPlaybackId) return
        tracker.remoteScrobbler.scrobble(activeProfileId.value, action, event)
        if (completes) lastCompletedPlaybackId = event.playbackId
    }
}

class EnhancedTrackingHistoryWriter(private val tracker: RemoteTracker) : TrackingHistoryWriter {
    override val providerId = tracker.providerId

    override suspend fun addToHistory(
        profileId: Int,
        items: Collection<TrackingHistoryItem>
    ): TrackingMutationResult {
        // A mark without an episode would mark every episode of the show watched.
        val marks = items.filterNot(TrackingHistoryItem::isWholeSeriesMark)
        if (marks.isEmpty() || !tracker.isAuthenticated.value) return TrackingMutationResult(0)
        return tracker.remoteHistory.addToHistory(profileId, marks)
    }

    override suspend fun removeFromHistory(
        profileId: Int,
        items: Collection<TrackingMediaReference>
    ): TrackingMutationResult {
        if (items.isEmpty() || !tracker.isAuthenticated.value) return TrackingMutationResult(0)
        return tracker.remoteHistory.removeFromHistory(profileId, items)
    }
}
