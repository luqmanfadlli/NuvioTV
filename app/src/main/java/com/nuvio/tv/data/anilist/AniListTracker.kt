package com.nuvio.tv.data.anilist

import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.enhanced.RemoteTracker
import com.nuvio.tv.data.enhanced.TrackerHttpClient
import com.nuvio.tv.data.enhanced.encodeURLParameter
import com.nuvio.tv.data.repository.EpisodeMappingEntry
import com.nuvio.tv.data.repository.SimklIdResolver
import com.nuvio.tv.data.simkl.SimklAnimeIdPreference
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AniListTracker internal constructor(
    val store: AniListAuthStore,
    storage: AniListSyncStorage,
    http: TrackerHttpClient,
    simkl: SimklIdResolver,
    simklEnabled: Boolean,
    animeIdPreference: StateFlow<SimklAnimeIdPreference>,
    seriesEpisodes: suspend (contentId: String) -> List<EpisodeMappingEntry>,
    activeProfileId: StateFlow<Int>,
    private val coroutineScope: CoroutineScope,
) : RemoteTracker {
    override val providerId = TrackingProviderId.ANILIST
    override val displayName = "AniList"
    private val api = AniListApiClient(store, http)
    private val resolver = AniListIdResolver(api, http, simkl, simklEnabled)
    private val sync = AniListSyncRepository(storage, store, api, resolver, activeProfileId, coroutineScope, animeIdPreference)
    private val writes = AniListTrackingWrites(sync, api, resolver)
    override val remoteProgress =
        AniListTrackingProgressProvider(sync, store, activeProfileId, coroutineScope, seriesEpisodes, ::ensureLoaded)
    override val remoteLibrary = AniListTrackingLibraryProvider(sync, writes, ::ensureLoaded)
    override val remoteRatings = AniListRatingsProvider(sync, writes)
    override val remoteScrobbler = writes
    override val remoteHistory = writes
    val authState: StateFlow<AniListAuthState> = store.state
    override val isAuthenticated: StateFlow<Boolean> = combine(store.state, activeProfileId) { state, profileId ->
        state.isAuthenticated && state.scope.profileId == profileId
    }.stateIn(coroutineScope, SharingStarted.Eagerly, store.state.value.isAuthenticated && store.scope().profileId == activeProfileId.value)

    fun hasRequiredCredentials(): Boolean = AniListConfig.isConfigured

    fun connect(): String? {
        ensureLoaded()
        if (!hasRequiredCredentials()) return null
        if (store.state.value.isAuthenticated) return null
        store.beginAuthorization(store.scope())
        return authorizationUrl()
    }

    fun pendingAuthorizationUrl(): String? =
        if (hasRequiredCredentials() && store.state.value.awaitingApproval) authorizationUrl() else connect()

    fun cancelAuthorization() {
        store.cancelAuthorization(store.scope())
    }

    fun disconnect() {
        store.clearAuth(store.scope())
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

    fun handleAuthCallback(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith(AniListConfig.REDIRECT_URI, ignoreCase = true)) return false
        val remainder = trimmed.substring(AniListConfig.REDIRECT_URI.length)
        if (remainder.isNotEmpty() && remainder.first() !in setOf('#', '?', '/')) return false
        ensureLoaded()
        val scope = store.scope()
        if (!store.isPending()) return true
        val parameters = parseCallbackParameters(remainder)
        if (parameters["error"] != null) {
            store.cancelAuthorization(scope, AniListAuthError.ACCESS_DENIED)
            return true
        }
        val token = parameters["access_token"]?.takeIf(String::isNotBlank)
        if (token == null) {
            store.cancelAuthorization(scope, AniListAuthError.INVALID_CALLBACK)
            return true
        }
        val expiresIn = parameters["expires_in"]?.toLongOrNull()?.takeIf { it > 0L }
        val nowMs = System.currentTimeMillis()
        val expiresAt = expiresIn?.let { nowMs + it * 1_000L }
        finishAuthorization(token, expiresAt, scope)
        return true
    }

    fun phoneAuthorizationUrl(): String = authorizationUrl(AniListConfig.PHONE_CLIENT_ID)

    fun connectWithToken(token: String) {
        ensureLoaded()
        if (store.state.value.isAuthenticated) return
        finishAuthorization(token, expiresAt = null, scope = store.scope())
    }

    private fun finishAuthorization(token: String, expiresAt: Long?, scope: AniListAuthScope) {
        if (!store.authorize(token, expiresAt, scope)) return
        val authorizedScope = store.scope()
        coroutineScope.launch {
            store.setBusy(true, authorizedScope)
            try {
                val viewer = api.viewer(authorizedScope)
                store.saveViewer(viewer, authorizedScope)
                sync.refresh(TrackingRefreshIntent.INVALIDATED)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            } finally {
                store.setBusy(false, store.scope())
            }
        }
    }

    private fun ensureLoaded() = store.refreshExpiry()

    private fun authorizationUrl(clientId: String = AniListConfig.CLIENT_ID): String =
        "${AniListConfig.AUTHORIZE_URL}?client_id=${clientId.encodeURLParameter()}&response_type=token"

    private fun parseCallbackParameters(remainder: String): Map<String, String> {
        val parts = buildList {
            remainder.substringAfter('?', "").substringBefore('#').takeIf(String::isNotBlank)?.let(::add)
            remainder.substringAfter('#', "").takeIf(String::isNotBlank)?.let(::add)
        }
        return parts.flatMap { it.split('&') }
            .mapNotNull { pair ->
                val key = pair.substringBefore('=').trim()
                if (key.isBlank()) return@mapNotNull null
                val value = pair.substringAfter('=', "")
                key to runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            }
            .toMap()
    }
}
