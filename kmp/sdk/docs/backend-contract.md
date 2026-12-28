# The backend contract

What your backend and the SDK exchange through the app.

## Checking the accept with your backend

`LokalCallingSdk.setCallStepHandler(handler)` lets your backend check each accept, for example to mark the booking answered, or to refuse a booking that has already closed. Set it with the credential provider, in your `Application` class: a call can be accepted from its notification, or in CallKit, with no screen open.

```kotlin
LokalCallingSdk.setCallStepHandler { step ->
    when (step.kind) {
        CallStep.Kind.ACCEPT -> if (backend.accepted(step.call.callId)) StepAnswer.GO else StepAnswer.STOP
        CallStep.Kind.NOT_CONNECTED -> { backend.notConnected(step.call.callId, step.reason, step.error); StepAnswer.GO }
    }
}
```

- **`ACCEPT`:** the user accepted, in your app, from the notification or in CallKit. `GO` lets the call go on. `STOP` ends it as `REFUSED` on both phones. A throw, or no answer within `call_step_timeout_millis` (10 s by default), fails it with `PROVIDER_FAILURE` or `TIMEOUT`. The backend's `call_step_mode` says when the SDK answers:
  - **`parallel`** (the default): the SDK doesn't wait. It answers and joins the audio at once, and asks your handler at the same time. When your backend answers slower than the audio joins, a refused call may connect for a moment.
  - **`sequential`:** the SDK answers only after `GO`. Until then the call shows `CONNECTING`, and still rings on the caller's phone. `accept()` succeeds at once, so CallKit isn't held up. A refused call never connects. The audio starts later, by your backend's answer time. A hang-up while waiting declines the call. The ring timeout still runs, so a call accepted just before it may end `NO_ANSWER` while waiting.
- **`NOT_CONNECTED`:** a call whose `ACCEPT` got `GO` ended before both phones had audio: the join failed, the audio took too long, or the other side ended it. `reason` or `error` says why. It comes once, after `ACCEPT`'s answer. Tell your backend, so it can close the call. The answer is ignored.
- When the SDK stops waiting, it cancels your function: don't catch the cancellation. Without a handler, the default, an accept goes on as usual.

## Messages from your backend

