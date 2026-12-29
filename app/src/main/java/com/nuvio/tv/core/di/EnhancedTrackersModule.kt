package com.nuvio.tv.core.di

import android.content.Context
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.network.NoDelaySocketFactory
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.profile.ProfileScopedCredentialStore
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.core.tracking.TrackingHistoryWriter
import com.nuvio.tv.core.tracking.TrackingLibraryProvider
import com.nuvio.tv.core.tracking.TrackingProgressProvider
import com.nuvio.tv.core.tracking.TrackingProvider
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRatingProvider
import com.nuvio.tv.data.anilist.AniListAuthStore
import com.nuvio.tv.data.anilist.AniListTracker
import com.nuvio.tv.data.enhanced.AnimeIdMapper
import com.nuvio.tv.data.enhanced.EnhancedAuthPersistence
import com.nuvio.tv.data.enhanced.EnhancedSyncStorage
import com.nuvio.tv.data.enhanced.EnhancedTrackingHistoryWriter
import com.nuvio.tv.data.enhanced.EnhancedTrackingLibraryProvider
import com.nuvio.tv.data.enhanced.EnhancedTrackingProgressProvider
import com.nuvio.tv.data.enhanced.EnhancedTrackingProvider
import com.nuvio.tv.data.enhanced.EnhancedTrackingRatingProvider
import com.nuvio.tv.data.enhanced.RemoteTracker
import com.nuvio.tv.data.enhanced.TrackerHttpClient
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.ProfileDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.publicmetadb.PublicMetaDbAuthStore
import com.nuvio.tv.data.publicmetadb.PublicMetaDbTracker
import com.nuvio.tv.data.repository.AddonEpisodeListService
import com.nuvio.tv.data.repository.SimklIdResolver
import com.nuvio.tv.data.simkl.SimklAnimeIdPreference
import com.nuvio.tv.data.wetrakr.WeTrakrAuthStore
import com.nuvio.tv.data.wetrakr.WeTrakrTracker
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.ElementsIntoSet
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** The trackers NuvioTV Enhanced adds: AniList, WeTrakr and PublicMetaDB. */
@Module
@InstallIn(SingletonComponent::class)
object EnhancedTrackersModule {
    private fun trackerScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Follows the stored profile directly: ProfileManager itself depends on the credential stores. */
    private fun followProfile(profiles: ProfileDataStore, select: (Int) -> Unit) {
        trackerScope().launch { profiles.activeProfileId.collect { profileId -> select(profileId) } }
    }

    @Provides
    @Singleton
    fun http(): TrackerHttpClient = TrackerHttpClient(
        OkHttpClient.Builder()
            .socketFactory(NoDelaySocketFactory)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    )

    @Provides
    @Singleton
    fun animeIds(simkl: SimklIdResolver, http: TrackerHttpClient): AnimeIdMapper = AnimeIdMapper(simkl, http)

    @Provides
    @Singleton
    fun aniListStore(@ApplicationContext context: Context, profiles: ProfileDataStore): AniListAuthStore =
        AniListAuthStore(EnhancedAuthPersistence(context, "anilist"))
            .also { store -> followProfile(profiles) { store.selectProfile(it) } }

    @Provides
    @Singleton
    fun weTrakrStore(@ApplicationContext context: Context, profiles: ProfileDataStore): WeTrakrAuthStore =
        WeTrakrAuthStore(EnhancedAuthPersistence(context, "wetrakr"))
            .also { store -> followProfile(profiles) { store.selectProfile(it) } }

    @Provides
    @Singleton
    fun publicMetaDbStore(@ApplicationContext context: Context, profiles: ProfileDataStore): PublicMetaDbAuthStore =
        PublicMetaDbAuthStore(EnhancedAuthPersistence(context, "publicmetadb"))
            .also { store -> followProfile(profiles) { store.selectProfile(it) } }

    @Provides
    @ElementsIntoSet
    fun credentialStores(
        aniList: AniListAuthStore,
        weTrakr: WeTrakrAuthStore,
        publicMetaDb: PublicMetaDbAuthStore
    ): Set<ProfileScopedCredentialStore> = setOf(
        credentialStore({ aniList.removeProfile(it) }, { aniList.clearAllProfiles() }),
        credentialStore({ weTrakr.removeProfile(it) }, { weTrakr.clearAllProfiles() }),
        credentialStore({ publicMetaDb.removeProfile(it) }, { publicMetaDb.clearAllProfiles() })
    )

    private fun credentialStore(remove: (Int) -> Unit, clear: () -> Unit) = object : ProfileScopedCredentialStore {
        override fun removeProfile(profileId: Int) = remove(profileId)
        override fun clearAllProfiles() = clear()
    }

