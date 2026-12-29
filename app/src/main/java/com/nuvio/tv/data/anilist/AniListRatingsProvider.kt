package com.nuvio.tv.data.anilist

import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.data.enhanced.RemoteRatingException
import com.nuvio.tv.data.enhanced.RemoteRatingRecord
import com.nuvio.tv.data.enhanced.RemoteRatingScope
import com.nuvio.tv.data.enhanced.RemoteRatingTarget
import com.nuvio.tv.data.enhanced.RemoteRatings
import com.nuvio.tv.data.enhanced.TRACKING_RATING_MAX
import com.nuvio.tv.data.enhanced.TRACKING_RATING_MIN
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

class AniListRatingsProvider(
    private val sync: AniListSyncRepository,
    private val writes: AniListTrackingWrites,
) : RemoteRatings {
    override val providerId = TrackingProviderId.ANILIST
    override val supportedScopes = setOf(RemoteRatingScope.MOVIE, RemoteRatingScope.SHOW)

    override fun canRate(target: RemoteRatingTarget): Boolean {
        if (target.scope !in supportedScopes) return false
        val ids = target.ids
        if (ids.anilist != null || ids.mal != null || ids.kitsu != null || ids.anidb != null) return true
        val projection = sync.currentProjection()
        return listOfNotNull(target.catalog?.contentId, ids.imdb).any { projection.mediaIdFor(it) != null }
    }

    override suspend fun normalize(target: RemoteRatingTarget): RemoteRatingTarget {
        if (target.scope != RemoteRatingScope.SHOW) return target
        val catalogType = target.catalog?.contentType?.trim()?.lowercase()
        if (catalogType == "movie" || catalogType == "film") return target.copy(scope = RemoteRatingScope.MOVIE)
        val projection = sync.currentProjection()
        val mediaId = target.ids.anilist
            ?: listOfNotNull(target.catalog?.contentId, target.ids.imdb).firstNotNullOfOrNull { projection.mediaIdFor(it) }
            ?: return target
        val media = projection.entryByMediaId[mediaId]?.media ?: return target
        return if (media.isMovie) target.copy(scope = RemoteRatingScope.MOVIE) else target
    }

    override suspend fun fetchRatings(profileId: Int, scope: RemoteRatingScope): List<RemoteRatingRecord> {
        scope(profileId)
        if (scope !in supportedScopes) return emptyList()
        val projection = sync.currentProjection()
        return projection.entryByMediaId.values.mapNotNull { entry ->
            val media = entry.media ?: return@mapNotNull null
            if (entry.score <= 0.0) return@mapNotNull null
            val entryScope = if (media.isMovie) RemoteRatingScope.MOVIE else RemoteRatingScope.SHOW
            if (entryScope != scope) return@mapNotNull null
            val mapping = projection.mapping(entry.mediaId)
            RemoteRatingRecord(
                scope = entryScope,
                ids = TrackingExternalIds(
                    imdb = mapping?.imdb,
                    mal = mapping?.mal ?: media.idMal,
                    anidb = mapping?.anidb,
                    anilist = media.id,
                    kitsu = mapping?.kitsu,
                ),
                rating = (entry.score / 10.0).roundToInt().coerceIn(TRACKING_RATING_MIN, TRACKING_RATING_MAX),
            )
        }
    }

    override suspend fun setRating(profileId: Int, target: RemoteRatingTarget, rating: Int) {
        val authScope = scope(profileId)
        val mediaId = resolve(target) ?: throw RemoteRatingException("This title could not be found on AniList")
        writes.setScore(authScope, mediaId, rating.coerceIn(TRACKING_RATING_MIN, TRACKING_RATING_MAX) * 10)
    }

    override suspend fun removeRating(profileId: Int, target: RemoteRatingTarget) {
        val authScope = scope(profileId)
        val mediaId = resolve(target) ?: return
        writes.setScore(authScope, mediaId, 0)
    }

    private suspend fun resolve(target: RemoteRatingTarget): Long? {
        val projection = sync.currentProjection()
        listOfNotNull(target.catalog?.contentId, target.ids.imdb)
            .firstNotNullOfOrNull { projection.mediaIdFor(it) }
            ?.let { return it }
        return try {
            writes.resolve(
                TrackingMediaReference(
                    kind = if (target.scope == RemoteRatingScope.MOVIE) TrackingMediaKind.MOVIE else target.kind,
                    title = target.title,
                    year = target.year,
                    ids = target.ids,
                    catalog = target.catalog,
                ),
            )?.mediaId
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private fun scope(profileId: Int) = sync.currentScope().also {
        if (it.profileId != profileId) throw CancellationException("AniList profile changed")
    }
}
