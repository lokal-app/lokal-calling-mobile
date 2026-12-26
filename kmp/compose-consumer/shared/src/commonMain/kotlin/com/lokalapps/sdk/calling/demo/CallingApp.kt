package com.lokalapps.sdk.calling.demo

import com.lokalapps.sdk.calling.demo.controller.CallController
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.navigation.*
import com.lokalapps.sdk.calling.demo.presentation.LiveStats
import com.lokalapps.sdk.calling.demo.presentation.view
import com.lokalapps.sdk.calling.demo.providers.DemoProviders
import com.lokalapps.sdk.calling.demo.sdk.*
import com.lokalapps.sdk.calling.demo.ui.*
import com.lokalapps.sdk.calling.demo.ui.components.*
import com.lokalapps.sdk.calling.demo.ui.inspector.*
import com.lokalapps.sdk.calling.demo.ui.screens.*
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.navigation.compose.composable
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.launch

/** The demo's root: collects the controller's state and composes navigation, header, pages and Inspector. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallingApp(controller: CallController, onConnect: (DemoSetup) -> Unit = controller::connect) {
    val state by controller.state.collectAsState()
    val call by controller.currentCall.collectAsState()
    val connection by controller.connection.collectAsState()
    val statsOpen by LiveStats.sheetOpen.collectAsState(false)
    val status by controller.status.collectAsState()
    val providerRows by controller.connections.collectAsState()
    val backup by controller.backendSettings.backup.collectAsState()
    val splitPercent by controller.backendSettings.splitPercent.collectAsState()
    val pickedProviders by controller.pickedProviders.collectAsState()
    val lastSummary by controller.lastSummary.collectAsState()
    val microphoneBlocked by controller.inspector.microphoneBlocked.collectAsState()
    val input by controller.setup.input.collectAsState()
    val timeline by controller.inspector.timeline.collectAsState()
    val onSpeaker by controller.startOnSpeaker.collectAsState()
    val ringtone by controller.ringtone.collectAsState()
    val callOptions by controller.callOptions.collectAsState()
    val users by controller.setup.users.collectAsState()
    val tokenLifetime by controller.backendSettings.tokenLifetime.collectAsState()
    val steps by controller.setup.steps.collectAsState()
    val userStatuses by controller.setup.userStatuses.collectAsState()
    val caller by controller.caller.collectAsState()
    val backState = rememberNavigationEventState(NavigationEventInfo.None)
    val navigation = rememberCallingNavigation(controller, state, call, connection, input.userId)
    val route = navigation.route
    fun requestBack() = navigation.requestBack(state, connection, call?.callId)

    val sheet = rememberBottomSheetScaffoldState()
    val scope = rememberCoroutineScope()
    val inspectorOpen = sheet.bottomSheetState.targetValue == SheetValue.Expanded
    fun toggleInspector() { scope.launch { if (inspectorOpen) sheet.bottomSheetState.partialExpand() else sheet.bottomSheetState.expand() } }
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val callActions = remember(controller) {
        CallActions(controller::mute, controller::speaker, controller::selectAudioRoute, controller::accept, controller::reject, controller::hangup, controller::endAsBackend)
    }

    MaterialTheme(colorScheme = demoColorScheme) {
        val userId = input.userId.orEmpty()
        val partner = input.peerId.orEmpty()
        CallingScaffold(
            sheet = sheet,
            navigationBar = navigationBar,
            inspector = {
                InspectorSheet(timeline, call?.callId, inspectorOpen, ::toggleInspector, controller.inspector::clearTimeline, navigationBar,
                    statePanel = { modifier -> StatePanel(controller, navigationBar, modifier) },
                    testDataPanel = { modifier -> TestDataPanel(controller, navigationBar, modifier) })
            },
            // The call screen has its own header.
            header = if (route == DemoRoute.CALL) null else { {
                // With two providers the header names them; each one's own detail is under its call button.
                val names = pickedProviders.mapNotNull { id -> controller.providerChoices.firstOrNull { it.id == id }?.name }
                val summary = if (names.size > 1) names.joinToString(" + ") else "${names.firstOrNull().orEmpty()} · ${controller.setup.summary(input)}"
                CallingHeader(route, userId, summary, connection, state, timeline, onSpeaker,
                    onBack = ::requestBack.takeIf { route != DemoRoute.USERS })
            } },
            pages = { modifier ->
                DemoNavHost(navigation.controller, startDestination = DemoRoute.USERS.path, modifier = modifier) {
                    composable(DemoRoute.USERS.path) {
                        DemoPage {
                            UserSelection(controller.providerChoices, pickedProviders, controller.backendSettings.missingSetup.takeIf { pickedProviders.isNotEmpty() }, controller::toggleProvider,
                                users, userStatuses.takeIf { controller.backendSettings.capabilities.createsUsers }, controller.setup::createUser, controller.setup::isAddedUser, { id -> controller.setup.selectUser(id); navigation.openCredentials() },
                                controller.setup::addUser, controller.setup::removeUser)
                        }
                    }
                    composable(DemoRoute.CREDENTIALS.path) {
                        DemoPage {
                            ConnectionForm(input, controller.backendSettings.missingSetup, steps, controller.backendSettings.capabilities, controller.setup::retryBackend, controller.setup::createUser,
                                controller.setup.fields, controller.setup.note, controller.setup::manualNote, onSpeaker,
                                controller.configurationError, controller.setup::problemWith, controller.setup::editField,
                                controller.setup::setManualTokens, controller.setup::refreshToken, controller::setStartOnSpeaker, ringtone != null,
                                controller::setTestRingtone, callOptions, controller::setForegroundRinging,
                                controller::setEndCallWhenAppClosed, controller::setHangUpInNotification, tokenLifetime,
                                controller.backendSettings::setTokenLifetime, onConnect,
                                alsoConnects = controller.providerChoices.filter { it.id in pickedProviders.drop(1) && it.problem == null }.map { it.name })
                        }
                    }
                    composable(DemoRoute.CONNECTING.path) {
                        DemoPage { ConnectingPanel(controller::cancelConnection) }
                    }
                    composable(DemoRoute.LOBBY.path) {
                        DemoPage {
                            CallPanel(state, providerRows, userId, partner, users, controller.setup::choosePartner, controller.setup::addUser,
                                backup, controller.backendSettings::setBackup, splitPercent, controller.backendSettings::setSplitPercent,
                                controller::call, controller::callAsBackendPicks)
                        }
                    }
                    composable(DemoRoute.CALL.path) {
                        ActiveCallScreen(state, call?.context, caller, partner, callActions, onBack = ::requestBack)
                    }
                }
                // Right after the NavHost, in the same composition, so it registers after the NavHost's own back
                // handler and takes precedence: toolbar and platform back use the same session-aware policy.
                // Registered at the root instead, the NavHost popped its stack first. The live stats sheet closes first, then an open Inspector.
                NavigationBackHandler(state = backState, isBackEnabled = statsOpen || inspectorOpen || route != DemoRoute.USERS || connection.ready || connection.connecting,
                    onBackCompleted = { if (statsOpen) LiveStats.closeSheet() else if (inspectorOpen) toggleInspector() else requestBack() })
            },
            status = status,
            summary = lastSummary?.let { last -> last.view(DemoProviders.of(last.provider)?.name ?: last.provider.code) },
            onDismissSummary = controller::dismissSummary,
            route = route,
        )
        navigation.confirmation?.let { pending ->
            BackConfirmationDialog(pending, onConfirm = { navigation.confirm(pending) }, onDismiss = navigation::dismissConfirmation)
        }
        if (microphoneBlocked) MicrophoneBlockedDialog(controller.inspector::openMicrophoneSettings, controller.inspector::dismissMicrophoneBlocked)
    }
}
