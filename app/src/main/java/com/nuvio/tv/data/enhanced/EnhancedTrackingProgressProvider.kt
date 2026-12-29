package com.nuvio.tv.data.enhanced

import com.nuvio.tv.core.tracking.TRACKING_COMPLETION_BAR_PERCENT
import com.nuvio.tv.core.tracking.TrackingProgressProvider
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.core.tracking.selectPreferredTrackingNextUpSeeds
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** Shows the progress and history of a [RemoteTracker] as this app reads them. */
class EnhancedTrackingProgressProvider(
    private val tracker: RemoteTracker,
    nextUpFromFurthestEpisode: Flow<Boolean>
) : TrackingProgressProvider {
    private val remote = tracker.remoteProgress

    override val providerId = tracker.providerId
    override val isAuthenticated: Flow<Boolean> = tracker.isAuthenticated

    override suspend fun completionThresholdPercent(contentEndPercent: Double?): Double =
        TRACKING_COMPLETION_BAR_PERCENT

    override val allProgress: Flow<List<WatchProgress>> = observe {
        remote.snapshot().entries.filterNot { it.isCompleted }.map(RemoteProgressEntry::toWatchProgress)
    }

    // The library changes also carry the sync state, which tells when the first load is done.
    override val remoteProgressLoaded: Flow<Boolean> =
        combine(remote.changes, tracker.remoteLibrary.changes) { _, _ ->
            remote.snapshot().let { it.hasLoadedRemoteProgress && it.errorMessage == null }
        }.distinctUntilChanged()

    override val nextUpSeeds: Flow<List<WatchProgress>> = combine(
        observe { remote.snapshot().entries.filter { it.isCompleted }.map(RemoteProgressEntry::toWatchProgress) },
        nextUpFromFurthestEpisode
    ) { seeds, preferFurthestEpisode ->
        selectPreferredTrackingNextUpSeeds(seeds, preferFurthestEpisode)
    }.distinctUntilChanged()

    override val watchedMovieIds: Flow<Set<String>> = observe {
        remote.watchedKeys().filter { it.isMovie }.mapTo(linkedSetOf()) { it.id }
    }

    override val watchedItems: Flow<List<WatchedItem>> = observe {
        remote.watchedItems().map(RemoteWatchedItem::toWatchedItem)
    }

    override fun episodeProgress(contentId: String): Flow<Map<Pair<Int, Int>, WatchProgress>> = observe {
        val ids = idsOf(contentId)
        buildMap {
            remote.snapshot().entries.forEach { entry ->
                val season = entry.seasonNumber ?: return@forEach
                val episode = entry.episodeNumber ?: return@forEach
                if (!entry.isCompleted && entry.parentMetaId.lowercase() in ids) {
                    putIfAbsent(season to episode, entry.toWatchProgress())
                }
            }
        }
    }

    override fun airedEpisodeOrder(contentId: String): Flow<List<Pair<Int, Int>>> = flowOf(emptyList())

    override fun isWatched(contentId: String, videoId: String?, season: Int?, episode: Int?): Flow<Boolean> = observe {
        if (season != null && episode != null) {
            isEpisodeWatched(contentId, season, episode) ||
                videoId?.let { isWatchedByVideoId(it, episode) } == true
        } else {
            RemoteWatchedKey(true, contentId.trim().lowercase()) in remote.watchedKeys()
        }
    }

    override suspend fun watchedShowEpisodes(): Map<String, Set<Pair<Int, Int>>> {
        load()
        val episodes = mutableMapOf<String, MutableSet<Pair<Int, Int>>>()
        remote.watchedKeys().forEach { key ->
            if (!key.isMovie && key.season != null && key.episode != null) {
                episodes.getOrPut(key.id) { linkedSetOf() } += key.season to key.episode
            }
        }
        return episodes
    }

    override suspend fun showIdSiblings(): Map<String, Set<String>> {
        load()
        // Where an anime id numbers its episodes on its own, one id's episodes say nothing about another's.
        return if (remote.sharesEpisodeNumbersAcrossIds) remote.showIdSiblings() else emptyMap()
    }

    /** True when the tracker has the episode; unknown otherwise, as the tracker may not hold this id. */
    override fun isWatchedByVideoId(videoId: String, episode: Int): Boolean? {
        val parts = videoId.trim().split(':')
        if (parts.size < 3 || parts.last().toIntOrNull() != episode) return null
        val watched = if (parts.size == 3 && parts[0].lowercase() in ANIME_PREFIXES) {
            isEpisodeWatched("${parts[0]}:${parts[1]}", 1, episode)
        } else {
            val season = parts[parts.lastIndex - 1].toIntOrNull() ?: return null
            isEpisodeWatched(parts.dropLast(2).joinToString(":"), season, episode)
        }
        return true.takeIf { watched }
    }

    override suspend fun refresh(intent: TrackingRefreshIntent) = remote.refresh(intent)

    override suspend fun removeProgress(contentId: String, season: Int?, episode: Int?) {
        val ids = idsOf(contentId)
        remote.removeProgress(
            remote.snapshot().entries.filter { entry ->
                !entry.isCompleted && entry.parentMetaId.lowercase() in ids &&
                    (season == null || episode == null ||
                        entry.seasonNumber == season && entry.episodeNumber == episode)
            }
        )
    }

    override fun applyOptimisticProgress(progress: WatchProgress, quiet: Boolean) {
        if (remote.tracks(progress.contentId)) remote.applyOptimisticProgress(progress.toRemoteEntry())
    }

    override fun applyOptimisticRemoval(contentId: String, season: Int?, episode: Int?) = Unit
    override fun clearOptimistic() = Unit
    override fun isHiddenFromProgress(contentId: String): Boolean = false
    override fun retainsLocalProgress(contentId: String): Boolean = !remote.tracks(contentId)
    override fun retainsLocalWatchedEpisode(item: WatchedItem): Boolean = retainsLocalProgress(item.contentId)

    override fun continueWatchingCutoffEpochMs(daysCap: Int, nowEpochMs: Long): Long? =
        remote.continueWatchingCutoffEpochMs(daysCap, nowEpochMs)

    override suspend fun prepareNextUpSeed(progress: WatchProgress): WatchProgress {
        val seed = remote.snapshot().entries.firstOrNull { entry ->
            entry.isCompleted && entry.parentMetaId == progress.contentId &&
                entry.seasonNumber == progress.season && entry.episodeNumber == progress.episode
        } ?: return progress
        val prepared = remote.prepareNextUpProgressEntries(listOf(seed), progress.contentId).singleOrNull() ?: return progress
        return progress.copy(
            season = prepared.seasonNumber,
            episode = prepared.episodeNumber,
            videoId = prepared.videoId,
            episodeTitle = prepared.episodeTitle ?: progress.episodeTitle
        )
    }

    private fun idsOf(contentId: String): Set<String> {
        val id = contentId.trim().lowercase()
        if (!remote.sharesEpisodeNumbersAcrossIds) return setOf(id)
        return remote.showIdSiblings()[id].orEmpty().mapTo(linkedSetOf(id)) { it.lowercase() }
    }

    private fun isEpisodeWatched(contentId: String, season: Int, episode: Int): Boolean =
        RemoteWatchedKey(false, contentId.trim().lowercase(), season, episode) in remote.watchedKeys()

    private fun load() {
        remote.ensureLoaded()
        tracker.remoteLibrary.prepare()
    }

    private fun <T> observe(read: () -> T): Flow<T> = remote.changes
        .onStart { load() }
        .map { read() }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    private companion object {
        val ANIME_PREFIXES = setOf("kitsu", "mal", "anilist", "anidb")
    }
}