Your backend can reach the phones over the provider's own connection, to end a call (for example when the balance runs out) or to send your app its own messages (for example "game switched"). For Agora, it sends them from its own Signaling user, named by the connect data's `server_id` (see [Agora](agora.md#agora)). A message has two optional parts:

```json
{ "lokal_calling": { "call_id": "98765", "action": "end", "channel_name": "booking_98765",
                     "expires_at": 1792402242000, "version": 1 },
  "app": { "type": "CALL_ENDED", "reason": "zero_balance" } }
```

- **`lokal_calling`** is a call message in the phones' own format. Only `end` counts, and only for the current call: `call_id` and `channel_name` must match. The call ends with `ENDED_BY_SERVER` and leaves the audio, and the phone tells the other phone, so a phone that missed your backend's message still ends. Any other action is ignored and reported. An `end` for a call that isn't the current one is ignored. `expires_at` is required by the format but not used: send the call's ring expiry. `version` may be left out; if sent, it must be `1`.
- **`app`** goes to `LokalCallingSdk.backendMessages`, unread, as `BackendMessage(provider, body)`, with `body` a `JsonObject`. Messages come only while the provider is connected. Each goes to whoever is collecting when it comes. Those that come before anyone collects, as when a push started the app, are kept for the first collector: the newest 20, each only once, and a provider's are dropped when it's disconnected. So collect them at app level, from start-up:

```kotlin
appScope.launch {
    LokalCallingSdk.backendMessages.collect { message ->
        val event = Json.decodeFromJsonElement(MyEvent.serializer(), message.body)
    }
}
```

Messages from anyone else, including the other phone, never reach `backendMessages`. A phone that's offline misses them, so keep a way to resync, and remove such a phone from the call (Agora's kick) as the backstop.

## Provider availability

Two lists, for two questions. Both use the provider code (`agora`) and snake_case keys in `toJson()`.

**Which providers this app includes: `LokalCallingSdk.configurableProviders()`.** Every provider module in the app that the backend's connect data can set up, connected or not. A module on a platform that can't run it is left out. It changes only with an app update. The SDK hands it to your `ConnectRequestProvider` each time it asks for connect data; send it with that request, so the backend sends data only for these providers. Also send it with the push token, after login, whenever the token changes, and after each app update, so the backend can pick a provider the person being called has.

The JSON is under [What your backend receives](#what-your-backend-receives).

**With two providers.** Connect data may list both, and the user is then signed in to both, so a call on either can ring. Your backend picks the provider for each call. A call stays on that provider for its whole life: its push, its ring and its messages. The SDK allows one call at a time across both, and never moves a call to the other provider. To try the other provider after a call fails, make a new call with a new `call_id`. A call ID belongs to the first provider the phone sees it on. A ring, a push or a call with that ID on the other provider is dropped and reported as `call_id_on_two_providers`.

**Which providers can take a call right now: `LokalCallingSdk.providerStatus()`.** Send it when starting a call, so the backend picks a provider this phone can use now. Don't send it for connect data: at that moment providers are usually not connected yet, so they show as unavailable.

Query `LokalCallingSdk.providerStatus()` for a fresh `ProviderStatusReport`. It contains `callingSdkVersion`, `available` and `unavailable`. Both entry types include the typed provider and `ProviderMetadata(moduleVersion, vendorSdkVersions, extras)`. Unavailable entries also include a stable `reasonCode` and human-readable `reasonMessage`. `report.toJson()` uses the provider code (`agora`) and snake_case keys.

Modules omitted from the app appear in neither list. A module included on an unsupported platform calls `registerUnavailable(...)` from its registration hook. A registered provider reports `NotReady(reasonCode, reasonMessage)` until it can take calls; Agora reports `not_connected` until it connects. `call()` checks readiness again, waits for a provider that is connecting (see [Connecting](integrating-the-sdk.md#connecting)), and fails with `PROVIDER_UNAVAILABLE`, keeping the reason in `CallingError.providerCode`. An absent module fails with `UNSUPPORTED_PROVIDER`. A provider code this SDK doesn't know makes `call()` throw `InvalidBackendDataException`. Status queries never connect or create native clients.

Agora reports both of its SDKs in `vendorSdkVersions`: `rtc` (voice) and `rtm` (Signaling), for example `"vendor_sdk_versions": {"rtc": "4.6.4", "rtm": "2.3.0"}`. Module versions are generated from the published Gradle version; native versions from the platform catalog pins.

## What your backend receives

Three things from the SDK reach your backend. The app forwards each one; the SDK never calls your backend itself. The examples are copied from `react-native/lokal-calling-expo-sdk/test-fixtures/backend-json.json`, which the SDK's tests check the SDK produces exactly, so their values are made up.

| What | Made by | When the app sends it |
|---|---|---|
| The providers this app includes | `LokalCallingSdk.configurableProviders().toJson()` | When it asks for connect data, and with the push token |
| The providers that can take a call now | `LokalCallingSdk.providerStatus().toJson()` | When it starts a call |
| A credential request | `CredentialRequest.toJson()` | When a provider needs a token |

In React Native the first two are `LokalCalling.configurableProvidersJson()` and `LokalCalling.providerStatusJson()`, and the credential request is the object your credential provider gets. The keys are the same.

**The providers this app includes.**

```json
{
  "calling_sdk_version": "9.9.9",
  "providers": [
    {
      "provider": "agora",
      "metadata": {
        "module_version": "9.9.9",
        "vendor_sdk_versions": {
          "rtc": "1.2.3",
          "rtm": "4.5.6"
        }
      }
    }
  ]
}
```

**The providers that can take a call now.** `extras` is there only when a provider has some.

```json
{
  "calling_sdk_version": "9.9.9",
  "available": [
    {
      "provider": "agora",
      "metadata": {
        "module_version": "9.9.9",
        "vendor_sdk_versions": {
          "rtc": "1.2.3",
          "rtm": "4.5.6"
        },
        "extras": {
          "region": "demo"
        }
      }
    }
  ],
  "unavailable": [
    {
      "provider": "agora",
      "reason_code": "not_connected",
      "reason_message": "Agora isn't connected.",
      "metadata": {
        "module_version": "9.9.9",
        "vendor_sdk_versions": {
          "rtc": "1.2.3",
          "rtm": "4.5.6"
        }
      }
    }
  ]
}
```

**A credential request.** `provider` says which provider asks, and `data` is that provider's own. Agora's is the user and the tokens it needs: `scope` is `signaling` or `media`, and a `media` token names its `channel_name` and `call_id`. See [Agora](agora.md#agora).

```json
{
  "provider": "agora",
  "data": {
    "user_id": 1001,
    "tokens": [
      {
        "scope": "signaling"
      },
      {
        "scope": "media",
        "channel_name": "call-channel",
        "call_id": "call-1"
      }
    ]
  }
}
```

**Not on this list.** The push token and the accept check go from your app to your backend in your own format. Messages between the two phones go through the provider, not your backend.

**What stays the same through 1.x.**

- A key is never removed or renamed, and its type never changes.
- A key may be added in a minor version. Ignore keys you don't know.
- Match on `reason_code`. `reason_message` is text for people and may change.
- New `scope` values and new provider codes may appear.
