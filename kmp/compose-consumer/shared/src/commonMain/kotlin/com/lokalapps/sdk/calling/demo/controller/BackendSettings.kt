package com.lokalapps.sdk.calling.demo.controller

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.*
import com.lokalapps.sdk.calling.demo.push.CancelReason
import com.lokalapps.sdk.calling.demo.push.PushCaller
import com.lokalapps.sdk.calling.demo.sdk.*
import com.lokalapps.sdk.calling.demo.timeline.*

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.JsonPrimitive

/** How the backend the demo plays behaves: token lifetime, how it answers the SDK's token requests, and its test switches. */
@OptIn(ExperimentalCoroutinesApi::class)
class BackendSettings internal constructor(private val session: DemoSession, private val setup: SetupController) {
    private val backend get() = session.backend
    /** What the selected provider's backend needs and lets the tester do. */
    val capabilities: BackendCapabilities get() = session.capabilities
    /** How to set the selected provider up, while this build can't use it: its name, why, and the guide. Else null. */
    internal val missingSetup: MissingSetup? get() = backend.configurationError?.let { MissingSetup(session.provider.name, it, backend.setupGuide) }

    private val lifetime = MutableStateFlow(backend.lifetimeSeconds)
    /** How long generated tokens last, in seconds. */
    val tokenLifetime: StateFlow<Int> = lifetime.asStateFlow()
    /** Short lifetimes test renewal and expiry. Applies to the tokens made from now on, including the SDK's renewals. */
    fun setTokenLifetime(seconds: Int) {
        backend.lifetimeSeconds = seconds
        lifetime.value = seconds
        setup.reissue()
        session.documents.reset(TestDocument.TOKENS)
        DemoTimeline.answer("token lifetime", JsonPrimitive("$seconds s"), true)
    }
    /** Another provider was picked: its own lifetime applies. */
    internal fun providerChanged() { lifetime.value = backend.lifetimeSeconds }

    private val renewalChoice = MutableStateFlow(TokenRenewal())
    /** How the demo answers the SDK's token requests. Changeable mid-call, to test renewal and its failures. */
    val tokenRenewal: StateFlow<TokenRenewal> = renewalChoice.asStateFlow()
    fun setTokenRenewal(renewal: TokenRenewal) {
        renewalChoice.value = renewal
        DemoTimeline.answer("token answers", JsonPrimitive("${renewal.answer.label}, lasting ${renewal.lifetimeSeconds?.let { "$it s" } ?: "as the first token"}"), true)
    }

    private val cancelChoice = MutableStateFlow(CancelReason.CANCELLED)
    /** What this phone's cancel pushes say, to test how the other phone's ringing call ends. */
    internal val cancelReason: StateFlow<CancelReason> = cancelChoice.asStateFlow()
    internal fun setCancelReason(reason: CancelReason) {
        cancelChoice.value = reason
        DemoTimeline.answer("cancel push reason", JsonPrimitive(reason.code ?: "none"), true)
    }

    private val callerChoice = MutableStateFlow(PushCaller())
    /** Whether this phone's ring pushes name the caller and send a photo. */
    internal val pushCaller: StateFlow<PushCaller> = callerChoice.asStateFlow()
    internal fun setPushCaller(choice: PushCaller) {
        callerChoice.value = choice
        DemoTimeline.answer("ring push caller", JsonPrimitive("name ${if (choice.name) "on" else "off"}, photo ${if (choice.photo) "on" else "off"}"), true)
    }

    /** The selected backend's test switches, such as making a job fail. */
    internal val switches: StateFlow<List<BackendSwitch>> = DemoProviders.selection.flatMapLatest { it.backend.switches }
        .stateIn(session.scope, SharingStarted.Eagerly, emptyList())
    internal fun setSwitch(key: String, on: Boolean) {
        backend.setSwitch(key, on)
        DemoTimeline.answer("backend switch", JsonPrimitive("$key = $on"), true)
    }
}
