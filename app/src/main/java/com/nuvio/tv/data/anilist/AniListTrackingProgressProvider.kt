package com.nuvio.tv.data.anilist

import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.enhanced.RemoteProgress
import com.nuvio.tv.data.enhanced.RemoteProgressEntry
import com.nuvio.tv.data.enhanced.RemoteProgressSnapshot
import com.nuvio.tv.data.repository.EpisodeMappingEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class AniListTrackingProgressProvider internal constructor(
    private val sync: AniListSyncRepository,
    auth: AniListAuthStore,
    activeProfile: StateFlow<Int>,
    private val coroutineScope: CoroutineScope,
    private val seriesEpisodes: suspend (contentId: String) -> List<EpisodeMappingEntry>,
    private val ensureAccountLoaded: () -> Unit,
) : RemoteProgress {
    override val providerId = TrackingProviderId.ANILIST
    override val changes = combine(sync.projectionState, sync.localPlayback, auth.state, activeProfile) { _, _, _, _ -> Unit }
    override val sharesEpisodeNumbersAcrossIds = false

    override fun showIdSiblings(): Map<String, Set<String>> = sync.currentProjection().showIdSiblings

    override fun ensureLoaded() = ensureAccountLoaded()

    override suspend fun refresh(intent: TrackingRefreshIntent) {
        ensureAccountLoaded()
        sync.refresh(intent)
    }

    override fun watchedItems() = sync.currentProjection().watchedItems

    override fun watchedKeys() = sync.currentProjection().watchedKeys

    override fun tracks(contentId: String): Boolean =
        parseAniListAnimeVideoId(contentId) != null || sync.currentProjection().mediaIdFor(contentId) != null

    override fun snapshot(): RemoteProgressSnapshot {
        val projection = sync.currentProjection()
        val state = sync.state.value.takeIf { it.scope == runCatching { sync.currentScope() }.getOrNull() }
        return RemoteProgressSnapshot(
            entries = projection.progressEntries(sync.currentLocalPlayback()),
            hasLoadedRemoteProgress = state?.hasLoaded == true,
            errorMessage = state?.error?.let(::aniListSyncErrorMessage),
        )
    }

    override suspend fun removeProgress(entries: Collection<RemoteProgressEntry>) {
        if (entries.isEmpty()) return
        val scope = sync.currentScope()
        sync.removeLocalPlayback(scope, entries)
    }

    override fun applyOptimisticProgress(entry: RemoteProgressEntry) {
        if (entry.source.startsWith("anilist")) return
        val scope = runCatching { sync.currentScope() }.getOrNull() ?: return
        val local = entry.copy(source = ANILIST_SOURCE_LOCAL)
        coroutineScope.launch {
            try {
                sync.upsertLocalPlayback(scope, local)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
    }

    override suspend fun prepareNextUpProgressEntries(
        entries: List<RemoteProgressEntry>,
        contentId: String,
    ): List<RemoteProgressEntry> {
        val needsMapping = entries.any { entry ->
            entry.parentMetaId == contentId && entry.source == ANILIST_SOURCE_PROGRESS && entry.episodeNumber != null
        }
        if (!needsMapping) return entries
        val parts = parseAniListAnimeVideoId(contentId) ?: return entries
        val videos = try {
            seriesEpisodes(contentId)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return entries
        }
        return entries.map { entry ->
            if (entry.parentMetaId != contentId || entry.source != ANILIST_SOURCE_PROGRESS) return@map entry
            val episode = entry.episodeNumber ?: return@map entry
            val expectedVideoId = "${parts.prefix}:${parts.id}:$episode"
            val video = videos.firstOrNull { it.videoId.equals(expectedVideoId, ignoreCase = true) }
                ?: return@map entry
            val season = video.season
            val mappedEpisode = video.episode
            if (season == entry.seasonNumber && mappedEpisode == entry.episodeNumber) return@map entry
            entry.copy(
                seasonNumber = season,
                episodeNumber = mappedEpisode,
                videoId = expectedVideoId,
                episodeTitle = video.title?.takeIf(String::isNotBlank) ?: entry.episodeTitle,
            )
        }
    }

}

fun aniListSyncErrorMessage(error: AniListSyncError): String = when (error) {
    AniListSyncError.UNAVAILABLE -> "Could not sync with AniList. Please try again."
    AniListSyncError.RATE_LIMIT -> "AniList's request limit has been reached. Syncing will resume shortly."
    AniListSyncError.AUTHORIZATION_REVOKED -> "Your AniList connection has expired or been revoked. Connect again to resume syncing."
}
