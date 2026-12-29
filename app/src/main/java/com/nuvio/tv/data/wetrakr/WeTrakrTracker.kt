package com.nuvio.tv.data.wetrakr

import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.enhanced.AnimeIdMapper
import com.nuvio.tv.data.enhanced.RemoteTracker
import com.nuvio.tv.data.enhanced.TrackerHttpClient
import com.nuvio.tv.data.repository.SimklIdResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class WeTrakrTracker(
    val store: WeTrakrAuthStore,
    storage: WeTrakrSyncStorage,
    http: TrackerHttpClient,
    animeIds: AnimeIdMapper,
    simkl: SimklIdResolver,
    activeProfileId: StateFlow<Int>,
    private val coroutineScope: CoroutineScope,
) : RemoteTracker {
    override val providerId = TrackingProviderId.WETRAKR
    override val displayName = "WeTrakr"
    private val api = WeTrakrApiClient(store, http)
    private val sync = WeTrakrSyncRepository(storage, store, api, activeProfileId, coroutineScope)
    private val writes = WeTrakrTrackingWrites(sync, api, animeIds)
    override val remoteProgress =
        WeTrakrTrackingProgressProvider(sync, api, store, activeProfileId, coroutineScope, ::ensureLoaded)
    override val remoteLibrary = WeTrakrTrackingLibraryProvider(sync, writes, ::ensureLoaded)
    override val remoteRatings = WeTrakrRatingsProvider(sync, api, writes, animeIds, simkl)
    override val remoteScrobbler = writes
    override val remoteHistory = writes
    val authState: StateFlow<WeTrakrAuthState> = store.state
    private val pollLock = Any()
    private var pollJob: Job? = null
    override val isAuthenticated: StateFlow<Boolean> = combine(store.state, activeProfileId) { state, profileId ->
        state.isAuthenticated && state.scope.profileId == profileId
    }.stateIn(coroutineScope, SharingStarted.Eagerly, store.state.value.isAuthenticated && store.scope().profileId == activeProfileId.value)

    fun hasRequiredCredentials(): Boolean = WeTrakrConfig.isConfigured

    suspend fun connect(): String? {
        ensureLoaded()
        val scope = store.scope()
        if (!hasRequiredCredentials()) {
            store.setError(WeTrakrAuthError.MISSING_CLIENT_ID, scope)
            return null
        }
        if (store.state.value.isAuthenticated) return null
        if (store.pendingAuthorization() != null) {
            startPolling()
            return null
        }
        store.setBusy(true, scope)
        try {
            val pending = api.requestDeviceCode()
            if (store.beginAuthorization(pending, scope)) startPolling()
        } catch (error: CancellationException) {
            throw error
        } catch (error: WeTrakrAuthException) {
            store.setError(error.error, scope)
        } catch (_: Exception) {
            store.setError(WeTrakrAuthError.REQUEST_FAILED, scope)
        } finally {
            store.setBusy(false, scope)
        }
        return null
    }

    fun pendingAuthorizationUrl(): String? = store.pendingAuthorization()?.verificationUrl

    fun cancelAuthorization() {
        stopPolling()
        store.cancelAuthorization(store.scope())
    }

    fun disconnect() {
        stopPolling()
        val accessToken = store.accessToken()
        val refreshToken = store.refreshToken()
        store.clearAuth(store.scope())
        coroutineScope.launch {
            try {
                api.logout(accessToken, refreshToken)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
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

    init {
        // A code that is still valid keeps being polled after a restart and when its profile returns.
        coroutineScope.launch {
            store.state.map { it.scope }.distinctUntilChanged().collect {
                stopPolling()
                ensureLoaded()
            }
        }
    }

    private fun ensureLoaded() {
        store.refreshExpiry()
        if (!store.state.value.isAuthenticated && store.pendingAuthorization() != null) startPolling()
    }

    private fun startPolling() = synchronized(pollLock) {
        if (pollJob?.isActive == true) return@synchronized
        val scope = store.scope()
        pollJob = coroutineScope.launch {
            var intervalSeconds = store.pendingAuthorization()?.intervalSeconds ?: return@launch
            while (true) {
                delay(intervalSeconds * 1_000L)
                if (!store.isCurrent(scope)) return@launch
                val pending = store.pendingAuthorization()
                if (pending == null) {
                    store.refreshExpiry()
                    return@launch
                }
                val result = try {
                    api.pollDeviceToken(pending.deviceCode)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    WeTrakrDevicePoll.Pending
                }
                when (result) {
                    WeTrakrDevicePoll.Pending -> Unit
                    WeTrakrDevicePoll.SlowDown -> intervalSeconds = (intervalSeconds + 5L).coerceAtMost(60L)
                    is WeTrakrDevicePoll.Finished -> {
                        store.cancelAuthorization(scope, result.error)
                        return@launch
                    }
                    is WeTrakrDevicePoll.Approved -> {
                        if (store.authorize(result.tokens, scope)) coroutineScope.launch { onAuthorized() }
                        return@launch
                    }
                }
            }
        }
    }

    private fun stopPolling() = synchronized(pollLock) {
        pollJob?.cancel()
        pollJob = null
    }

    private suspend fun onAuthorized() {
        val scope = store.scope()
        store.setBusy(true, scope)
        try {
            val user = api.account(scope)
            store.saveUser(user, scope)
            sync.refresh(TrackingRefreshIntent.INVALIDATED)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
        } finally {
            store.setBusy(false, store.scope())
        }
    }
}
