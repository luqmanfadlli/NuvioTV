package com.nuvio.tv.data.enhanced

import com.nuvio.tv.core.tracking.TrackingCatalogReference
import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.core.tracking.TrackingHistoryWriter
import com.nuvio.tv.core.tracking.TrackingLibrarySorter
import com.nuvio.tv.core.tracking.TrackingListManager
import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMembershipRemovalConfirmation
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import com.nuvio.tv.domain.model.LibraryListPrivacy
import com.nuvio.tv.domain.model.PosterShape
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * AniList, WeTrakr and PublicMetaDB are ported from Nuvio Enhanced for mobile. These are the models
 * and ports that code works with, so it can follow the mobile app closely. The Enhanced* classes in
 * this package translate them into the tracking interfaces of this app.
 */

/** A playback position or, when [isCompleted], the last episode watched of a show. */
@Serializable
data class RemoteProgressEntry(
    val contentType: String,
    val parentMetaId: String,
    val parentMetaType: String,
    val videoId: String,
    val title: String,
    val logo: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val lastPositionMs: Long,
    val durationMs: Long,
    val lastUpdatedEpochMs: Long,
    val isCompleted: Boolean = false,
    val progressPercent: Float? = null,
    /** Where this playback counts as finished, as a fraction, when the app raised its usual bar. */
    val completionFraction: Float? = null,
    val source: String = "local",
    val trackingProviderId: String? = null,
    val trackingProviderItemId: String? = null,
    val trackingSourceUrl: String? = null
) {
    val isEffectivelyCompleted: Boolean
        get() {
            if (isCompleted) return true
            val bar = completionFraction ?: DEFAULT_COMPLETION_FRACTION
            progressPercent?.let { return it / 100f >= bar }
            return durationMs > 0L && lastPositionMs.toFloat() / durationMs.toFloat() >= bar
        }
}

private const val DEFAULT_COMPLETION_FRACTION = 0.90f

data class RemoteWatchedItem(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val releaseInfo: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val videoId: String? = null,
    val trackingProviderId: String? = null,
    val trackingProviderItemId: String? = null,
    val trackingSourceUrl: String? = null,
    val markedAtEpochMs: Long
)

/** One watched title or episode under one of its ids. */
data class RemoteWatchedKey(
    val isMovie: Boolean,
    val id: String,
    val season: Int? = null,
    val episode: Int? = null
)

internal fun watchedItemKeys(
    type: String,
    id: String,
    season: Int? = null,
    episode: Int? = null
): Set<RemoteWatchedKey> = setOf(RemoteWatchedKey(isMovieType(type), id.trim().lowercase(), season, episode))

internal fun isMovieType(type: String): Boolean = type.trim().lowercase().let { it == "movie" || it == "film" }

data class RemoteLibraryItem(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val banner: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val imdbRating: String? = null,
    val genres: List<String> = emptyList(),
    val posterShape: PosterShape = PosterShape.POSTER,
    val listKeys: Set<String> = emptySet(),
    val listRanks: Map<String, Int> = emptyMap(),
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val mediaCategory: String? = null,
    val rawPosterUrl: String? = null,
    val trackingProviderId: String? = null,
    val trackingProviderItemId: String? = null,
    val trackingSourceUrl: String? = null,
    val savedAtEpochMs: Long
)

data class RemoteLibrarySection(
    val type: String,
    val displayTitle: String,
    val items: List<RemoteLibraryItem>
)

/** The key this app sorts library entries by. */
internal fun libraryDisplayItemKey(item: RemoteLibraryItem): String = "${item.type.lowercase()}:${item.id}"

enum class RemoteLibraryTabKind { WATCHLIST, PERSONAL, STATUS, EXTERNAL }

