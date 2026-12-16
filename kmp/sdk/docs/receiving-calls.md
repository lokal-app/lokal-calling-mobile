# Receiving calls

How a call reaches the app: while it is open, through a push when it is closed, and in the background.

## Receiving calls

Who can be called is your backend's decision: for example, an expert's on-duty switch lives in your backend, which then sends their calls. The SDK has no availability switch.

- **While the app runs**, a connected user receives calls: in front, in the background, or locked, until the phone freezes or closes the app. A user whose app is closed or frozen is reached only by a push from your backend (see [Waking the app with a push](#waking-the-app-with-a-push)); without one, the caller's call rings until `NO_ANSWER`, or ends `UNREACHABLE` at once when the call data says `"push_wakes_callee": false`.
- **Connecting with no screen open.** A call push can start the app in the background, and a connection may drop for good (for example when a token expires). Neither has a screen to call `connect()`. So set both callbacks in your `Application` class, which runs even with no screen:

  ```kotlin
  class App : Application() {
      override fun onCreate() {
          super.onCreate()
          // Fresh connect data from your backend, or null when logged out.
          LokalCallingSdk.setConnectRequestProvider { providers -> backend.callingConnectData(providers.toJson())?.let { ConnectRequest.fromJson(it) } }
          // Fresh tokens when a provider asks, as for any connection.
          LokalCallingSdk.setCredentialProvider { request -> CredentialAnswer.fromJson(backend.callingCredentials(request.toJson())) }
      }
  }
  ```

  Don't call `shutdown()` when a screen closes, for example in a ViewModel's `onCleared()`: leaving the app closes its screens, and `shutdown()` would end the connection while the app still runs. Keep calling objects at the application level.

  Replacing or removing the connect request provider discards data still coming from the previous registration, including an app's pending `connect()`. Removing and reinstalling the same callback also invalidates its older requests. Overlapping requests against an unchanged registration keep their existing arrival-order behavior.

  The SDK uses them when a ring push arrives, and when a provider the latest connect data lists drops for good: it asks for connect data and applies it, as `connect()` does. If that fails, it tries again after 5 s, 15 s, 1 minute, then every 5 minutes. If your provider throws (say, your backend is down), it keeps trying. If it returns null (say, the user logged out), it stops until your app calls `connect()` again or sets another provider; a ring push still asks once. It leaves alone a provider that is reconnecting by itself, one that failed with `SIGNED_IN_ELSEWHERE` or `INVALID_CONFIGURATION`, and one your app disconnected, until your app connects it again. After `INVALID_CONFIGURATION` a ring push still tries once; it doesn't for a provider your app disconnected or one signed in on another device. Agora's refusals that retrying can't fix (not authorized, login rejected, wrong App ID, invalid user ID, Signaling not enabled: link reasons 4, 5, 18, 20 and 33, and the matching sign-in errors -10003, -10006, -10012, -10015, -10016 and -10022) fail as `INVALID_CONFIGURATION`, with Agora's reason in `providerCode`. Your app's own `connect()` calls still work as before. If the data doesn't list a ring push's provider, its call can't ring, and the SDK logs that.
- **The ringtone (Android).** While a call rings, the SDK plays the ringtone, looping, and vibrates, whether your app is open or not, so your call screen needs no sound of its own. It follows the phone: sound and vibration in normal mode, vibration only in vibrate mode, nothing when silent or in Do Not Disturb. It stops when the call stops ringing. The sound is the phone's own ringtone unless the app sets the `ringtone` option to a sound URI, for example one the user picked with the system's ringtone picker (`RingtoneManager.ACTION_RINGTONE_PICKER`) or your own file (`android.resource://<package>/raw/ring`); null goes back to the phone's. The SDK saves it, so a call that wakes a closed app uses it too. A sound that can't play falls back to the phone's ringtone, with a non-fatal (`ringtone_failed`). If the phone's ringtone can't play either (some phones keep it where apps can't read it), the call rings with Android's fallback ring, then the phone's first stock ringtone; only when none plays does it vibrate alone, with a non-fatal. If the app sets no ringtone and the user set the phone's to None, the call vibrates only, as the phone's own calls do, with no report.
  - **Silencing:** the ring's sound and vibration stop, while the call keeps ringing on screen, when the user answers or declines (at the tap, before the call connects), presses a volume key, or presses the power key. A volume key with your app in front doesn't change the volume; with the app in the background it also changes the ring volume one step, as Android handles that key. After the power key, Android itself wakes the screen and shows the call over the lock screen, silently, because the full-screen call notification is still up.
- **Ringing in the background (Android).** When a call arrives and none of the app's screens is visible, the SDK shows Android's incoming-call notification: the caller's name, Answer and Decline, and a full-screen alert over the lock screen. The notification itself is silent (its "Incoming calls" channel has no sound): the ringtone above plays instead. It goes away when the call stops ringing, or when the app comes to the front, where your own screen shows the call. If the app's process ends while it rings, Android 8 and later remove it after 60 s (the longest ring), and on any version the app removes it when it starts again. Decline on it then only removes it; Answer also opens the app.
  - **Answer** answers the call and opens your app. **Decline** rejects it without opening the app. A tap on the notification, or the full-screen alert, opens the app without answering.
  - **The app opens through your call deep link.** Name it in the manifest, and handle it in one of your activities:

    ```xml
    <application>
        <meta-data android:name="com.lokalapps.sdk.calling.CALL_URL" android:value="myapp://call" />
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:scheme="myapp" android:host="call" />
            </intent-filter>
        </activity>
    </application>
    ```

    The SDK opens `myapp://call?call_id=<id>` with `ACTION_VIEW`. React Native's `Linking` reads it as the app's URL. Without a deep link, or with one no activity handles, the SDK opens your launch activity with no call ID.
  - **When the link opens your app, show the call: collect `LokalCallingSdk.openedForCall`** (Android) in one place, from your main screen, for the app's life. It gives the call to show each time the notification opens the app: `LokalCallingSdk.currentCall` when you collect it, if it's still going on, ringing (with your Answer and Decline) or already answered, as its state says. It never gives anything from the link: the link only means "show the call", and any app can open it. The SDK hears the link from app start through Core, in `onCreate` and in `onNewIntent`, once each; a screen recreated from saved state or opened from recents doesn't bring it again. A link that came before you collect, as when a push started the app, waits and then comes once.

    ```kotlin
    lifecycleScope.launch {
        LokalCallingSdk.openedForCall.collect { call -> showCall(call) }
    }
    ```

    `LokalCallingSdk.isCallLink(intent)` still tells the call link apart from your other links (`ACTION_VIEW` with your call link's scheme and host, and a path that starts with its path), if your own link handling needs to skip it.
  - **Over the lock screen:** from the ring until the call ends, the SDK lets your app's activities show over the lock screen and turn the screen on. When the call ends, it takes this back. An activity whose manifest sets `showWhenLocked` or `turnScreenOn` itself is left alone. **So while a call rings or is going on, your app can be seen and used without unlocking the phone.** Show the call screen first. If the user can leave it, ask Android to unlock before showing anything private (`KeyguardManager.isKeyguardLocked`, then `requestDismissKeyguard`). In an app with one activity, that activity is the whole app. In an app with a separate call activity, limit it to that one: mark it in your manifest, and only marked activities show over the lock screen.

    ```xml
    <activity android:name=".CallActivity">
        <meta-data android:name="com.lokalapps.sdk.calling.SHOW_OVER_LOCK_SCREEN" android:value="true" />
    </activity>
    ```

    In an app with one activity there is nothing to mark, so check before a private screen. `openWallet` stands for whatever leads away from the call screen:

    ```kotlin
    fun Activity.unlockThen(action: () -> Unit) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) return action()
        // Android 7.0 and 7.1 can't ask for an unlock: the action doesn't run while the phone is locked.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        // Android shows its unlock screen. The action runs only if the user unlocks.
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = action()
        })
    }

    // In the call screen's "open wallet" handler:
    activity.unlockThen { openWallet() }
    ```

    Guard every way out of the call screen like this: buttons, the back gesture, a tapped notification, a deep link. A phone with no screen lock is never locked, so the action runs at once. `requestDismissKeyguard` needs Android 8.0 (API 26). On Android 7.0 and 7.1 the sample does nothing while the phone is locked; tell the user to unlock the phone first.

    Mark every activity a ringing or ongoing call opens, such as the one your call deep link starts: an activity left unmarked stays behind the lock screen. With no activity marked, every activity shows, as described above. The SDK reports both mistakes as non-fatals. `call_screen_not_marked`: the call link opened an unmarked activity twice within 5 s, with no marked activity alive; once a call. `lock_screen_not_limited`: no activity is marked, and a second activity showed over the lock screen; once per app run.
  - **The caller's name** comes first from the ring push's `title`, then the invitation's (the caller's call data `title`), both from your backend. Without either, it's your app's `LokalCallingSdk.setCallerName { context -> ... }` if set, else the string `caller_name` in the call's metadata, which the caller sent and nobody verified. Your function replaces the metadata entirely: return null for a plain "Incoming call". iOS's CallKit screen uses the same name.
  - **The caller's photo** comes from the ring push's `image_url`, else the invitation's (https only). The metadata is never used for it. The notification shows at once, and the photo joins it once downloaded (up to 5 s and 1 MB) by Core's `RemoteImages`. Only public addresses load: a link to a local or private address, such as a dev server on your Wi-Fi, shows no photo, and redirects aren't followed. iOS's CallKit screen shows no photo.
  - **A ring push that comes after the call rang** (through Signaling) updates the name and photo silently: the ringtone carries on.
  - **Your own ringing screen** can show the same: `CallHandle.caller` is a `StateFlow<Caller>` with `name` and `imageUrl`, updated when the ring push arrives, and `CallingEvent.IncomingCall.caller` reads it. Empty for an outgoing call.
  - **Who made the call** is `CallContext.direction`: `INCOMING` or `OUTGOING`, for the call's whole life. A screen opened mid-call, after the phase has moved on, uses it to say "Incoming" or "Outgoing", and to know whether `caller` names the other person (incoming) or stays empty (outgoing).
  - **The call's type** is `CallContext.callType` (audio for now), from the call data when you call and from the invitation or ring push when you're called. An invitation of a type this SDK doesn't make, such as video from a newer app, never rings: the caller gets END (`UNREACHABLE`), and it's reported as `unsupported_call_type`.
  - **Notifications must be allowed:** ask with `Permissions.request(Permission.Notifications)` (`POST_NOTIFICATIONS` on Android 13 and later). The SDK's manifest lists it, so your app doesn't need to; listing it there too is harmless, as Android merges them into one. To leave it out, remove it with `<uses-permission android:name="android.permission.POST_NOTIFICATIONS" tools:node="remove" />`; calls then ring only while the app is open. On Android 8 and later, the user can also turn off just the SDK's "Incoming calls" channel in the system settings. Either way, the call can't ring in the background and is missed unless the app is open. The SDK reports it as a non-fatal (`ring_blocked`, with `reason` `notifications_off` or `channel_off`, `call_id`, `provider` and `android_version`), since the app should have settled it earlier.
    - **`LokalCallingSdk.canRingInBackground`** says whether calls can ring, without asking. When it's false, explain it to the user and ask with `Permissions.request(Permission.Notifications)`, which opens the notification settings when the dialog can't help. Read it again when the app comes back to the front. Always true on iOS.
  - **Full-screen alerts** use `USE_FULL_SCREEN_INTENT`. The SDK asks for the full-screen alert on every call; Android shows it only when the app may.
    - **Android 14 and later** let the user turn it off, and Google Play turns it off for apps it doesn't count as calling apps; Play asks you to declare it in the Play Console. Without it, the call still rings as a call notification, with the ringtone and Answer and Decline, but the screen stays off until the user wakes the phone. The SDK reports each such ring as a non-fatal (`ring_without_full_screen`, with `call_id`, `provider` and `android_version`), unless your manifest removed the permission.
    - **Expect it to be off for Lokal on Android 14 and later.** Play counts only calling and alarm apps, so new installs likely start without it, and calls ring with the screen dark. Explain it to the user, then ask, for example after login.
    - **Asking is optional.** `Permissions.state(Permission.FullScreen)` says whether the app may. There's no dialog: `Permissions.request(Permission.FullScreen) { step -> … }` opens one settings page per call: Android 14's setting when it's off, then Xiaomi's or vivo's own lock-screen switch on the next call. The step is a `PermissionStep.OpenSettings`, and its `setting` names the page, as a `FullScreenSetting` (`ANDROID_FULL_SCREEN_INTENTS`, `XIAOMI_SHOW_ON_LOCK_SCREEN` or `VIVO_LOCK_SCREEN_DISPLAY`), so your screen can say what to turn on. Return true to open it, false to leave it. Core can't read the maker's switch on some ROM versions and offers its page once anyway, so say "make sure it's on". It needs one of your app's screens in front. Do it where it suits your app, for example after login or after a call rang without it.
    - On Android 10 to 13 it's allowed whenever the app's manifest has the permission, and there's nothing to ask. On Android 9 and earlier, and on iOS, both always report allowed.
    - **Don't want it at all?** Remove it in your manifest with `<uses-permission android:name="android.permission.USE_FULL_SCREEN_INTENT" tools:node="remove" />`. Calls then always ring as a call notification, with plain Answer and Decline buttons: Android refuses its call style to an app without the permission.
  - Replace the texts by defining `lokal_calling_incoming_channel_name`, `lokal_calling_incoming_title` and `lokal_calling_incoming_unknown_caller`, the small icon with the drawable `lokal_calling_ic_call`, and the accent with the color `lokal_calling_notification_color`. Answer and Decline are Android's call style's own, in the phone's language, and Android 12 also shows its own second line ("Incoming call") instead of `lokal_calling_incoming_title`, as it does for the call in progress; `lokal_calling_incoming_answer` and `lokal_calling_incoming_decline` apply only when the notification falls back to plain buttons: if no screen of the app can open, or Android refuses the call style, as it does once your app removes the full-screen permission.
While `CallState.systemIncomingCallVisible` is true, native incoming-call UI owns that call; do not show a second incoming-call screen. Only iOS sets it, for CallKit; on Android it stays false. The flag is set before publishing the incoming handle, stays true through provider updates, falls back to false if native presentation fails, and clears on answer or termination. SDK-owned CallKit UUIDs remain excluded from external-phone-call detection until the native call reports ended, even after the app takes over.

- **Foreground ringing switch.** The `foregroundRingingEnabled` option defaults to `true` on Android and iOS. Set `false` when your app supplies foreground ringing. Android suppresses foreground sound and vibration; iOS skips the foreground CallKit report, including its native incoming-call UI. Already-ringing calls keep their behavior. CallKit stops its ringing when answered, declined, cancelled or timed out. iOS Simulator still skips CallKit because it cannot present the system call screen.
- **Ringing on iOS.** When a call arrives while the app is in the background, the SDK reports it to CallKit, which shows iOS's own call screen, also over the lock screen, with the caller's name (the same name as on Android), Answer and Decline. CallKit's Answer, Decline, End, Mute and Hold drive the call. A phone call that comes in during it offers "Hold & Accept": the call goes on hold, as below, and resumes when the phone call ends. When the call ends any other way, the SDK tells CallKit. Answered in the app instead, CallKit lets it go. In front, CallKit also rings by default. Set `configure { foregroundRingingEnabled = false }` to keep foreground calls in your own UI without SDK ringing. The option is saved and applies to subsequent incoming calls. Background ringing and required VoIP-push reporting are unchanged.
  - **The ringtone** is the phone's, unless the app sets the `ringtone` option to the name of a sound file in its bundle, such as `ring.caf` (`.caf`, `.aiff` or `.wav`, under 30 s). CallKit plays it and follows the silent switch and Focus. The SDK saves the name, and CallKit uses it from the next call on. A name that isn't in the bundle rings with the phone's ringtone, with a non-fatal (`ringtone_failed`); a file CallKit can't play gets CallKit's default sound.
  - **Its look:** the options `callKitIconName` (the button that opens your app; a name that isn't in the bundle shows none and is reported as `callkit_icon_failed`) and `showCallsInRecents` (see [App options](integrating-the-sdk.md#app-options)). They apply from the next call.
  - **It needs `voip` in `UIBackgroundModes`;** the build's `infoPlist` adds it (see [Build integration](integrating-the-sdk.md#build-integration)). Without it, iOS refuses the call and the SDK logs "CallKit didn't take the call".
  - **The simulator** has no CallKit call screen, and CallKit ends any call reported there at once. So on the simulator the SDK skips CallKit, and the call rings in the app only.
  - **It needs the app to be running.** iOS suspends an app about a second after it leaves the screen, so without a push a call rarely gets here. A VoIP push wakes the app, and `handlePush` shows its call in CallKit at once (see [Waking the app with a push](#waking-the-app-with-a-push)).
- **Some phone makers** (Vivo, Xiaomi, Oppo and others) freeze apps seconds after they leave the screen, so the connection stops answering and calls can't reach them. Vivo did so within a second of locking.
- **iOS** can't keep an app running in the background without a push, so a user is reachable only while the app is open. Callers get `NO_ANSWER` otherwise, or `UNREACHABLE` when the call data says no push wakes the callee. A VoIP push wakes it (see [Waking the app with a push](#waking-the-app-with-a-push)).

## Waking the app with a push

**What happens on the phone:** a ring push connects the provider if it isn't connected, using your `ConnectRequestProvider` (not if your app disconnected it, or it's signed in on another device). Once connected, the call rings like any incoming call, with the background notification when no screen is open. Answer and Decline then go to the caller as usual. A push and the normal invitation for the same call ring once. A cancel push stops a call that is still ringing; an answered call is left alone. If the cancel never comes (the push is lost, or the caller's app crashed), the caller's app answers the callee's "ringing" or "answered" message for a call it no longer has with END, and the call stops at once, `CANCELLED` (or the reason the caller already sent). With the caller's app gone too, the callee's "ringing" message can't reach it, and neither could an answer: the callee tries once more 3 s later (in case the caller was only reconnecting), then stops ringing, `UNREACHABLE`. So set `setConnectRequestProvider` and `setCredentialProvider` in your `Application` class (see [Receiving calls](#receiving-calls)), since a push can start the app with no screen.

While Agora is not connected, it retains at most 20 pending ring pushes. Each expires independently of connection success, within its remaining ring time and at most 60 seconds of monotonic time. A new push beyond the limit replaces the oldest pending entry. A cancel, successful drain or disposal also clears its pending state.

When a user calls someone whose app isn't running, your backend sends the callee one high-priority push, such as an FCM data message. The SDK has no push code of its own and no Firebase dependency: your app's own push service passes every push to the SDK.

```kotlin
class AppMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        if (LokalCallingSdk.handlePush(message.data)) return  // A call: the SDK handles it.
        // Your app's own pushes.
    }
}
```

**On iOS, send the ring as a VoIP push** (PushKit). It's the only push that wakes an app that isn't running, and iOS requires each one to show a call in CallKit before your PushKit callback returns, or it ends the app and later stops delivering them. `handlePush` does that: it shows a ring push's call in CallKit at once, then connects, and the call joins it when it rings. Answer or Decline tapped before then waits for the call. Your app owns PushKit:

```swift
final class AppDelegate: NSObject, UIApplicationDelegate, PKPushRegistryDelegate {
    private let voip = PKPushRegistry(queue: .main)

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        // Also set the connect request and credential providers here: a VoIP push starts the app with no screen.
        voip.delegate = self
        voip.desiredPushTypes = [.voIP]
        return true
    }

    func pushRegistry(_ registry: PKPushRegistry, didUpdate credentials: PKPushCredentials, for type: PKPushType) {
        // Send credentials.token to your backend.
    }

    func pushRegistry(_ registry: PKPushRegistry, didReceiveIncomingPushWith payload: PKPushPayload,
                      for type: PKPushType, completion: @escaping () -> Void) {
        let data = payload.dictionaryPayload.reduce(into: [String: String]()) { entries, entry in
            if let key = entry.key as? String, let value = entry.value as? String { entries[key] = value }
        }
        _ = LokalCallingSdk.shared.handlePush(data: data)  // Shows the call in CallKit before it returns.
        completion()
    }
}
```

- **The VoIP push's payload** carries the same `lokal_calling` entry at its top level, as a string. Send it with `apns-push-type: voip` and the topic `<bundle ID>.voip`. The app needs the Push Notifications capability, and `voip` in `UIBackgroundModes` (the build adds it).
- **Send only rings as VoIP pushes.** A cancel as a VoIP push would have to show a call too. Send the cancel as a regular push, or not at all on iOS: once the phone is connected, the caller's own end reaches it.
- **A ring that surely can't ring here ends at once:** the provider isn't in the app, the user is logged out (no connect data), the connect data doesn't list the provider, the app disconnected it, or it's signed in on another device. Otherwise CallKit would ring until `expires_at` for nothing.
- **Every ring shows a call,** as iOS requires. One that has already expired shows and ends at once. A second push for a call CallKit already shows reports that call again, so the user still sees one call. A push the SDK can't read shows a plain call and ends it at once. A push for a call that already ended here, or that the user already answered, ends at once: the push came too late. If the call never rings (the connect fails), CallKit's call ends at the push's `expires_at`, and after 60 s at most. A busy rejection or a cancel push ends it sooner.
- `handlePush` may be called on any queue; it shows the call on the main thread before it returns. The simulator has no CallKit call screen, so there a push's call rings in the app only.

**The push's data** is one entry. The key is `lokal_calling`; the value is JSON, sent as a string, never as a nested object. FCM data values are strings anyway. In an APNs payload, an object is dropped by the app's PushKit code above, so `handlePush` never sees the call and iOS ends the app.

```json
{"action":"ring","call_id":"call-1","provider":"agora","call_type":"audio","expires_at":1791980934426,"provider_data":{"caller_id":1001,"channel_name":"call-channel","rtc_token":"made-up-rtc-token"},"metadata":{"caller_name":"Asha"},"title":"Asha","image_url":"https://example.com/asha.png","version":1}
```

A cancel push:

```json
{"action":"cancel","call_id":"call-1","provider":"agora","reason":"answered_elsewhere","version":1}
```

Both examples are copied from `react-native/lokal-calling-expo-sdk/test-fixtures/backend-json.json`, which the SDK's tests check the SDK reads.

- `action`: `ring`, or `cancel` to stop a call that is still ringing.
- `call_id` and `provider`: as in the caller's call data.
- `call_type`: optional, `audio` by default, as in the call data. A push of a type this SDK doesn't make (say, `video` from a newer backend) is ignored and reported (`unreadable_call_push`), so it never rings as audio.
- `expires_at`: when the call stops ringing, in milliseconds since 1970 (UTC). Required for `ring`. A ring that arrives later is ignored and reported as a non-fatal (`ring_push_expired`, with `expires_at`, `now` and `late_by_millis`): seconds mean a slow push, while minutes or more mean the phone's clock is wrong.
- `provider_data`: what the provider needs to ring the call, described with each provider: see [Agora](agora.md#agora).
- `metadata`: the caller's metadata, as in the call data. Keep the whole push under FCM's 4 KB.
- `title`: optional, for `ring`. The caller's name as your backend wants it shown. It comes before your app's `setCallerName` and the metadata's `caller_name`.
- `image_url`: optional, for `ring`. The caller's photo, https only, for the Android notification and `CallHandle.caller`. A `title` or `image_url` that can't be used is left out and reported (`ignored_caller_data`); the push still rings.
- `reason`: optional, for `cancel` only. `answered_elsewhere` (your backend rang several people for the call and another one answered) ends the call `ANSWERED_ELSEWHERE`; on iOS, CallKit shows it as answered elsewhere. `no_answer` ends it `NO_ANSWER`. Anything else, or none, ends it `CANCELLED`.
- `version`: 1. Unknown fields are ignored.

**The caller keeps ringing** while the push wakes the other phone: the call data's `push_wakes_callee` is true by default. The call stays `OUTGOING` until they answer, decline, or the ring time (`incoming_call_ring_timeout_millis`, 30 s by default) ends it `NO_ANSWER`. For a callee your backend won't push, send `"push_wakes_callee": false`: a call to someone Agora can't reach then ends `UNREACHABLE` at once.

**When to send each push.** Send the ring once the caller's app reports `CallingEvent.OutgoingCall`, not when the user taps call: until then the call may still be waiting on the microphone prompt, or may fail. Send a cancel when the caller's call ends or fails before `CallConnected`, for any reason; it does nothing to a call that has already stopped. The caller's app tells your backend about both, since only it sees these events. The demo does this in `DemoPushSimulation`, which `CallController` feeds with the SDK's events.

Only your backend makes these pushes; the SDK reads them, and the app never builds one. `handlePush` returns false for any push without the `lokal_calling` key, so your app handles its own. It returns true for a calling push it can't use, and reports why as a non-fatal (`unreadable_call_push`).

## Background

Going to the background changes nothing, and your app calls nothing.

- **A call in progress keeps going.** The user can lock the phone or switch apps mid-call.
- **Closing the app is your choice.** The `endCallWhenAppClosed` option is `false` by default (see [App options](integrating-the-sdk.md#app-options)). It covers the call the user placed or answered; a ringing call is left alone.
  - Android: removing the app from Recents leaves the call's foreground service running, so the call goes on and reopening the app shows it. When `true`, the SDK hangs up instead, and the other phone sees a hang-up.
  - iOS: swiping the app away ends it, and its call. When `true`, the SDK first starts a hang-up, so the other phone may hear at once instead of noticing the lost connection.
  - A force stop runs no code, on either platform. The other phone notices the lost connection and ends the call: `UNREACHABLE` if the app was gone before the call was answered.
- **With no call, the user stays connected** for as long as the OS lets the app run. Once the OS freezes the app, it hears nothing more, so `connections` may still show `CONNECTED`. When the user comes back, Agora reconnects by itself: `connections` shows `RECONNECTING`, then `CONNECTED`.
- **If Agora gives up instead,** the connection fails: with `CREDENTIAL_FAILURE` if the token expired meanwhile, otherwise with `CONNECTION_LOST`. The SDK connects again by itself with fresh data from your `ConnectRequestProvider` (see [Receiving calls](#receiving-calls)); without one, call `connect()` again.
- **While the app is frozen, it can't receive calls.** With the default, the caller's call rings on while your push wakes the phone, and ends `NO_ANSWER` if nobody answers. With `push_wakes_callee` false it ends `UNREACHABLE`: at once if Agora knows the user is gone, else when Agora gives up delivering the invitation (about 13 seconds in our tests). A push from your backend reaches a phone in this state (see [Waking the app with a push](#waking-the-app-with-a-push)).

**Keeping the audio alive in the background.** The OS cuts off a background app's microphone and audio unless the app shows it's in a call.

- **Android: the SDK does it.** While a call is in progress, the SDK runs a microphone foreground service with a call notification. It starts when the user calls or answers, and stops when the call ends. A ringing call doesn't start it.
  - **The notification** is Android's ongoing-call style: the caller's name and photo, the time since the call connected, and Hang up, which ends that call without opening the app. Tapping it opens the call screen through your call deep link, else the app. Without a caller's name (a call your app placed), it says "Call in progress". With `showHangUpInNotification = false` (see [App options](integrating-the-sdk.md#app-options)), it's a plain notification with the caller and the time, and no buttons.
  - Your app should ask for notification permission on Android 13 and newer. Without it the notification stays hidden, though the service still runs.
  - Your app must declare its microphone foreground service in the Google Play Console.
  - **Your app can restyle it, and the incoming-call notification,** by defining resources with these names: the strings `lokal_calling_notification_title` (the title without a caller), `lokal_calling_notification_text` (the text) and `lokal_calling_channel_name`, the drawable `lokal_calling_ic_call` (the small icon), and the color `lokal_calling_notification_color` (the accent; transparent by default, Android's own).
- **iOS: the SDK does it at build time.** It adds `audio` to `UIBackgroundModes` in the app's Info.plist.

Without this, a call kept in the background goes silent.

The SDK supports one active one-to-one audio call per process. A second attempt fails with `PROVIDER_BUSY` without replacing the first, and an invitation that arrives during a call is rejected as busy. When two users call each other at the same moment, both phones keep the call with the smaller call ID: the other phone's own call ends `CANCELLED`, and it rings for the incoming one.

**During another call,** a phone call or another app's (WhatsApp, for example), an invitation is declined as busy without ringing, and the caller sees `BUSY`. Starting a call fails at once with `PROVIDER_BUSY` ("The phone is on another call."). On Android the SDK sees mobile calls, ringing or in progress, from the audio mode, and another app's call in progress from the microphone: something is recording, whatever the mode. Another app's recording that isn't a call, such as a voice note, also makes the phone busy, since it holds the microphone. For 2 s after a call ends here, recordings don't count: the call's own audio stops recording a moment after it ends, and a call back right away isn't refused. Neither needs a permission. Another app's call that is still ringing counts too when it sets `MODE_RINGTONE`, as WhatsApp does. On iOS it sees every call the system knows about through CallKit, including other apps' VoIP calls, but not the SDK's own calls shown through CallKit.

**Taking another call during a call holds it.** When the user answers a phone call, or another app's call, while a call is in progress, the call goes on hold instead of ending: `call.state.onHold` turns true, nothing is sent or played, and the call stays connected. The SDK also turns its microphone off, so the other call gets it, even with your app in front. When the other call ends, the microphone comes back on and the call resumes by itself; a mute tapped meanwhile applies then. There's no time limit, and either side can still hang up. On Android the SDK sees a phone call from the audio mode (`MODE_IN_CALL`), and another app's call from the microphone: a second recording, or the call's own recording silenced by Android (Android 10 and newer). Neither needs a permission, and a microphone change counts once it lasts a second. On iOS the SDK sees both from CallKit. A call still ringing doesn't hold. The call also holds while the microphone is taken by something else (Agora's local audio reasons 3 and 8) and resumes once Agora records again. The other phone is told: its `call.state.peer` is `ON_HOLD` until the call resumes, so it can show "On hold" rather than play silence. A phone with an older SDK ignores the message. Show it from `onHold` and `peer`.

If something else holds the microphone when the call starts its audio, the call is held the same way, until the microphone is free.
