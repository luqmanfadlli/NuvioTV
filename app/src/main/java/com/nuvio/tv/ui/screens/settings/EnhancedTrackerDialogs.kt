@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.AniListTokenServer
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.livetv.thumbs.SeekrKeyServer
import com.nuvio.tv.livetv.ui.LiveDialog
import com.nuvio.tv.livetv.ui.LiveFocusRow
import com.nuvio.tv.livetv.ui.LiveText
import com.nuvio.tv.livetv.ui.LiveTextField
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.detail.trackingProviderNameRes
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

internal class EnhancedTrackerTexts(
    @param:StringRes val connectedAs: Int,
    @param:StringRes val accountFallback: Int,
    @param:StringRes val connected: Int,
    @param:StringRes val signIn: Int,
    @param:StringRes val syncing: Int
)

internal fun enhancedTrackerTexts(provider: TrackingProviderId): EnhancedTrackerTexts = when (provider) {
    TrackingProviderId.ANILIST -> EnhancedTrackerTexts(
        R.string.settings_anilist_connected_as, R.string.settings_anilist_account_fallback,
        R.string.settings_anilist_connected_description, R.string.settings_anilist_sign_in_description,
        R.string.settings_anilist_syncing
    )
    TrackingProviderId.WETRAKR -> EnhancedTrackerTexts(
        R.string.settings_wetrakr_connected_as, R.string.settings_wetrakr_account_fallback,
        R.string.settings_wetrakr_connected_description, R.string.settings_wetrakr_sign_in_description,
        R.string.settings_wetrakr_syncing
    )
    else -> EnhancedTrackerTexts(
        R.string.settings_publicmetadb_connected_as, R.string.settings_publicmetadb_account_fallback,
        R.string.settings_publicmetadb_connected_description, R.string.settings_publicmetadb_sign_in_description,
        R.string.settings_publicmetadb_syncing
    )
}

internal fun enhancedTrackerLogo(provider: TrackingProviderId): Int = when (provider) {
    TrackingProviderId.ANILIST -> R.drawable.anilist_logo
    TrackingProviderId.WETRAKR -> R.drawable.wetrakr_logo
    else -> R.drawable.publicmetadb_logo
}

@Composable
internal fun enhancedTrackerConnectedLabel(provider: TrackingProviderId, state: EnhancedTrackerUiState): String {
    val texts = enhancedTrackerTexts(provider)
    return stringResource(texts.connectedAs, state.account ?: stringResource(texts.accountFallback))
}

@Composable
internal fun EnhancedTrackerAccountDialog(
    provider: TrackingProviderId,
    state: EnhancedTrackerUiState,
    viewModel: EnhancedTrackersViewModel,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit
) {
    when {
        state.isConnected -> {
            val brand = when (provider) {
                TrackingProviderId.ANILIST -> TrackingDialogBrand.ANILIST
                TrackingProviderId.WETRAKR -> TrackingDialogBrand.WETRAKR
                else -> TrackingDialogBrand.PUBLICMETADB
            }
            val logo = painterResource(enhancedTrackerLogo(provider))
            val texts = enhancedTrackerTexts(provider)
            ConnectedTrackingAccountDialog(brand, logo, onDismiss) {
                ConnectedTrackingAccountContent(
                    brand = brand,
                    logo = logo,
                    logoContentDescription = stringResource(trackingProviderNameRes(provider)),
                    connectedLabel = enhancedTrackerConnectedLabel(provider, state),
                    connectedDescription = stringResource(texts.connected),
                    statusMessage = if (state.isSyncing) stringResource(texts.syncing) else null,
                    errorMessage = state.error?.let { stringResource(it) },
                    isLoading = state.isBusy || state.isSyncing,
                    onDisconnect = onDisconnect,
                    onSync = { viewModel.syncNow(provider) }
                )
            }
        }
        provider == TrackingProviderId.ANILIST -> AniListConnectDialog(state, viewModel, onDismiss)
        provider == TrackingProviderId.WETRAKR -> WeTrakrSignInDialog(state, viewModel, onDismiss)
        else -> PublicMetaDbKeyDialog(state, viewModel, onDismiss)
    }
}

