package com.lokalapps.sdk.calling.demo.ui.inspector

import com.lokalapps.sdk.calling.demo.controller.CallController
import com.lokalapps.sdk.calling.demo.backend.BackendCapabilities
import com.lokalapps.sdk.calling.demo.backend.BackendSwitch
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.controller.RequestCounts
import com.lokalapps.sdk.calling.demo.providers.DemoProviders
import com.lokalapps.sdk.calling.demo.providers.ProviderStatus
import com.lokalapps.sdk.calling.demo.push.CancelReason
import com.lokalapps.sdk.calling.demo.push.PushCaller
import com.lokalapps.sdk.calling.demo.sdk.*
import com.lokalapps.sdk.calling.demo.timeline.SdkExchange
import com.lokalapps.sdk.calling.demo.ui.components.*
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lokalapps.sdk.calling.CallContext
import com.lokalapps.sdk.calling.Caller
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.ProviderConnection
import com.lokalapps.sdk.core.permissions.PermissionState
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json

/** The State tab, collected from [controller]. */
@Composable
internal fun StatePanel(controller: CallController, bottomInset: Dp, modifier: Modifier = Modifier) {
    val connection by controller.connection.collectAsState()
    val call by controller.currentCall.collectAsState()
    val state by controller.state.collectAsState()
    val onSpeaker by controller.startOnSpeaker.collectAsState()
    val microphone by controller.inspector.microphonePermission.collectAsState()
    val notifications by controller.inspector.notificationsPermission.collectAsState()
    val fullScreen by controller.inspector.fullScreenPermission.collectAsState()
    val ringing by controller.inspector.canRingInBackground.collectAsState()
    val gameSound by controller.inspector.gameSoundPlaying.collectAsState()
    // The user may change it in the settings at any time, so read it again whenever this tab opens.
    LaunchedEffect(Unit) { controller.inspector.refreshPermissions() }
    val lastConnect by controller.inspector.lastConnect.collectAsState()
    val lastCall by controller.inspector.lastCall.collectAsState()
    var statusJson by remember { mutableStateOf(controller.inspector.providerStatusJson()) }
    val providers by controller.connections.collectAsState()
    val requests by controller.inspector.requestCounts.collectAsState()
    val renewal by controller.backendSettings.tokenRenewal.collectAsState()
    val switches by controller.backendSettings.switches.collectAsState()
    val cancelReason by controller.backendSettings.cancelReason.collectAsState()
    val pushCaller by controller.backendSettings.pushCaller.collectAsState()
    val caller by controller.caller.collectAsState()
    StateContent(
        connection, providers, call?.context, state, onSpeaker, microphone, notifications, fullScreen, ringing, gameSound, lastConnect, lastCall, statusJson,
        onRefreshStatus = { statusJson = controller.inspector.providerStatusJson() },
        configurableProviders = controller.inspector.configurableProviders,
        configurableProvidersJson = controller.inspector.configurableProvidersJson,
        requests = requests,
        onAskMicrophone = controller.inspector::askMicrophone,
        onAskMicrophoneTwice = controller.inspector::askMicrophoneTwice,
        onAskNotifications = controller.inspector::askNotifications,
        onAskFullScreen = controller.inspector::askFullScreen,
        onOpenMicrophoneSettings = controller.inspector::openMicrophoneSettings,
        onGameSound = controller.inspector::setGameSound,
        onShutdownSdk = controller::shutdownSdk,
        onDisconnect = controller::disconnect,
        renewal = renewal,
        onRenewal = controller.backendSettings::setTokenRenewal,
        capabilities = controller.backendSettings.capabilities,
        switches = switches,
        onSwitch = controller.backendSettings::setSwitch,
        cancelReason = cancelReason,
        onCancelReason = controller.backendSettings::setCancelReason,
        pushCaller = pushCaller,
        onPushCaller = controller.backendSettings::setPushCaller,
        caller = caller,
        bottomInset = bottomInset,
        modifier = modifier,
        extra = { CallOptionsCard(controller); AcceptCheckCard(controller, onReconnect = controller::reconnect); SummaryUploadCard(controller) },
    )
}

