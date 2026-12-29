package com.lokalapps.sdk.calling.reactnative

import com.lokalapps.sdk.calling.CallStepHandler
import com.lokalapps.sdk.calling.CallSummaryUpload
import com.lokalapps.sdk.calling.CallSummaryUploader
import com.lokalapps.sdk.calling.CallingCredentialProvider
import com.lokalapps.sdk.calling.ConnectRequest
import com.lokalapps.sdk.calling.ConnectRequestProvider
import com.lokalapps.sdk.calling.CredentialAnswer
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.StepAnswer
import com.lokalapps.sdk.core.reactnative.questions.JsAnswerException
import com.lokalapps.sdk.core.reactnative.questions.JsQuestions
import com.lokalapps.sdk.core.reactnative.json.toBridgeMap
import com.lokalapps.sdk.core.reactnative.json.toJsonObject

/**
 * The SDK's connect request and credential providers, call step handler and call summary uploader, answered by JS through Core's
 * [JsQuestions]. The SDK may ask before JS runs: when a connection drops for good, for a call push, and for a call
 * accepted from its notification. Making the questions at app start ([CallingJsInitializer]) gives the SDK these
 * stand-ins; Core starts JS if needed and waits for its answer. Calling.ts answers the same keys.
 */
internal object JsProviders {
    private val connectRequestStandIn: ConnectRequestProvider = ConnectRequestProvider { providers ->
        connectRequest(connectRequests.ask(mapOf("providers" to providers.toBridgeRecord())))
    }

    private val credentialStandIn: CallingCredentialProvider = CallingCredentialProvider { request ->
        credentialAnswer(credentials.ask(mapOf("provider" to request.provider.code, "data" to request.data.toBridgeMap())), request.provider.code)
    }

    // Until JS answers, and while it may, the SDK asks the stand-ins. When JS removes its function, the SDK has no
    // provider, as on Kotlin.
    private val connectRequests: JsQuestions = JsQuestions("calling.connectRequest") { available ->
        LokalCallingSdk.setConnectRequestProvider(if (available) connectRequestStandIn else null)
    }

    private val credentials: JsQuestions = JsQuestions("calling.credentials") { available ->
        LokalCallingSdk.setCredentialProvider(if (available) credentialStandIn else null)
    }

    private val stepStandIn = CallStepHandler { step ->
        val payload = mapOf("kind" to step.kind.name, "call" to step.call.toBridgeRecord(),
            "reason" to step.reason?.name, "error" to step.error?.toBridgeRecord())
        stepAnswer(steps.ask(payload), step.kind.name)
    }

    // The handler is optional, so this question is too: before JS runs, Core says whether the app's JS had a handler
    // when it last set or removed one. The stand-in is given only then: otherwise every accept would wait for a JS
    // function that never comes.
    private val steps: JsQuestions = JsQuestions("calling.callStep", optional = true) { available ->
        LokalCallingSdk.setCallStepHandler(if (available) stepStandIn else null)
    }

    private val uploadStandIn = CallSummaryUploader { summaryJson -> summaryUpload(uploads.ask(mapOf("json" to summaryJson))) }

    // Optional, as the step handler is. An app whose JS set an uploader keeps its summaries in a launch where JS
    // hasn't run yet, as for a call that woke the app; they wait for JS to set it again.
    private val uploads: JsQuestions = JsQuestions("calling.callSummaryUpload", optional = true) { available ->
        LokalCallingSdk.setCallSummaryUploader(if (available) uploadStandIn else null)
    }

    /** At app start: making this object makes its questions, which give the SDK its stand-ins. */
    fun start() = Unit
}

// What JS answered, read for the SDK. Apart from JsProviders, so tests can reach them without the live SDK.

/** JS's connect data. None means none, as when the user is logged out; data the SDK can't read throws. */
internal fun connectRequest(data: Map<String, Any?>?): ConnectRequest? = data?.let { ConnectRequest.fromJson(it.toJsonObject()) }

/** JS's credentials for [provider]. JS must answer something: a provider asks only when it needs a token. */
internal fun credentialAnswer(data: Map<String, Any?>?, provider: String): CredentialAnswer =
    CredentialAnswer.fromJson((data ?: throw JsAnswerException("JS gave no credentials for $provider.")).toJsonObject())

/** JS's answer to the [kind] step: exactly "go" or "stop". */
internal fun stepAnswer(data: Map<String, Any?>?, kind: String): StepAnswer = when (val answer = data?.get("answer")) {
    "go" -> StepAnswer.GO
    "stop" -> StepAnswer.STOP
    else -> throw JsAnswerException("JS answered the $kind step with $answer, not 'go' or 'stop'.")
}

/** JS's answer to an upload: exactly "sent", "try_later" or "give_up". Anything else throws, which the SDK takes as try later. */
internal fun summaryUpload(data: Map<String, Any?>?): CallSummaryUpload = when (val answer = data?.get("answer")) {
    "sent" -> CallSummaryUpload.SENT
    "try_later" -> CallSummaryUpload.TRY_LATER
    "give_up" -> CallSummaryUpload.GIVE_UP
    else -> throw JsAnswerException("JS answered a call summary upload with $answer, not 'sent', 'try_later' or 'give_up'.")
}