private fun RemoteProgressEntry.toWatchProgress() = WatchProgress(
    contentId = parentMetaId,
    contentType = contentType,
    name = title,
    poster = poster,
    backdrop = background,
    logo = logo,
    videoId = videoId,
    season = seasonNumber,
    episode = episodeNumber,
    episodeTitle = episodeTitle,
    position = lastPositionMs,
    duration = durationMs,
    lastWatched = lastUpdatedEpochMs,
    progressPercent = if (isCompleted) 100f else progressPercent,
    source = if (isCompleted) WatchProgress.SOURCE_REMOTE_HISTORY else WatchProgress.SOURCE_REMOTE_PLAYBACK,
    trackingProviderId = trackingProviderId,
    trackingProviderItemId = trackingProviderItemId,
    trackingSourceUrl = trackingSourceUrl,
    isProviderPlaybackPosition = !isCompleted
)

private fun WatchProgress.toRemoteEntry() = RemoteProgressEntry(
    contentType = contentType,
    parentMetaId = contentId,
    parentMetaType = contentType,
    videoId = videoId,
    title = name,
    logo = logo,
    poster = poster,
    background = backdrop,
    seasonNumber = season,
    episodeNumber = episode,
    episodeTitle = episodeTitle,
    lastPositionMs = position,
    durationMs = duration,
    lastUpdatedEpochMs = lastWatched,
    isCompleted = isCompleted(),
    progressPercent = progressPercent ?: (progressPercentage * 100f),
    completionFraction = completionThresholdOverride,
    source = source,
    trackingProviderId = trackingProviderId,
    trackingProviderItemId = trackingProviderItemId,
    trackingSourceUrl = trackingSourceUrl
)

private fun RemoteWatchedItem.toWatchedItem() = WatchedItem(
    contentId = id,
    contentType = type,
    title = name,
    season = season,
    episode = episode,
    watchedAt = markedAtEpochMs,
    poster = poster,
    releaseInfo = releaseInfo,
    trackingProviderId = trackingProviderId,
    trackingProviderItemId = trackingProviderItemId,
    trackingSourceUrl = trackingSourceUrl
)