data class RemoteLibraryTab(
    val key: String,
    val title: String,
    val providerId: TrackingProviderId?,
    val kind: RemoteLibraryTabKind,
    /** The list status this tab stands for, when the app has a translated name for it. */
    val status: TrackingListStatus? = null,
    val selectionGroup: String? = null,
    val supportedContentTypes: Set<String>? = null,
    val isMembershipDestination: Boolean = true,
    val description: String? = null,
    val privacy: LibraryListPrivacy? = null
)

data class RemoteLibrarySnapshot(
    val items: List<RemoteLibraryItem> = emptyList(),
    val sections: List<RemoteLibrarySection> = emptyList(),
    val tabs: List<RemoteLibraryTab> = emptyList(),
    val hasLoaded: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

data class RemoteMembershipResolution(
    val providerId: TrackingProviderId,
    val requestedListKey: String,
    val resolvedListKey: String
)

interface RemoteLibrary {
    val providerId: TrackingProviderId
    val listSorter: TrackingLibrarySorter? get() = null
    val listManager: TrackingListManager? get() = null
    val changes: Flow<Unit>

    fun ensureLoaded()
    fun prepare()
    suspend fun refresh(intent: TrackingRefreshIntent)
    fun snapshot(): RemoteLibrarySnapshot
    fun contains(contentId: String, contentType: String? = null): Boolean
    fun find(contentId: String): RemoteLibraryItem?
    suspend fun membership(item: RemoteLibraryItem): Map<String, Boolean>
    fun toggledDefaultMembership(currentMembership: Map<String, Boolean>): Map<String, Boolean>
    fun membershipRemovalConfirmation(
        item: RemoteLibraryItem,
        desiredMembership: Map<String, Boolean>
    ): TrackingMembershipRemovalConfirmation? = null
    suspend fun applyMembership(
        profileId: Int,
        item: RemoteLibraryItem,
        desiredMembership: Map<String, Boolean>,
        destructiveRemovalConfirmed: Boolean = false
    ): RemoteMembershipResolution?
}

data class RemoteProgressSnapshot(
    val entries: List<RemoteProgressEntry> = emptyList(),
    val hasLoadedRemoteProgress: Boolean = false,
    val errorMessage: String? = null
)

interface RemoteProgress {
    val providerId: TrackingProviderId
    val changes: Flow<Unit>

    /** False when one episode has other numbers under another id of its show, as for anime seasons. */
    val sharesEpisodeNumbersAcrossIds: Boolean get() = true

    fun showIdSiblings(): Map<String, Set<String>> = emptyMap()
    fun watchedItems(): List<RemoteWatchedItem>
    fun watchedKeys(): Set<RemoteWatchedKey>

    /** Whether this tracker can hold [contentId] at all; progress of anything else stays local. */
    fun tracks(contentId: String): Boolean
    fun continueWatchingCutoffEpochMs(daysCap: Int, nowEpochMs: Long): Long? = null
    suspend fun prepareNextUpProgressEntries(
        entries: List<RemoteProgressEntry>,
        contentId: String
    ): List<RemoteProgressEntry> = entries
    fun ensureLoaded()
    suspend fun refresh(intent: TrackingRefreshIntent)
    fun snapshot(): RemoteProgressSnapshot
    suspend fun removeProgress(entries: Collection<RemoteProgressEntry>)
    fun applyOptimisticProgress(entry: RemoteProgressEntry)
}

/** Scrobbles for the profile a playback belongs to. */
interface RemoteScrobbler {
    val providerId: TrackingProviderId
    suspend fun scrobble(profileId: Int, action: TrackingScrobbleAction, event: TrackingScrobbleEvent)
}

enum class RemoteRatingScope { MOVIE, SHOW, SEASON, EPISODE }

const val TRACKING_RATING_MIN = 1
const val TRACKING_RATING_MAX = 10

/** A rateable item. The [ids] always describe the movie or the parent show. */
data class RemoteRatingTarget(
    val scope: RemoteRatingScope,
    val kind: TrackingMediaKind,
    val ids: TrackingExternalIds,
    val title: String? = null,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val catalog: TrackingCatalogReference? = null
) {
    val isValid: Boolean
        get() = when (scope) {
            RemoteRatingScope.MOVIE, RemoteRatingScope.SHOW -> season == null && episode == null
            RemoteRatingScope.SEASON -> season != null && season >= 0 && episode == null
            RemoteRatingScope.EPISODE -> season != null && season >= 0 && episode != null && episode > 0
        }
}

data class RemoteRatingRecord(
    val scope: RemoteRatingScope,
    val ids: TrackingExternalIds,
    val rating: Int,
    val season: Int? = null,
    val episode: Int? = null
) {
    fun matches(target: RemoteRatingTarget): Boolean =
        scope == target.scope &&
            season == target.season &&
            episode == target.episode &&
            ids.sharesIdentityWith(target.ids)
}

interface RemoteRatings {
    val providerId: TrackingProviderId
    val supportedScopes: Set<RemoteRatingScope>
    fun canRate(target: RemoteRatingTarget): Boolean

    /** Converts an add-on's coordinates into the ones the tracker uses. */
    suspend fun normalize(target: RemoteRatingTarget): RemoteRatingTarget = target
    suspend fun fetchRatings(profileId: Int, scope: RemoteRatingScope): List<RemoteRatingRecord>
    suspend fun setRating(profileId: Int, target: RemoteRatingTarget, rating: Int)
    suspend fun removeRating(profileId: Int, target: RemoteRatingTarget)
}

class RemoteRatingException(message: String) : Exception(message)

/** One connected tracker, with everything the Enhanced* adapters need. */
interface RemoteTracker {
    val providerId: TrackingProviderId
    val displayName: String
    val isAuthenticated: StateFlow<Boolean>
    val remoteLibrary: RemoteLibrary
    val remoteProgress: RemoteProgress
    val remoteRatings: RemoteRatings
    val remoteScrobbler: RemoteScrobbler
    val remoteHistory: TrackingHistoryWriter
}

internal fun TrackingExternalIds.sharesIdentityWith(other: TrackingExternalIds): Boolean {
    fun String?.norm() = this?.trim()?.lowercase()?.takeIf(String::isNotEmpty)
    return (imdb.norm() != null && imdb.norm() == other.imdb.norm()) ||
        (tmdb != null && tmdb == other.tmdb) ||
        (tvdb.norm() != null && tvdb.norm() == other.tvdb.norm()) ||
        (trakt != null && trakt == other.trakt) ||
        (simkl != null && simkl == other.simkl) ||
        (mal != null && mal == other.mal) ||
        (anidb != null && anidb == other.anidb) ||
        (anilist != null && anilist == other.anilist) ||
        (kitsu != null && kitsu == other.kitsu)
}

/** Counts entries in a `{"movies": [...], "shows": [...]}` not-found object. */
internal fun JsonElement?.notFoundTotal(): Int =
    (this as? JsonObject)?.values?.sumOf { value ->
        when (value) {
            is JsonArray -> value.size
            is JsonPrimitive -> value.content.toIntOrNull() ?: 0
            else -> 0
        }
    } ?: 0

internal fun buildPlaybackVideoId(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    fallbackVideoId: String? = null
): String = if (seasonNumber != null && episodeNumber != null) {
    "$parentMetaId:$seasonNumber:$episodeNumber"
} else {
    fallbackVideoId?.takeIf(String::isNotBlank) ?: parentMetaId
}

internal fun parseZonedIsoDateTimeToEpochMs(value: String): Long? = try {
    // The offset may come without its colon, which OffsetDateTime does not read.
    OffsetDateTime.parse(value.trim().replace(COMPACT_OFFSET, "$1:$2")).toInstant().toEpochMilli()
} catch (_: DateTimeParseException) {
    null
}

private val COMPACT_OFFSET = Regex("([+-]\\d{2})(\\d{2})$")
