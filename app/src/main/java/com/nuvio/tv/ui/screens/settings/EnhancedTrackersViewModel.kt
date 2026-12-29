package com.nuvio.tv.ui.screens.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.data.anilist.AniListAuthError
import com.nuvio.tv.data.anilist.AniListTracker
import com.nuvio.tv.data.enhanced.RemoteTracker
import com.nuvio.tv.data.publicmetadb.PublicMetaDbAuthError
import com.nuvio.tv.data.publicmetadb.PublicMetaDbTracker
import com.nuvio.tv.data.wetrakr.WeTrakrAuthError
import com.nuvio.tv.data.wetrakr.WeTrakrTracker
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class EnhancedTrackerUiState(
    val isConnected: Boolean = false,
    val account: String? = null,
    val isBusy: Boolean = false,
    val isSyncing: Boolean = false,
    val awaitingApproval: Boolean = false,
    val userCode: String? = null,
    val verificationUrl: String? = null,
    val codeExpiresAtEpochMs: Long? = null,
    @param:StringRes val error: Int? = null
)

@HiltViewModel
class EnhancedTrackersViewModel @Inject constructor(
    private val aniList: AniListTracker,
    private val weTrakr: WeTrakrTracker,
    private val publicMetaDb: PublicMetaDbTracker,
    profiles: ProfileManager
) : ViewModel() {
    private val aniListState = tracked(aniList, aniList.authState) { auth, connected ->
        EnhancedTrackerUiState(
            isConnected = connected,
            account = auth.viewer?.name,
            isBusy = auth.isBusy,
            awaitingApproval = auth.awaitingApproval,
            error = auth.error?.messageRes()
        )
    }
    private val weTrakrState = tracked(weTrakr, weTrakr.authState) { auth, connected ->
        EnhancedTrackerUiState(
            isConnected = connected,
            account = auth.user?.displayName ?: auth.user?.username,
            isBusy = auth.isBusy,
            awaitingApproval = auth.awaitingApproval,
            userCode = auth.userCode,
            verificationUrl = auth.verificationUrl,
            codeExpiresAtEpochMs = weTrakr.store.pendingAuthorization()?.expiresAtEpochMs,
            error = auth.error?.messageRes()
        )
    }
    private val publicMetaDbState = tracked(publicMetaDb, publicMetaDb.authState) { auth, connected ->
        EnhancedTrackerUiState(
            isConnected = connected,
            account = auth.keyHint,
            isBusy = auth.isBusy,
            error = auth.error?.messageRes()
        )
    }

    val states: StateFlow<Map<TrackingProviderId, EnhancedTrackerUiState>> = combine(
        aniListState, weTrakrState, publicMetaDbState, profiles.activeProfileId
    ) { aniListUi, weTrakrUi, publicMetaDbUi, profileId ->
        fun EnhancedTrackerUiState.of(accountProfileId: Int) =
            if (accountProfileId == profileId) this else EnhancedTrackerUiState()
        linkedMapOf(
            TrackingProviderId.ANILIST to aniListUi.of(aniList.authState.value.scope.profileId),
            TrackingProviderId.WETRAKR to weTrakrUi.of(weTrakr.authState.value.scope.profileId),
            TrackingProviderId.PUBLICMETADB to publicMetaDbUi.of(publicMetaDb.authState.value.scope.profileId)
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PROVIDERS.associateWith { EnhancedTrackerUiState() })

    private fun <T> tracked(
        tracker: RemoteTracker,
        auth: StateFlow<T>,
        read: (T, Boolean) -> EnhancedTrackerUiState
    ): Flow<EnhancedTrackerUiState> =
        combine(auth, tracker.isAuthenticated, tracker.remoteLibrary.changes) { state, connected, _ ->
            val ui = read(state, connected)
            if (!connected) return@combine ui
            val library = tracker.remoteLibrary.snapshot()
            ui.copy(
                isSyncing = library.isLoading,
                error = ui.error ?: library.errorMessage?.let { syncFailedRes(tracker.providerId) }
            )
        }

    fun connect(provider: TrackingProviderId) {
        when (provider) {
            TrackingProviderId.WETRAKR -> viewModelScope.launch(Dispatchers.IO) { weTrakr.connect() }
            TrackingProviderId.PUBLICMETADB -> publicMetaDb.clearError()
            else -> Unit
        }
    }

    fun startAniListSignIn(): String? = aniList.connect()

    fun onAniListRedirect(url: String): Boolean = aniList.handleAuthCallback(url)

    fun aniListPhoneUrl(): String = aniList.phoneAuthorizationUrl()

    fun submitAniListToken(token: String) {
        viewModelScope.launch(Dispatchers.IO) { aniList.connectWithToken(token) }
    }

    fun submitPublicMetaDbKey(key: String) {
        viewModelScope.launch(Dispatchers.IO) { publicMetaDb.connect(key) }
    }

    fun cancel(provider: TrackingProviderId) {
        when (provider) {
            TrackingProviderId.ANILIST -> aniList.cancelAuthorization()
            TrackingProviderId.WETRAKR -> weTrakr.cancelAuthorization()
            TrackingProviderId.PUBLICMETADB -> publicMetaDb.clearError()
            else -> Unit
        }
    }

    fun disconnect(provider: TrackingProviderId) {
        viewModelScope.launch(Dispatchers.IO) {
            when (provider) {
                TrackingProviderId.ANILIST -> aniList.disconnect()
                TrackingProviderId.WETRAKR -> weTrakr.disconnect()
                TrackingProviderId.PUBLICMETADB -> publicMetaDb.disconnect()
                else -> Unit
            }
        }
    }

    fun syncNow(provider: TrackingProviderId) {
        when (provider) {
            TrackingProviderId.ANILIST -> aniList.syncNow()
            TrackingProviderId.WETRAKR -> weTrakr.syncNow()
            TrackingProviderId.PUBLICMETADB -> publicMetaDb.syncNow()
            else -> Unit
        }
    }

    companion object {
        val PROVIDERS = listOf(TrackingProviderId.ANILIST, TrackingProviderId.WETRAKR, TrackingProviderId.PUBLICMETADB)
    }
}

private fun syncFailedRes(provider: TrackingProviderId): Int = when (provider) {
    TrackingProviderId.ANILIST -> R.string.settings_anilist_unavailable
    TrackingProviderId.WETRAKR -> R.string.settings_wetrakr_unavailable
    else -> R.string.settings_publicmetadb_unavailable
}

private fun AniListAuthError.messageRes(): Int = when (this) {
    AniListAuthError.MISSING_CLIENT_ID -> R.string.settings_anilist_missing_credentials
    AniListAuthError.ACCESS_DENIED -> R.string.settings_anilist_auth_denied
    AniListAuthError.INVALID_CALLBACK -> R.string.settings_anilist_auth_invalid
    AniListAuthError.AUTHORIZATION_EXPIRED,
    AniListAuthError.AUTHORIZATION_REVOKED -> R.string.settings_anilist_auth_revoked
}

private fun WeTrakrAuthError.messageRes(): Int = when (this) {
    WeTrakrAuthError.MISSING_CLIENT_ID -> R.string.settings_wetrakr_missing_credentials
    WeTrakrAuthError.REQUEST_FAILED -> R.string.settings_wetrakr_auth_failed
    WeTrakrAuthError.RATE_LIMITED -> R.string.settings_wetrakr_auth_rate_limited
    WeTrakrAuthError.APP_SUSPENDED -> R.string.settings_wetrakr_app_suspended
    WeTrakrAuthError.ACCESS_DENIED -> R.string.settings_wetrakr_auth_denied
    WeTrakrAuthError.CODE_EXPIRED -> R.string.settings_wetrakr_auth_expired
    WeTrakrAuthError.AUTHORIZATION_REVOKED -> R.string.settings_wetrakr_auth_revoked
}

private fun PublicMetaDbAuthError.messageRes(): Int = when (this) {
    PublicMetaDbAuthError.MISSING_KEY -> R.string.settings_publicmetadb_missing_key
    PublicMetaDbAuthError.INVALID_KEY -> R.string.settings_publicmetadb_invalid_key
    PublicMetaDbAuthError.REQUEST_FAILED -> R.string.settings_publicmetadb_request_failed
    PublicMetaDbAuthError.RATE_LIMITED -> R.string.settings_publicmetadb_rate_limited
    PublicMetaDbAuthError.BLOCKED -> R.string.settings_publicmetadb_blocked
    PublicMetaDbAuthError.AUTHORIZATION_REVOKED -> R.string.settings_publicmetadb_auth_revoked
}
