package com.nuvio.tv.data.wetrakr

import com.nuvio.tv.core.tracking.TrackingEpisode
import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.core.tracking.parseTrackingExternalIds
import com.nuvio.tv.data.enhanced.AnimeIdMapper
import com.nuvio.tv.data.enhanced.RemoteRatingException
import com.nuvio.tv.data.enhanced.RemoteRatingRecord
import com.nuvio.tv.data.enhanced.RemoteRatingScope
import com.nuvio.tv.data.enhanced.RemoteRatingTarget
import com.nuvio.tv.data.enhanced.RemoteRatings
import com.nuvio.tv.data.enhanced.TRACKING_RATING_MAX
import com.nuvio.tv.data.enhanced.TRACKING_RATING_MIN
import com.nuvio.tv.data.repository.SimklIdResolver
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class WeTrakrRatingsProvider(
    private val sync: WeTrakrSyncRepository,
    private val api: WeTrakrApiClient,
    private val writes: WeTrakrTrackingWrites,
    private val animeIds: AnimeIdMapper,
    private val simkl: SimklIdResolver,
) : RemoteRatings {
    override val providerId = TrackingProviderId.WETRAKR
    override val supportedScopes = setOf(
        RemoteRatingScope.MOVIE,
        RemoteRatingScope.SHOW,
        RemoteRatingScope.SEASON,
        RemoteRatingScope.EPISODE,
    )

    override fun canRate(target: RemoteRatingTarget): Boolean {
        val effective = weTrakrTarget(target)
        return effective.scope in supportedScopes &&
            effective.isValid &&
            !usesAnimeNumbering(effective) &&
            resolve(effective) != null
    }

    override suspend fun normalize(target: RemoteRatingTarget): RemoteRatingTarget {
        val effective = weTrakrTarget(target)
        if (effective.scope == RemoteRatingScope.EPISODE) return animeEpisodeTarget(effective)
        if (effective.scope != RemoteRatingScope.SHOW || effective.kind != TrackingMediaKind.ANIME) return effective
        val contentId = effective.catalog?.contentId ?: return effective
        val catalogIds = parseTrackingExternalIds(contentId)
        if (catalogIds.toWeTrakrIds().hasAny) return effective
        val (source, id) = when {
            catalogIds.kitsu != null -> "kitsu" to catalogIds.kitsu
            catalogIds.mal != null -> "mal" to catalogIds.mal
            catalogIds.anilist != null -> "anilist" to catalogIds.anilist
            catalogIds.anidb != null -> "anidb" to catalogIds.anidb
            else -> return effective
        }
        val resolved = try {
            simkl.resolveIds(source, id.toString(), "anime")
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        } ?: return effective
        val season = resolved.tvdbSeason?.takeIf { it > 1 } ?: return effective
        val imdb = resolved.imdb?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
        return effective.copy(
            scope = RemoteRatingScope.SEASON,
            season = season,
            ids = effective.ids.mergeMissing(TrackingExternalIds(imdb = imdb)),
        )
    }

    override suspend fun fetchRatings(profileId: Int, scope: RemoteRatingScope): List<RemoteRatingRecord> {
        scope(profileId)
        if (scope !in supportedScopes) return emptyList()
        sync.refresh(TrackingRefreshIntent.AUTOMATIC)
        val type = scope.weTrakrType()
        return sync.currentProjection().snapshot.ratings
            .filter { it.type.equals(type, ignoreCase = true) }
            .map { rating ->
                RemoteRatingRecord(
                    scope = scope,
                    ids = rating.ids.toTrackingExternalIds(),
                    rating = rating.rating.roundToInt().coerceIn(TRACKING_RATING_MIN, TRACKING_RATING_MAX),
                    season = rating.season,
                    episode = rating.number,
                )
            }
    }

    override suspend fun setRating(profileId: Int, target: RemoteRatingTarget, rating: Int) {
        val authScope = scope(profileId)
        val resolved = resolve(target) ?: throw RemoteRatingException("This title could not be found on WeTrakr")
        val value = rating.coerceIn(TRACKING_RATING_MIN, TRACKING_RATING_MAX)
        val response = api.post(authScope, "/sync/ratings", document(target, resolved, value))
        if (response.notFoundCount() > 0) throw RemoteRatingException("This title could not be found on WeTrakr")
        sync.applyRating(authScope, entry(target, resolved, value.toDouble()), value.toDouble())
    }

    override suspend fun removeRating(profileId: Int, target: RemoteRatingTarget) {
        val authScope = scope(profileId)
        val resolved = resolve(target) ?: return
        api.post(authScope, "/sync/ratings/remove", document(target, resolved, null))
        sync.applyRating(authScope, entry(target, resolved, 0.0), null)
    }

    private suspend fun animeEpisodeTarget(target: RemoteRatingTarget): RemoteRatingTarget {
        val catalog = target.catalog ?: return target
        val number = target.episode ?: return target
        val reference = TrackingMediaReference(
            kind = target.kind,
            title = target.title,
            year = target.year,
            ids = target.ids,
            episode = TrackingEpisode(season = target.season, number = number, title = target.episodeTitle),
            catalog = catalog,
        )
        val mapped = animeIds.toImdbReference(reference)
        if (mapped === reference) return target
        val episode = mapped.episode ?: return target
        return target.copy(
            ids = mapped.ids,
            season = episode.season ?: return target,
            episode = episode.number,
        )
    }

    private fun weTrakrTarget(target: RemoteRatingTarget): RemoteRatingTarget {
        val catalogType = target.catalog?.contentType?.trim()?.lowercase()
        val isAnimeMovie = target.scope == RemoteRatingScope.SHOW &&
            target.kind == TrackingMediaKind.ANIME &&
            (catalogType == "movie" || catalogType == "film")
        return if (isAnimeMovie) target.copy(scope = RemoteRatingScope.MOVIE) else target
    }

    private fun usesAnimeNumbering(target: RemoteRatingTarget): Boolean {
        if (target.scope != RemoteRatingScope.SEASON && target.scope != RemoteRatingScope.EPISODE) return false
        if (target.kind != TrackingMediaKind.ANIME) return false
        val contentId = target.catalog?.contentId ?: return false
        return !parseTrackingExternalIds(contentId).toWeTrakrIds().hasAny
    }

    private fun resolve(target: RemoteRatingTarget): WeTrakrTarget? = writes.resolve(
        TrackingMediaReference(
            kind = if (target.scope == RemoteRatingScope.MOVIE) TrackingMediaKind.MOVIE else TrackingMediaKind.SHOW,
            title = target.title,
            year = target.year,
            ids = target.ids,
            catalog = target.catalog,
        ),
    )

    private fun entry(target: RemoteRatingTarget, resolved: WeTrakrTarget, value: Double) = WeTrakrRatingEntry(
        type = target.scope.weTrakrType(),
        ids = resolved.ids,
        season = target.season,
        number = target.episode.takeIf { target.scope == RemoteRatingScope.EPISODE },
        rating = value,
    )

    private fun document(target: RemoteRatingTarget, resolved: WeTrakrTarget, rating: Int?): JsonObject = buildJsonObject {
        val item = buildJsonObject {
            resolved.putIdentity(this)
            when (target.scope) {
                RemoteRatingScope.MOVIE, RemoteRatingScope.SHOW -> rating?.let { put("rating", it) }
                RemoteRatingScope.SEASON -> put("seasons", buildJsonArray {
                    add(buildJsonObject {
                        put("number", target.season ?: 1)
                        rating?.let { put("rating", it) }
                    })
                })
                RemoteRatingScope.EPISODE -> put("seasons", buildJsonArray {
                    add(buildJsonObject {
                        put("number", target.season ?: 1)
                        put("episodes", buildJsonArray {
                            add(buildJsonObject {
                                put("number", target.episode ?: 1)
                                rating?.let { put("rating", it) }
                            })
                        })
                    })
                })
            }
        }
        put(if (target.scope == RemoteRatingScope.MOVIE) "movies" else "shows", buildJsonArray { add(item) })
    }

    private fun RemoteRatingScope.weTrakrType(): String = when (this) {
        RemoteRatingScope.MOVIE -> WeTrakrMediaType.MOVIE
        RemoteRatingScope.SHOW -> WeTrakrMediaType.SHOW
        RemoteRatingScope.SEASON -> WeTrakrMediaType.SEASON
        RemoteRatingScope.EPISODE -> WeTrakrMediaType.EPISODE
    }

    private fun scope(profileId: Int) = sync.currentScope().also {
        if (it.profileId != profileId) throw CancellationException("WeTrakr profile changed")
    }
}
