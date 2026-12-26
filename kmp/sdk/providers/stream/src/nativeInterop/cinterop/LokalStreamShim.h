// Everything Kotlin knows of the Stream shim. The Swift class that implements LKStreamBridge is named
// LKStreamBridgeImpl; Kotlin finds it by that name when the app runs.
// The shim declares the same two protocols in Swift: ios/LokalStreamShim/StreamBridge.swift. Change the two together.
// Every callback and every listener call arrives on the main queue.
#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// A command's answer: nil when it worked, else what went wrong.
typedef void (^LKStreamCompletion)(NSString *_Nullable error);
/// The answer about a pushed call: who is calling and the call's custom JSON text, or no caller when it isn't ringing.
/// `known` is NO when Stream couldn't be asked or didn't answer: the call may still be ringing.
typedef void (^LKStreamRingAnswer)(NSString *_Nullable callerId, NSString *_Nullable custom, BOOL known);
/// The answer to a token request: nil when the app has no token.
typedef void (^LKStreamTokenAnswer)(NSString *_Nullable token);

/// What Stream reports. Calls about this user's own actions are left out.
@protocol LKStreamBridgeListener <NSObject>
/// The login's state: "connected", "reconnecting", "disconnected" or "unauthorized", which is "disconnected" because
/// Stream refused the login token. An error comes only with the last two.
- (void)onConnectionState:(NSString *)state error:(nullable NSString *)error code:(nullable NSString *)code detail:(nullable NSString *)detail;
/// Another user rings this one. `custom` is the JSON text their phone stored on the call.
- (void)onRingWithCallType:(NSString *)callType callId:(NSString *)callId callerId:(NSString *)callerId custom:(nullable NSString *)custom;
- (void)onAcceptedWithCallId:(NSString *)callId;
- (void)onRejectedWithCallId:(NSString *)callId reason:(nullable NSString *)reason;
/// This user answered on one of their devices, this one included.
- (void)onAnsweredOnOtherDeviceWithCallId:(NSString *)callId accepted:(BOOL)accepted;
/// The other phone ended the call: it hung up, or withdrew its ring, and then the reason is the caller's.
- (void)onEndedWithCallId:(NSString *)callId reason:(nullable NSString *)reason;
/// The other phone's audio joined, for the first time or again after a drop.
- (void)onRemoteJoinedWithCallId:(NSString *)callId;
/// One line of Stream's own log. The level is 0 for debug, 1 for info, 2 for a warning and 3 for an error.
- (void)onLogWithLevel:(NSInteger)level message:(NSString *)message;
/// A custom event from another user, whole, as Stream gave it. Only for the log.
- (void)onCustomEventWithRaw:(NSString *)raw;
/// The custom data of any other custom event from another user, whole, as JSON text. The backend's messages come this way.
- (void)onCustomDataWithCallId:(NSString *)callId senderId:(NSString *)senderId json:(NSString *)json;
/// A message for the call from another user: the JSON text their phone sent.
- (void)onMessageWithCallId:(NSString *)callId senderId:(NSString *)senderId message:(NSString *)message;
/// The other phone's audio left a call that nobody ended.
- (void)onRemoteLeftWithCallId:(NSString *)callId;
/// This phone's audio in the joined call: "reconnecting", "connected" again, or "lost" for good.
- (void)onCallConnectionWithCallId:(NSString *)callId state:(NSString *)state;
/// For the joined call's numbers. Stream's server says this phone's user (`local`) or the other one is speaking, or stopped.
- (void)onSpeakingWithCallId:(NSString *)callId local:(BOOL)local speaking:(BOOL)speaking;
/// For the joined call's numbers. Stream's grade for this phone's network: "poor", "good" or "excellent".
- (void)onNetworkQualityWithCallId:(NSString *)callId quality:(NSString *)quality;
/// For the joined call's numbers. One stats report, as JSON text: `sfu`, `session_id`, and what WebRTC said of the
/// call's sound: `bytes_sent`, `bytes_received`, `packets_lost`, `packets_received`, `uplink_loss_fraction`,
/// `round_trip_seconds`, `jitter_seconds`, `send_stream`, `receive_stream`. A key is left out when unknown.
- (void)onStatsWithCallId:(NSString *)callId json:(NSString *)json;
/// Stream needs a new login token.
- (void)onTokenNeeded:(LKStreamTokenAnswer)answer;
@end

/// One login to Stream. Call it on the main queue.
@protocol LKStreamBridge <NSObject>
@property (nonatomic, readonly) NSString *sdkVersion;
- (void)setListener:(nullable id<LKStreamBridgeListener>)listener;
/// Logs in. The listener's onConnectionState gives the result.
- (void)connectWithApiKey:(NSString *)apiKey userId:(NSString *)userId token:(NSString *)token;
/// Creates the call and rings `peerId`. `custom` is JSON text stored on the call.
- (void)ringWithCallType:(NSString *)callType callId:(NSString *)callId peerId:(NSString *)peerId custom:(NSString *)custom completion:(LKStreamCompletion)completion;
/// Asks Stream about a call a push named. `callerId` is nil when the call isn't ringing for this user any more.
- (void)ringingCallWithType:(NSString *)callType callId:(NSString *)callId completion:(LKStreamRingAnswer)completion;
- (void)acceptWithCallType:(NSString *)callType callId:(NSString *)callId completion:(LKStreamCompletion)completion;
- (void)rejectWithCallType:(NSString *)callType callId:(NSString *)callId reason:(NSString *)reason completion:(LKStreamCompletion)completion;
/// Joins the call's audio.
/// Sends the JSON text `message` to the call's other members.
- (void)sendWithCallType:(NSString *)callType callId:(NSString *)callId message:(NSString *)message completion:(LKStreamCompletion)completion;
- (void)joinWithCallType:(NSString *)callType callId:(NSString *)callId microphoneMuted:(BOOL)microphoneMuted speaker:(BOOL)speaker completion:(LKStreamCompletion)completion;
- (void)leaveWithCallType:(NSString *)callType callId:(NSString *)callId;
/// For the joined call. Returns NO when no call is joined.
- (BOOL)setMicrophoneMuted:(BOOL)muted;
/// Held: the microphone is off and the other phone isn't heard. Off hold: heard again, microphone on unless muted.
- (BOOL)setOnHold:(BOOL)onHold microphoneMuted:(BOOL)microphoneMuted;
- (BOOL)setSpeaker:(BOOL)speaker;
/// Logs out.
- (void)disconnect;
@end

NS_ASSUME_NONNULL_END
