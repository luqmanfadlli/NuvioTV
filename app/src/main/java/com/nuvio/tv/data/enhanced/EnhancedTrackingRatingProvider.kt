package com.nuvio.tv.data.enhanced

import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingMutationResult
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRatingProvider
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Rates on a [RemoteTracker].
 *
 * The app reads a rating without suspending, while a tracker may have to look an anime up before it
 * knows which title or episode of its own is meant. Until that is known the item is read as it is,
 * and [changes] tells the app to read it again.
 */
class EnhancedTrackingRatingProvider(
    private val tracker: RemoteTracker,
    ratingSource: StateFlow<TrackingProviderId?>,
    private val activeProfileId: StateFlow<Int>,
    private val scope: CoroutineScope
) : TrackingRatingProvider {
    private val remote = tracker.remoteRatings
    private val records = MutableStateFlow<List<RemoteRatingRecord>>(emptyList())
    private val normalized = MutableStateFlow<Map<RemoteRatingTarget, RemoteRatingTarget>>(emptyMap())
    private val normalizing = ConcurrentHashMap.newKeySet<RemoteRatingTarget>()

    override val providerId = tracker.providerId
    override val changes: Flow<Any?> = combine(records, normalized, tracker.remoteLibrary.changes) { _, _, _ -> Any() }

    init {
        scope.launch {
            combine(ratingSource, tracker.isAuthenticated, tracker.remoteLibrary.changes) { source, authenticated, _ ->
                authenticated && source == providerId
            }.collectLatest { active -> records.value = if (active) fetchRatings() else emptyList() }
        }
    }

    override fun supports(media: TrackingMediaReference): Boolean = remote.canRate(resolved(media.ratingTarget()))

    override fun rating(media: TrackingMediaReference): Double? {
        val target = resolved(media.ratingTarget())
        return records.value.firstOrNull { it.matches(target) }?.rating?.toDouble()
    }

    override suspend fun rate(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingMutationResult {
        val target = remote.normalize(media.ratingTarget())
        if (!remote.canRate(target)) return TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
        if (rating == null) remote.removeRating(profileId, target) else remote.setRating(profileId, target, rating)
        records.value = fetchRatings()
        return TrackingMutationResult(attemptedCount = 1)
    }

    override fun onEnabled() = tracker.remoteLibrary.prepare()

    private suspend fun fetchRatings(): List<RemoteRatingRecord> = try {
        val profileId = activeProfileId.value
        remote.supportedScopes.flatMap { remote.fetchRatings(profileId, it) }
    } catch (_: Exception) {
        // An account that changes on the way cancels the read without cancelling this collector.
        currentCoroutineContext().ensureActive()
        emptyList()
    }

    private fun resolved(target: RemoteRatingTarget): RemoteRatingTarget {
        normalized.value[target]?.let { return it }
        if (normalizing.add(target)) {
            scope.launch {
                try {
                    val result = remote.normalize(target)
                    normalized.update { known -> (if (known.size >= MAX_KNOWN) emptyMap() else known) + (target to result) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                } finally {
                    normalizing.remove(target)
                }
            }
        }
        return target
    }

    private companion object {
        const val MAX_KNOWN = 256
    }
}

private fun TrackingMediaReference.ratingTarget(): RemoteRatingTarget {
    val scope = when {
        kind == TrackingMediaKind.MOVIE -> RemoteRatingScope.MOVIE
        episode != null -> RemoteRatingScope.EPISODE
        else -> RemoteRatingScope.SHOW
    }
    return RemoteRatingTarget(
        scope = scope,
        kind = kind,
        ids = ids,
        title = title,
        year = year,
        season = if (scope == RemoteRatingScope.EPISODE) episode?.season ?: 1 else null,
        episode = if (scope == RemoteRatingScope.EPISODE) episode?.number else null,
        episodeTitle = if (scope == RemoteRatingScope.EPISODE) episode?.title else null,
        catalog = catalog
    )
}