    @Provides
    @Singleton
    fun aniList(
        store: AniListAuthStore,
        storage: ProfileDataStoreFactory,
        http: TrackerHttpClient,
        simkl: SimklIdResolver,
        settings: TraktSettingsDataStore,
        episodes: AddonEpisodeListService,
        profiles: ProfileManager
    ): AniListTracker {
        val scope = trackerScope()
        return AniListTracker(
            store = store,
            storage = EnhancedSyncStorage(storage, "anilist"),
            http = http,
            simkl = simkl,
            simklEnabled = BuildConfig.SIMKL_CLIENT_ID.isNotBlank(),
            animeIdPreference = settings.simklAnimeIdPreference
                .stateIn(scope, SharingStarted.Eagerly, SimklAnimeIdPreference.DEFAULT),
            seriesEpisodes = { contentId -> episodes.episodes(contentId, "series") },
            activeProfileId = profiles.activeProfileId,
            coroutineScope = scope
        )
    }

    @Provides
    @Singleton
    fun weTrakr(
        store: WeTrakrAuthStore,
        storage: ProfileDataStoreFactory,
        http: TrackerHttpClient,
        animeIds: AnimeIdMapper,
        simkl: SimklIdResolver,
        profiles: ProfileManager
    ): WeTrakrTracker = WeTrakrTracker(
        store = store,
        storage = EnhancedSyncStorage(storage, "wetrakr"),
        http = http,
        animeIds = animeIds,
        simkl = simkl,
        activeProfileId = profiles.activeProfileId,
        coroutineScope = trackerScope()
    )

    @Provides
    @Singleton
    fun publicMetaDb(
        store: PublicMetaDbAuthStore,
        storage: ProfileDataStoreFactory,
        http: TrackerHttpClient,
        animeIds: AnimeIdMapper,
        tmdb: TmdbService,
        profiles: ProfileManager
    ): PublicMetaDbTracker = PublicMetaDbTracker(
        store = store,
        storage = EnhancedSyncStorage(storage, "publicmetadb"),
        http = http,
        animeIds = animeIds,
        tmdb = tmdb,
        tmdbApiKey = BuildConfig.TMDB_API_KEY,
        activeProfileId = profiles.activeProfileId,
        coroutineScope = trackerScope()
    )

    /** The three trackers as one list, so each kind of provider below is made the same way. */
    class Trackers(val all: List<RemoteTracker>, private val accountProfileIds: List<StateFlow<Int>>) {
        /** False while a profile switch has not reached every account yet; nothing is known then. */
        fun isReadyFor(profileId: Int): Boolean = accountProfileIds.all { it.value == profileId }

        /** The connected trackers of the profile in use, or null until every account belongs to it. */
        fun connected(activeProfileId: Flow<Int>): Flow<Set<TrackingProviderId>?> = if (all.isEmpty()) flowOf(emptySet()) else combine(
            combine(all.map { it.isAuthenticated }) { it.toList() },
            combine(accountProfileIds) { it.toList() },
            activeProfileId
        ) { authenticated, accountProfiles, profileId ->
            if (accountProfiles.any { it != profileId }) null
            else all.filterIndexed { index, _ -> authenticated[index] }.mapTo(linkedSetOf()) { it.providerId }
        }
    }

    @Provides
    @Singleton
    fun trackers(aniList: AniListTracker, weTrakr: WeTrakrTracker, publicMetaDb: PublicMetaDbTracker): Trackers {
        val scope = trackerScope()
        fun Flow<Int>.held(initial: Int) = stateIn(scope, SharingStarted.Eagerly, initial)
        return Trackers(
            all = listOf(aniList, weTrakr, publicMetaDb),
            accountProfileIds = listOf(
                aniList.authState.map { it.scope.profileId }.held(aniList.authState.value.scope.profileId),
                weTrakr.authState.map { it.scope.profileId }.held(weTrakr.authState.value.scope.profileId),
                publicMetaDb.authState.map { it.scope.profileId }.held(publicMetaDb.authState.value.scope.profileId)
            )
        )
    }

    @Provides
    @Singleton
    @ElementsIntoSet
    fun providers(trackers: Trackers, profiles: ProfileManager): Set<TrackingProvider> =
        trackers.all.mapTo(linkedSetOf()) { EnhancedTrackingProvider(it, profiles.activeProfileId) }

    @Provides
    @Singleton
    @ElementsIntoSet
    fun progressProviders(trackers: Trackers, layout: LayoutPreferenceDataStore): Set<TrackingProgressProvider> =
        trackers.all.mapTo(linkedSetOf()) { EnhancedTrackingProgressProvider(it, layout.nextUpFromFurthestEpisode) }

    @Provides
    @Singleton
    @ElementsIntoSet
    fun libraryProviders(trackers: Trackers, profiles: ProfileManager): Set<TrackingLibraryProvider> =
        trackers.all.mapTo(linkedSetOf()) { EnhancedTrackingLibraryProvider(it, profiles.activeProfileId) }

    @Provides
    @Singleton
    @ElementsIntoSet
    fun historyWriters(trackers: Trackers): Set<TrackingHistoryWriter> =
        trackers.all.mapTo(linkedSetOf()) { EnhancedTrackingHistoryWriter(it) }

    @Provides
    @Singleton
    @ElementsIntoSet
    fun ratingProviders(
        trackers: Trackers,
        settings: TraktSettingsDataStore,
        profiles: ProfileManager
    ): Set<TrackingRatingProvider> = trackers.all.mapTo(linkedSetOf()) {
        EnhancedTrackingRatingProvider(it, settings.ratingSource, profiles.activeProfileId, trackerScope())
    }
}