@Composable
private fun WeTrakrSignInDialog(
    state: EnhancedTrackerUiState,
    viewModel: EnhancedTrackersViewModel,
    onDismiss: () -> Unit
) {
    val name = stringResource(R.string.wetrakr_name)
    val connect = { viewModel.connect(TrackingProviderId.WETRAKR) }
    NuvioDialog(onDismiss = onDismiss, title = "", width = 720.dp, titleTextAlign = TextAlign.Center, suppressFirstKeyUp = false) {
        TrackingDeviceAuthContent(
            providerName = name,
            logo = painterResource(R.drawable.wetrakr_logo),
            logoContentDescription = name,
            logoLabel = name,
            qrContentDescription = stringResource(R.string.settings_wetrakr_qr_description),
            instruction = stringResource(R.string.settings_wetrakr_approval_description),
            userCode = state.userCode,
            displayUrl = state.verificationUrl,
            qrUrl = state.verificationUrl,
            expiresAtEpochMs = state.codeExpiresAtEpochMs,
            isLoading = state.isBusy,
            isPolling = state.awaitingApproval,
            credentialsConfigured = true,
            statusMessage = null,
            errorMessage = state.error?.let { stringResource(it) },
            missingCredentialsMessage = stringResource(R.string.settings_wetrakr_missing_credentials),
            onStartConnection = connect,
            onRetryPolling = connect,
            onDismiss = onDismiss
        )
    }
}

@Composable
private fun AniListConnectDialog(
    state: EnhancedTrackerUiState,
    viewModel: EnhancedTrackersViewModel,
    onDismiss: () -> Unit
) {
    var onTv by remember { mutableStateOf(false) }
    if (onTv) {
        AniListSignInDialog(state, viewModel, onDismiss = {
            viewModel.cancel(TrackingProviderId.ANILIST)
            onTv = false
        })
    } else {
        AniListPhoneDialog(state, viewModel, onUseTv = { onTv = true }, onDismiss = onDismiss)
    }
}

@Composable
private fun AniListPhoneDialog(
    state: EnhancedTrackerUiState,
    viewModel: EnhancedTrackersViewModel,
    onUseTv: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val name = stringResource(R.string.anilist_name)
    var address by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    DisposableEffect(Unit) {
        val main = Handler(Looper.getMainLooper())
        val ip = DeviceIpAddress.get(context)
        val server = ip?.let {
            AniListTokenServer.start(context, viewModel.aniListPhoneUrl()) { token ->
                main.postDelayed({ viewModel.submitAniListToken(token) }, 1_000L)
            }
        }
        address = if (ip != null && server != null) server.address(ip) else null
        problem = when {
            ip == null -> R.string.error_network_required
            server == null -> R.string.error_server_ports_unavailable
            else -> null
        }
        onDispose { server?.stop() }
    }
    NuvioDialog(onDismiss = onDismiss, title = "", width = 720.dp, titleTextAlign = TextAlign.Center, suppressFirstKeyUp = false) {
        TrackingProviderWordmark(painterResource(R.drawable.anilist_logo), name, name)
        address?.let { url ->
            val qr = remember(url) { runCatching { QrCodeGenerator.generate(url, 420, margin = 1) }.getOrNull() }
            DialogText(stringResource(R.string.settings_anilist_phone_scan), NuvioTheme.colors.TextSecondary)
            if (qr != null) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = qr.asImageBitmap(),
                        contentDescription = stringResource(R.string.settings_anilist_qr_description),
                        modifier = Modifier.size(160.dp)
                    )
                }
            }
            DialogText(url, NuvioTheme.colors.TextPrimary)
        }
        (problem ?: state.error)?.let { DialogText(stringResource(it), NuvioTheme.colors.Error) }
        SettingsDialogActionRow(horizontalAlignment = Alignment.CenterHorizontally) {
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(text = stringResource(R.string.settings_anilist_use_tv), onClick = onUseTv)
        }
    }
}