/**
 * What the SDK holds right now, value by value, exactly as it reports it. A card is outlined in blue for a moment
 * when its value changes. [call] is the current or last call's context; [state] counts only when there is one.
 */
@Composable
private fun StateContent(
    connection: ProviderConnection,
    /** The picked providers, each with its login. */
    providers: List<ProviderStatus>,
    call: CallContext?,
    state: CallState,
    startOnSpeaker: Boolean,
    microphone: PermissionState,
    notifications: PermissionState,
    fullScreen: PermissionState,
    ringing: Boolean,
    gameSound: Boolean,
    lastConnect: SdkExchange?,
    lastCall: SdkExchange?,
    /** `providerStatus()` as the JSON text the backend reads. */
    providerStatusJson: String,
    onRefreshStatus: () -> Unit,
    configurableProviders: String,
    configurableProvidersJson: String,
    requests: RequestCounts,
    onAskMicrophone: () -> Unit,
    onAskMicrophoneTwice: () -> Unit,
    onAskNotifications: () -> Unit,
    onAskFullScreen: () -> Unit,
    onOpenMicrophoneSettings: () -> Unit,
    onGameSound: (Boolean) -> Unit,
    onShutdownSdk: () -> Unit,
    onDisconnect: () -> Unit,
    renewal: TokenRenewal,
    onRenewal: (TokenRenewal) -> Unit,
    capabilities: BackendCapabilities,
    switches: List<BackendSwitch>,
    onSwitch: (String, Boolean) -> Unit,
    cancelReason: CancelReason,
    onCancelReason: (CancelReason) -> Unit,
    pushCaller: PushCaller,
    onPushCaller: (PushCaller) -> Unit,
    caller: Caller,
    bottomInset: Dp,
    modifier: Modifier,
    /** More cards, shown above the backend's switches. */
    extra: @Composable () -> Unit = {},
) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp + bottomInset),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // One card for each picked provider. With none picked, the provider on screen's.
        connectionCards(providers, DemoProviders.selected.provider, connection).forEach { (code, login) ->
            ValueCard("connections[$code]", "The login: its state, and why it failed if it did.", login.toJson().pretty())
        }
        ValueCard("currentCall.state", "The current or last call: phase or outcome, mic, route and duration.",
            call?.let { state.toJson().pretty() }, emptyMessage = "No call yet.")
        ValueCard("currentCall.context", "Who and what the call is: its ID, provider data and metadata.",
            call?.toJson()?.pretty(), emptyMessage = "No call yet.")
        ValueCard("currentCall.caller", "Who is calling, as the SDK shows it: the ring push's name and photo, else the metadata's name. Empty for an outgoing call.",
            call?.let { caller.toJson().pretty() }, emptyMessage = "No call yet.")
        ExchangeCard("LokalCallingSdk.connect()", "The last connect: it takes no data. Shows what the connect request provider gave the SDK, and what connect() did for each provider.", lastConnect,
            "Not connected yet.")
        ExchangeCard("LokalCallingSdk.call()", "The last outgoing call: the exact request and the handle it returned.", lastCall,
            "No outgoing call yet.")
        ValueCard("configurableProviders()", "Which providers this app includes that connect data can set up, connected or not. The connect request provider gets it too, to send to the backend.", configurableProviders)
        ValueCard("configurableProvidersJson()", "The same list as the backend reads it. Sent when asking for connect data.", configurableProvidersJson)
        ValueCard("providerStatus()", "Which providers can take a call right now: available are connected; unavailable say why, such as not_connected. Send it when starting a call.", Json.parseToJsonElement(providerStatusJson).pretty(), action = {
            TextButton(onClick = onRefreshStatus) {
                Text("Refresh", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        })
        ValueCard("providerStatusJson()", "The status as the backend reads it. Send this when starting a call.", providerStatusJson)
        ValueCard("Permissions and settings", "Lokal Core's permission states, and the app-wide speaker choice. DENIED: it's off, and a request takes its next step, the dialog or a settings page. UNAVAILABLE: the app's build isn't set up for it. canRingInBackground false: notifications or the Incoming calls channel are off. gameSound: a game's music, looping, to hear how a call meets it.",
            "microphone: $microphone\nnotifications: $notifications\nfullScreen: $fullScreen" +
                "\nstartOnSpeaker: $startOnSpeaker\ncanRingInBackground: $ringing\ngameSound: ${if (gameSound) "playing" else "off"}", action = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = onAskMicrophone) {
                        Text("Ask for mic", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    // Two requests at once, for test D8.
                    TextButton(onClick = onAskMicrophoneTwice) {
                        Text("Ask twice (D8)", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = onAskNotifications) {
                        Text("Ask notifications", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    // Opens the system setting when full-screen calls aren't allowed.
                    TextButton(onClick = onAskFullScreen) {
                        Text("Full screen settings", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = onOpenMicrophoneSettings) {
                        Text("Open mic settings", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    // A game's own sound, looping, to hear how a call meets it.
                    TextButton(onClick = { onGameSound(!gameSound) }) {
                        Text(if (gameSound) "Stop game sound" else "Play game sound", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    // Shuts the SDK down but keeps the demo, for test E10. Connect again afterwards.
                    TextButton(onClick = onShutdownSdk) {
                        Text("Shut down SDK (E10)", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    // disconnect() even in a call, which the lobby's Disconnect can't. The other phone should end REMOTE_HANGUP.
                    TextButton(onClick = onDisconnect) {
                        Text("Disconnect (in a call)", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            })
        TokenAnswers(renewal, onRenewal, capabilities)
        extra()
        if (switches.isNotEmpty()) BackendSwitches(switches, onSwitch)
        DemoCard {
            Text("Pushes", color = DemoColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("What this phone's pushes say, as the backend would send them. The ring push's name and photo come before the call metadata's name on the other phone.",
                Modifier.padding(top = 4.dp), color = DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).switchRow(pushCaller.name, { onPushCaller(pushCaller.copy(name = it)) }), verticalAlignment = Alignment.CenterVertically) {
                Text("Ring push names the caller", Modifier.weight(1f), color = DemoColors.Ink, fontSize = 13.sp)
                androidx.compose.material3.Switch(pushCaller.name, null)
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).switchRow(pushCaller.photo, { onPushCaller(pushCaller.copy(photo = it)) }), verticalAlignment = Alignment.CenterVertically) {
                Text("Ring push sends a photo", Modifier.weight(1f), color = DemoColors.Ink, fontSize = 13.sp)
                androidx.compose.material3.Switch(pushCaller.photo, null)
            }
            Text("Cancel push says", Modifier.padding(top = 8.dp), color = DemoColors.Ink, fontSize = 13.sp)
            ChipRow(CancelReason.entries.map { it.label to (it == cancelReason) }) { onCancelReason(CancelReason.entries[it]) }
        }
        ValueCard("Credential requests", "${requests.text} The SDK's last token request is below.", requests.lastCredentialRequest,
            emptyMessage = "No token request yet.")
    }
}

/**
 * The State tab's login cards: each picked provider's code with its connection, one a provider. With none picked,
 * the [selected] provider's [fallback], so the tab always shows a login.
 */
internal fun connectionCards(providers: List<ProviderStatus>, selected: CallingProvider, fallback: ProviderConnection): List<Pair<String, ProviderConnection>> =
    providers.distinctBy { it.provider }.map { it.provider.code to it.connection }.ifEmpty { listOf(selected.code to fallback) }

/** How the demo answers the SDK's token requests: renewals, and an answered call's audio token. */
@Composable
private fun TokenAnswers(renewal: TokenRenewal, onRenewal: (TokenRenewal) -> Unit, capabilities: BackendCapabilities) {
    DemoCard {
        Text("Token answers", color = DemoColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text("When the SDK asks for tokens, to renew them or for an answered call. Applies from the next request.",
            Modifier.padding(top = 4.dp), color = DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
        // Only the answers this provider's backend can give.
        val answers = TokenAnswer.entries.filter { it != TokenAnswer.INVALID || capabilities.invalidTokens }
        ChipRow(answers.map { it.label to (renewal.answer == it) }) { index -> onRenewal(renewal.copy(answer = answers[index])) }
        if (capabilities.tokenLifetime) {
            Text("Fresh tokens last", Modifier.padding(top = 8.dp, bottom = 4.dp), color = DemoColors.Ink, fontSize = 13.sp)
            LifetimeChips(renewal.lifetimeSeconds, RENEWAL_LIFETIMES) { seconds ->
                onRenewal(renewal.copy(lifetimeSeconds = seconds))
            }
        }
    }
}

/** The backend's test switches, such as making a job fail, to test Retry and the failure messages. */
@Composable
private fun BackendSwitches(switches: List<BackendSwitch>, onSwitch: (String, Boolean) -> Unit) {
    DemoCard {
        Text("Backend switches", color = DemoColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text("Make the backend's jobs fail, to test Retry and its messages. Applies from the next job.",
            Modifier.padding(top = 4.dp), color = DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
        switches.forEach { switch ->
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).switchRow(switch.on, { onSwitch(switch.key, it) }), verticalAlignment = Alignment.CenterVertically) {
                Text(switch.label, Modifier.weight(1f), color = DemoColors.Ink, fontSize = 13.sp)
                androidx.compose.material3.Switch(switch.on, null)
            }
        }
    }
}

@Composable
internal fun ChipRow(chips: List<Pair<String, Boolean>>, onClick: (Int) -> Unit) {
    Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        chips.forEachIndexed { index, (label, selected) ->
            FilterChip(selected = selected, onClick = { onClick(index) }, label = { Text(label, fontSize = 12.sp) })
        }
    }
}

/** A request and its exact result, with the time it was made. */
@Composable
private fun ExchangeCard(name: String, about: String, exchange: SdkExchange?, emptyMessage: String) {
    ValueCard(name, about, exchange?.output?.pretty(), emptyMessage, input = exchange?.input?.pretty(), time = exchange?.time)
}

/**
 * One value in a card: its name, what it is, and the value itself on navy, shown by default.
 * When [value] changes, the card is outlined in blue and says so for three seconds.
 */
@Composable
private fun ValueCard(
    name: String,
    about: String,
    value: String?,
    emptyMessage: String = "Nothing yet.",
    input: String? = null,
    time: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    var shown by remember { mutableStateOf(true) }
    var changed by remember { mutableStateOf(false) }
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(value) {
        // The first value is not a change.
        if (!seen) { seen = true; return@LaunchedEffect }
        changed = true
        delay(3_000)
        changed = false
    }
    DemoCard(border = if (changed) DemoColors.Blue else DemoColors.Line) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, color = DemoColors.Ink, fontFamily = FontFamily.Monospace, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(if (changed) "Changed just now" else about, Modifier.padding(top = 3.dp),
                    color = if (changed) DemoColors.Blue else DemoColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
            }
            action?.invoke()
        }
        if (value == null) Text(emptyMessage, Modifier.padding(top = 10.dp), color = DemoColors.Muted, fontSize = 13.sp)
        else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { shown = !shown }, contentPadding = PaddingValues(end = 12.dp)) {
                    Text(if (shown) "Hide raw" else "Show raw", color = DemoColors.Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                CopyAction { listOfNotNull(input, value).joinToString("\n\n") }
                if (time != null) Text("at $time UTC", Modifier.padding(start = 8.dp), color = DemoColors.Muted,
                    fontFamily = FontFamily.Monospace, fontSize = 10.sp)
            }
            if (shown) {
                input?.let { RawLabel("Submitted input"); CodeBlock(it) }
                if (input != null) RawLabel("Output")
                CodeBlock(value)
            }
        }
    }
}

@Composable
private fun RawLabel(text: String) {
    Text(text, Modifier.padding(top = 10.dp), color = DemoColors.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
}