@Composable
private fun DialogText(text: String, color: Color) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun AniListSignInDialog(
    state: EnhancedTrackerUiState,
    viewModel: EnhancedTrackersViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val dismiss by rememberUpdatedState(onDismiss)
    val name = stringResource(R.string.anilist_name)
    val hint = stringResource(R.string.settings_anilist_pointer_hint)
    var attempt by remember { mutableStateOf(0) }
    var noBrowser by remember { mutableStateOf(false) }
    var pageOpen by remember { mutableStateOf(true) }
    DisposableEffect(attempt) {
        val url = viewModel.startAniListSignIn()
        val page = url?.let {
            WebSignInDialog.show(
                context = context,
                url = it,
                hint = hint,
                onRedirect = { redirect ->
                    viewModel.onAniListRedirect(redirect).also { answered -> if (answered) pageOpen = false }
                },
                onCancel = { dismiss() }
            )
        }
        noBrowser = url != null && page == null
        pageOpen = page != null
        onDispose { page?.close() }
    }
    if (pageOpen) return
    NuvioDialog(onDismiss = onDismiss, title = "", width = 720.dp, titleTextAlign = TextAlign.Center, suppressFirstKeyUp = false) {
        TrackingDeviceAuthContent(
            providerName = name,
            logo = painterResource(R.drawable.anilist_logo),
            logoContentDescription = name,
            logoLabel = name,
            qrContentDescription = "",
            instruction = "",
            userCode = null,
            displayUrl = null,
            qrUrl = null,
            expiresAtEpochMs = null,
            isLoading = state.isBusy || (state.awaitingApproval && !noBrowser),
            isPolling = false,
            credentialsConfigured = true,
            statusMessage = null,
            errorMessage = if (noBrowser) stringResource(R.string.settings_anilist_no_browser)
            else state.error?.let { stringResource(it) },
            missingCredentialsMessage = stringResource(R.string.settings_anilist_missing_credentials),
            onStartConnection = { attempt++ },
            onRetryPolling = { attempt++ },
            onDismiss = onDismiss
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PublicMetaDbKeyDialog(
    state: EnhancedTrackerUiState,
    viewModel: EnhancedTrackersViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<Int?>(null) }
    var server by remember { mutableStateOf<SeekrKeyServer?>(null) }
    var address by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { server?.stop() } }
    val field = remember { FocusRequester() }
    val connect = remember { FocusRequester() }

    fun submit() {
        message = null
        if (!state.isBusy) viewModel.submitPublicMetaDbKey(input)
    }
    fun showPhone() {
        val ip = DeviceIpAddress.get(context)
        if (ip == null) { message = R.string.error_network_required; return }
        val main = Handler(Looper.getMainLooper())
        val running = server ?: SeekrKeyServer.start(
            context = context,
            label = R.string.settings_publicmetadb_api_key_title,
            parse = { value -> value?.trim()?.takeIf { it.isNotEmpty() && it.none(Char::isWhitespace) } }
        ) { key -> main.postDelayed({ viewModel.submitPublicMetaDbKey(key) }, 1_000L) }
        if (running == null) { message = R.string.error_server_ports_unavailable; return }
        server = running
        address = "http://$ip:${running.listeningPort}${running.path}"
        message = null
    }

    LiveDialog(onDismiss = onDismiss) {
        LiveText(stringResource(R.string.settings_publicmetadb_api_key_title))
        LiveText(
            stringResource(R.string.settings_publicmetadb_api_key_description),
            color = NuvioTheme.colors.TextSecondary,
            maxLines = 4
        )
        Spacer(Modifier.height(12.dp))
        Box(Modifier.onPreviewKeyEvent { event ->
            if (event.key != Key.DirectionDown) false else {
                if (event.type == KeyEventType.KeyDown) connect.requestFocus()
                true
            }
        }) {
            LiveTextField(input, { input = it }, stringResource(R.string.settings_publicmetadb_api_key_label),
                focusRequester = field, password = true, onDone = ::submit)
        }
        if (state.isBusy) {
            LiveText(stringResource(R.string.tracking_connecting_provider, stringResource(R.string.publicmetadb_name)))
        } else {
            (message ?: state.error)?.let { LiveText(stringResource(it), maxLines = 3) }
        }
        address?.let { url ->
            val qr = remember(url) { runCatching { QrCodeGenerator.generate(url, 420, margin = 1) }.getOrNull() }
            Spacer(Modifier.height(12.dp))
            LiveText(stringResource(R.string.iptv_seekr_phone_scan), maxLines = 3)
            if (qr != null) Image(qr.asImageBitmap(), contentDescription = null, modifier = Modifier.size(160.dp))
            LiveText(url, maxLines = 2)
        }
        Spacer(Modifier.height(16.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LiveFocusRow(modifier = Modifier.focusRequester(connect), onClick = ::submit) {
                LiveText(stringResource(R.string.settings_publicmetadb_connect_action))
            }
            LiveFocusRow(onClick = ::showPhone) { LiveText(stringResource(R.string.iptv_seekr_phone)) }
            LiveFocusRow(onClick = onDismiss) { LiveText(stringResource(R.string.action_cancel)) }
        }
    }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { field.requestFocus() }
    }
}
