// The Swift side of Lokal Calling's Stream provider. Stream's iOS SDK is Swift only, which Kotlin can't call.
// The app's build compiles this file, and Kotlin reaches it through Objective-C.
//
// The two protocols below are also written as an Objective-C header, which the SDK's Kotlin binds:
// kmp/sdk/providers/stream/src/nativeInterop/cinterop/LokalStreamShim.h. Change the two together. The names in
// @objc(...) must match the header exactly.
import Combine
import Foundation
import StreamVideo
#if canImport(StreamWebRTC)
import StreamWebRTC
#endif

/// A command's answer: nil when it worked, else what went wrong.
public typealias LKStreamCompletion = (String?) -> Void
/// The answer to a token request: nil when the app has no token.
public typealias LKStreamTokenAnswer = (String?) -> Void

/// What Stream reports. Calls about this user's own actions are left out. Called on the main queue.
@objc(LKStreamBridgeListener)
public protocol LKStreamBridgeListener: NSObjectProtocol {
    /// `error` is Stream's own short message and `code` its error code, when it gave one. `detail` is the whole error, for the log.
    @objc(onConnectionState:error:code:detail:)
    func onConnectionState(_ state: String, error: String?, code: String?, detail: String?)
    @objc(onRingWithCallType:callId:callerId:custom:)
    func onRing(withCallType callType: String, callId: String, callerId: String, custom: String?)
    @objc(onAcceptedWithCallId:)
    func onAccepted(withCallId callId: String)
    @objc(onRejectedWithCallId:reason:)
    func onRejected(withCallId callId: String, reason: String?)
    /// This user answered on one of their devices, this one included.
    @objc(onAnsweredOnOtherDeviceWithCallId:accepted:)
    func onAnsweredOnOtherDevice(withCallId callId: String, accepted: Bool)
    /// The other phone ended the call: it hung up, or withdrew its ring, and then the reason is the caller's.
    @objc(onEndedWithCallId:reason:)
    func onEnded(withCallId callId: String, reason: String?)
    @objc(onRemoteJoinedWithCallId:)
    func onRemoteJoined(withCallId callId: String)
    /// One line of Stream's own log. The level is 0 for debug, 1 for info, 2 for a warning and 3 for an error.
    @objc(onLogWithLevel:message:)
    func onLog(withLevel level: Int, message: String)
    /// A custom event from another user, whole, as Stream gave it. Only for the log.
    @objc(onCustomEventWithRaw:)
    func onCustomEvent(withRaw raw: String)
    /// The custom data of any other custom event from another user, whole, as JSON text. The backend's messages come this way.
    @objc(onCustomDataWithCallId:senderId:json:)
    func onCustomData(withCallId callId: String, senderId: String, json: String)
    /// A message for the call from another user: the JSON text their phone sent.
    @objc(onMessageWithCallId:senderId:message:)
    func onMessage(withCallId callId: String, senderId: String, message: String)
    /// The other phone's audio left a call that nobody ended.
    @objc(onRemoteLeftWithCallId:)
    func onRemoteLeft(withCallId callId: String)
    /// This phone's audio in the joined call: "reconnecting", "connected" again, or "lost" for good.
    @objc(onCallConnectionWithCallId:state:)
    func onCallConnection(withCallId callId: String, state: String)
    @objc(onSpeakingWithCallId:local:speaking:)
    func onSpeaking(withCallId callId: String, local: Bool, speaking: Bool)
    @objc(onNetworkQualityWithCallId:quality:)
    func onNetworkQuality(withCallId callId: String, quality: String)
    @objc(onStatsWithCallId:json:)
    func onStats(withCallId callId: String, json: String)
    @objc(onTokenNeeded:)
    func onTokenNeeded(_ answer: @escaping LKStreamTokenAnswer)
}

/// One login to Stream. Called on the main queue.
@objc(LKStreamBridge)
public protocol LKStreamBridge: NSObjectProtocol {
    @objc var sdkVersion: String { get }
    @objc(setListener:)
    func setListener(_ listener: LKStreamBridgeListener?)
    @objc(connectWithApiKey:userId:token:)
    func connect(withApiKey apiKey: String, userId: String, token: String)
    @objc(ringWithCallType:callId:peerId:custom:completion:)
    func ring(withCallType callType: String, callId: String, peerId: String, custom: String, completion: @escaping LKStreamCompletion)
    /// Asks Stream about a call a push named. No caller means the call isn't ringing for this user any more.
    @objc(ringingCallWithType:callId:completion:)
    func ringingCall(withType callType: String, callId: String, completion: @escaping (String?, String?, Bool) -> Void)
    @objc(acceptWithCallType:callId:completion:)
    func accept(withCallType callType: String, callId: String, completion: @escaping LKStreamCompletion)
    @objc(rejectWithCallType:callId:reason:completion:)
    func reject(withCallType callType: String, callId: String, reason: String, completion: @escaping LKStreamCompletion)
    @objc(sendWithCallType:callId:message:completion:)
    func send(withCallType callType: String, callId: String, message: String, completion: @escaping LKStreamCompletion)
    @objc(joinWithCallType:callId:microphoneMuted:speaker:completion:)
    func join(withCallType callType: String, callId: String, microphoneMuted: Bool, speaker: Bool, completion: @escaping LKStreamCompletion)
    @objc(leaveWithCallType:callId:)
    func leave(withCallType callType: String, callId: String)
    @objc(setMicrophoneMuted:)
    func setMicrophoneMuted(_ muted: Bool) -> Bool
    @objc(setSpeaker:)
    func setSpeaker(_ speaker: Bool) -> Bool
    /// Held: the microphone is off and the other phone isn't heard. Off hold: heard again, microphone on unless muted.
    @objc(setOnHold:microphoneMuted:)
    func setOnHold(_ onHold: Bool, microphoneMuted: Bool) -> Bool
    @objc(disconnect)
    func disconnect()
}

/// Turns Stream's Swift API (async functions and streams) into the callbacks of LKStreamBridge.
/// Kotlin finds this class by its Objective-C name and creates it with `new`.
@objc(LKStreamBridgeImpl)
public final class StreamBridge: NSObject, LKStreamBridge, @unchecked Sendable {
    private var client: StreamVideo?
    private weak var listener: LKStreamBridgeListener?
    private var userId = ""
    private var eventsTask: Task<Void, Never>?
    private var connection: AnyCancellable?
    private var wasConnected = false
    /// The call whose audio this phone joined or is joining.
    private var joined: Call?
    /// Follows the joined call's own connection.
    private var callWatch: AnyCancellable?
    /// Watches the joined call's numbers.
    private var statsWatch = Set<AnyCancellable>()
    /// What the app asked for last, on the main thread. A slow audio command reads it again after each wait.
    private var wantsMuted = false
    private var wantsHold = false
    /// The last audio command. The next one waits for it.
    private var audioWork: Task<Void, Never>?
    /// Calls whose request to ring is still out, and the reason each was withdrawn with meanwhile. Main thread.
    private var pendingRings = Set<String>()
    private var withdrawn = [String: String]()

    public var sdkVersion: String { SystemEnvironment.version }

    public func setListener(_ listener: LKStreamBridgeListener?) {
        self.listener = listener
        // Stream's own log goes to the listener, in place of the console.
        LokalLogDestination.sink = { [weak listener] level, message in listener?.onLog(withLevel: level, message: message) }
        // An app built for debugging gets Stream's detail. Stream builds each line before it is handed over, so in
        // any other build a line nobody reads would still cost the call something.
        #if DEBUG
        LogConfig.level = .debug
        #else
        LogConfig.level = .info
        #endif
        LogConfig.destinationTypes = [LokalLogDestination.self]
    }

    public func connect(withApiKey apiKey: String, userId: String, token: String) {
        self.userId = userId
        wasConnected = false
        // Creating the client starts the login.
        let client = StreamVideo(
            apiKey: apiKey,
            user: User(id: userId),
            token: UserToken(rawValue: token),
            tokenProvider: { [weak self] result in
                DispatchQueue.main.async {
                    guard let listener = self?.listener else { return result(.failure(NoToken())) }
                    listener.onTokenNeeded { token in
                        if let token { result(.success(UserToken(rawValue: token))) } else { result(.failure(NoToken())) }
                    }
                }
            }
        )
        self.client = client
        eventsTask = Task { [weak self] in
            for await event in client.subscribe() {
                DispatchQueue.main.async { self?.forward(event) }
            }
        }
        connection = client.state.$connection.receive(on: DispatchQueue.main).sink { [weak self] status in
            self?.report(status)
        }
        // The status alone doesn't say why a first login failed. Waiting on the login does.
        Task { [weak self] in
            do { try await client.connect() } catch {
                let (reason, code) = Self.brief(error)
                let detail = String(describing: error)
                let state = Self.isTokenError(error) ? "unauthorized" : "disconnected"
                DispatchQueue.main.async {
                    guard let self, self.client === client, !self.wasConnected else { return }
                    self.listener?.onConnectionState(state, error: reason, code: code, detail: detail)
                }
            }
        }
    }

    /// Whether Stream refused the login token, or the app had none to give. Reported as "unauthorized", so the app
    /// knows to connect again with fresh data. Stream's own checks are used, and its plain "not logged in" code.
    private static func isTokenError(_ error: Error) -> Bool {
        if error is NoToken { return true }
        if let api = error as? APIError { return api.isTokenExpiredError || api.isInvalidTokenError || api.code == 5 }
        guard let client = error as? ClientError else { return false }
        if let api = client.apiError { return isTokenError(api) }
        return client.underlyingError.map(isTokenError) ?? false
    }

    /// Stream's own short message for an error, and its error code when Stream's server gave one. The whole error
    /// is many lines long, which is no use as an error's message.
    private static func brief(_ error: Error) -> (String, String?) {
        if error is NoToken { return ("the app gave no token", nil) }
        if let api = error as? APIError { return (api.message, String(api.code)) }
        if let client = error as? ClientError {
            if let api = client.apiError { return brief(api) }
            if let under = client.underlyingError, !(under is ClientError) { return brief(under) }
            let text = client.localizedDescription
            if !text.isEmpty { return (text, nil) }
        }
        return (error.localizedDescription, nil)
    }

    private func report(_ status: ConnectionStatus) {
        switch status {
        case .connected:
            wasConnected = true
            listener?.onConnectionState("connected", error: nil, code: nil, detail: nil)
        case let .disconnected(error):
            // Stream reconnects by itself after a drop. Before the first login, it means the login failed.
            if wasConnected, error == nil {
                listener?.onConnectionState("reconnecting", error: nil, code: nil, detail: nil)
            } else if let error {
                let (reason, code) = Self.brief(error)
                listener?.onConnectionState(Self.isTokenError(error) ? "unauthorized" : "disconnected", error: reason, code: code, detail: String(describing: error))
            }
        case .connecting:
            if wasConnected { listener?.onConnectionState("reconnecting", error: nil, code: nil, detail: nil) }
        default:
            break
        }
    }

    /// Stream rings for the time set on the call type. Stream's create takes no ring time here, as Android's
    /// does, and setting it afterwards costs two more requests before the other phone rings.
    public func ring(withCallType callType: String, callId: String, peerId: String, custom: String, completion: @escaping LKStreamCompletion) {
        let userId = self.userId
        // Found first: a ring that can't start must not be left noted as pending.
        let call: Call
        do { call = try self.call(callType, callId) } catch { return completion(String(describing: error)) }
        pendingRings.insert(callId)
        run(completion) {
            do {
                _ = try await call.create(
                    memberIds: [userId, peerId], custom: [Self.customKey: .string(custom)], ring: true, video: false
                )
            } catch {
                await MainActor.run { self.pendingRings.remove(callId); self.withdrawn[callId] = nil }
                throw error
            }
            // The ring was withdrawn while this request was out. Stream may have taken the withdrawal first, and
            // then this request rang the other phone after it. So the ring is withdrawn again.
            let reason = await MainActor.run { () -> String? in
                self.pendingRings.remove(callId)
                return self.withdrawn.removeValue(forKey: callId)
            }
            if let reason { _ = try? await call.reject(reason: reason) }
        }
    }

    public func ringingCall(withType callType: String, callId: String, completion: @escaping (String?, String?, Bool) -> Void) {
        let userId = self.userId
        DispatchQueue.main.async { [weak self] in
            guard let call = self?.client?.call(callType: callType, callId: callId) else { return completion(nil, nil, false) }
            Task {
                // Fetching the call also makes Stream send this phone the call's events.
                // A request that fails says nothing about the call: it may still be ringing.
                guard let fetched = try? await call.get().call else { return DispatchQueue.main.async { completion(nil, nil, false) } }
                let callerId = fetched.createdBy.id
                let ring = fetched.session
                // Over, withdrawn by the caller, or already answered or declined by this user on a device.
                let over = fetched.endedAt != nil || callerId == userId || ring?.rejectedBy[callerId] != nil
                    || ring?.rejectedBy[userId] != nil || ring?.acceptedBy[userId] != nil
                var custom: String?
                if case let .string(text)? = fetched.custom[Self.customKey] { custom = text }
                DispatchQueue.main.async { completion(over ? nil : callerId, custom, true) }
            }
        }
    }

    public func accept(withCallType callType: String, callId: String, completion: @escaping LKStreamCompletion) {
        run(callType, callId, completion) { call in _ = try await call.accept() }
    }

    public func reject(withCallType callType: String, callId: String, reason: String, completion: @escaping LKStreamCompletion) {
        if pendingRings.contains(callId) { withdrawn[callId] = reason }
        run(callType, callId, completion) { call in _ = try await call.reject(reason: reason) }
    }

    /// One text value, as the call's custom data: both platforms read it the same way.
    public func send(withCallType callType: String, callId: String, message: String, completion: @escaping LKStreamCompletion) {
        run(callType, callId, completion) { call in _ = try await call.sendCustomEvent([Self.customKey: .string(message)]) }
    }

    public func join(withCallType callType: String, callId: String, microphoneMuted: Bool, speaker: Bool, completion: @escaping LKStreamCompletion) {
        let call: Call
        do { call = try self.call(callType, callId) } catch { return completion(String(describing: error)) }
        joined = call
        wantsMuted = microphoneMuted
        wantsHold = false
        audioWork = nil
        let client = self.client
        run(completion) {
            let started = Date()
            do {
                _ = try await call.join(callSettings: CallSettings(audioOn: !microphoneMuted, videoOn: false, speakerOn: speaker))
            } catch {
                // Stream's own text rarely says why. The call's ring facts do: Stream leaves a call by itself
                // when its ring time runs out, even in the middle of a join. Android's failure says the same.
                let millis = Int(Date().timeIntervalSince(started) * 1000)
                let (acceptedBy, ringTime) = await MainActor.run {
                    (call.state.session?.acceptedBy.keys.sorted() ?? [], call.state.settings?.ring.autoCancelTimeoutMs)
                }
                let ringing = await MainActor.run { client?.state.ringingCall?.cId == call.cId }
                throw JoinFailure(text: "\(error). The join ran for \(millis) ms. "
                    + "Stream's ring state: \(ringing ? "ringing" : "not ringing"), accepted by \(acceptedBy). "
                    + "Stream's ring time for this call: \(ringTime.map(String.init) ?? "unknown") ms.")
            }
            // The call was left while it joined: leave its audio too, or it would stay on.
            if await MainActor.run(body: { self.joined !== call }) {
                call.leave()
                return
            }
            // The other phone may have joined first, before this one was listening.
            if await !call.state.remoteParticipants.isEmpty {
                DispatchQueue.main.async { self.listener?.onRemoteJoined(withCallId: callId) }
            }
            // Checked again in the same step: a hang-up may have come since.
            await MainActor.run {
                guard self.joined === call else { return }
                self.watch(call); self.watchStats(call)
            }
        }
    }

    /// Reports the joined call's drops. Stream gets a dropped call back by itself, and gives up after a while.
    /// The short wait skips the states Stream passes through when the other phone ends the call.
    @MainActor private func watch(_ call: Call) {
        var dropped = false
        callWatch = call.state.$reconnectionStatus
            .removeDuplicates()
            .debounce(for: .milliseconds(Self.dropSettleMillis), scheduler: DispatchQueue.main)
            .sink { [weak self] status in
                guard let self, self.joined?.cId == call.cId else { return }
                switch status {
                case .reconnecting, .migrating:
                    if !dropped { dropped = true; self.listener?.onCallConnection(withCallId: call.callId, state: "reconnecting") }
                case .connected:
                    if dropped { dropped = false; self.listener?.onCallConnection(withCallId: call.callId, state: "connected") }
                case .disconnected:
                    self.listener?.onCallConnection(withCallId: call.callId, state: "lost")
                @unknown default:
                    break
                }
            }
    }

    /// Reports the joined call's numbers: who is speaking, the network's grade, and each stats report.
    @MainActor private func watchStats(_ call: Call) {
        let callId = call.callId
        // The ID, not the call: a watch that held the call would keep it alive.
        let cId = call.cId
        let tell: (@escaping (LKStreamBridgeListener) -> Void) -> Void = { [weak self] say in
            DispatchQueue.main.async {
                guard let self, self.joined?.cId == cId, let listener = self.listener else { return }
                say(listener)
            }
        }
        var watches = Set<AnyCancellable>()
        call.state.$localParticipant.map { $0?.isSpeaking ?? false }.removeDuplicates()
            .sink { speaking in tell { $0.onSpeaking(withCallId: callId, local: true, speaking: speaking) } }
            .store(in: &watches)
        // Any of them: a phone that rejoined is listed twice for a while, and only its new entry speaks.
        call.state.$remoteParticipants.map { $0.contains { $0.isSpeaking } }.removeDuplicates()
            .sink { speaking in tell { $0.onSpeaking(withCallId: callId, local: false, speaking: speaking) } }
            .store(in: &watches)
        call.state.$localParticipant.map { $0?.connectionQuality ?? .unknown }.removeDuplicates()
            .sink { quality in
                let name: String
                switch quality {
                case .poor: name = "poor"
                case .good: name = "good"
                case .excellent: name = "excellent"
                default: return
                }
                tell { $0.onNetworkQuality(withCallId: callId, quality: name) }
            }
            .store(in: &watches)
        // With each report: Stream's ID for this phone changes when it rejoins.
        var session = call.state.sessionId
        call.state.$sessionId.sink { session = $0 }.store(in: &watches)
        // Stream's ID for the call's session, and how many people are in the call.
        var callSession = call.state.session?.id
        call.state.$session.sink { callSession = $0?.id }.store(in: &watches)
        var people = call.state.participants.count
        call.state.$participants.sink { people = $0.count }.store(in: &watches)
        call.state.$statsReport.compactMap { $0 }
            .sink { report in
                var facts = Self.sample(report)
                if !report.datacenter.isEmpty { facts["sfu"] = report.datacenter }
                if !session.isEmpty { facts["session_id"] = session }
                if let callSession, !callSession.isEmpty { facts["call_session_id"] = callSession }
                if people > 0 { facts["participants"] = people }
                guard let data = try? JSONSerialization.data(withJSONObject: facts), let json = String(data: data, encoding: .utf8) else { return }
                tell { $0.onStats(withCallId: callId, json: json) }
            }
            .store(in: &watches)
        statsWatch = watches
    }

    /// What WebRTC's raw reports say of the call's sound. Stream's own ready-made numbers are about video.
    private static func sample(_ report: CallStatsReport) -> [String: Any] {
        var facts = [String: Any]()
        #if canImport(StreamWebRTC)
        let sent = audio(report.publisherRawStats, "outbound-rtp")
        let heard = audio(report.publisherRawStats, "remote-inbound-rtp")
        let got = audio(report.subscriberRawStats, "inbound-rtp")
        // The path in use is the one the transport names. An older nominated path can stay in the report after the
        // network changed, so "nominated" is only for a report with no such name.
        let entries = report.publisherRawStats?.statistics
        let selected = entries?.values.lazy.filter { $0.type == "transport" }.compactMap { $0.values["selectedCandidatePairId"] as? String }.first
        let path = selected.flatMap { entries?[$0]?.values } ?? entries?.values
            .first { $0.type == "candidate-pair" && ($0.values["nominated"] as? NSNumber)?.boolValue == true }?.values
        let numbers: [(String, NSObject?)] = [
            ("bytes_sent", sent?["bytesSent"]), ("bytes_received", got?["bytesReceived"]),
            ("packets_lost", got?["packetsLost"]), ("packets_received", got?["packetsReceived"]),
            ("uplink_loss_fraction", heard?["fractionLost"]),
            ("round_trip_seconds", heard?["roundTripTime"] ?? path?["currentRoundTripTime"]),
            ("jitter_seconds", got?["jitter"]),
            ("concealed_samples", got?["concealedSamples"]), ("samples_received", got?["totalSamplesReceived"]),
            ("concealment_events", got?["concealmentEvents"]),
            ("jitter_buffer_seconds", got?["jitterBufferDelay"]), ("jitter_buffer_emitted", got?["jitterBufferEmittedCount"]),
        ]
        // Only real numbers: JSON has no "not a number", and writing one would stop the app.
        for (key, value) in numbers { if let number = value as? NSNumber, number.doubleValue.isFinite { facts[key] = number } }
        if let id = sent?["ssrc"] as? NSNumber { facts["send_stream"] = id.stringValue }
        if let id = got?["ssrc"] as? NSNumber { facts["receive_stream"] = id.stringValue }
        // This phone's end of the path: a relay (TURN) or not, the relay's protocol and the kind of network.
        if let id = path?["localCandidateId"] as? String, let local = report.publisherRawStats?.statistics[id]?.values {
            if let type = local["candidateType"] as? String { facts["relayed"] = type == "relay" }
            if let relay = local["relayProtocol"] as? String { facts["relay_protocol"] = relay }
            if let network = local["networkType"] as? String { facts["network_type"] = network }
        }
        #endif
        return facts
    }

    #if canImport(StreamWebRTC)
    private static func audio(_ report: RTCStatisticsReport?, _ type: String) -> [String: NSObject]? {
        func packets(_ entry: RTCStatistics) -> Int64 {
            ((entry.values["packetsReceived"] ?? entry.values["packetsSent"]) as? NSNumber)?.int64Value ?? 0
        }
        return report?.statistics.values
            .filter { $0.type == type && (($0.values["kind"] ?? $0.values["mediaType"]) as? String) == "audio" }
            // A phone that rejoined leaves its old entry behind for a while. The busier one is the live one.
            .max { packets($0) < packets($1) }?.values
    }
    #endif

    /// Ending comes first, so the other phone hears "ended" before "left". The microphone closes at once.
    public func leave(withCallType callType: String, callId: String) {
        guard let client else { return }
        if joined?.callId == callId { joined = nil; callWatch = nil; statsWatch.removeAll() }
        let call = client.call(callType: callType, callId: callId)
        Task { try? await call.microphone.disable() }
        // Whichever comes first leaves: the end of the call, or the limit on waiting for it.
        let leaving = LeaveOnce(call)
        Task { _ = try? await call.end(); await leaving.leave() }
        Task { try? await Task.sleep(nanoseconds: Self.endCallWaitMillis * 1_000_000); await leaving.leave() }
    }

    /// Leaves a call's audio once, however many ask.
    @MainActor
    private final class LeaveOnce {
        private let call: Call
        private var left = false
        nonisolated init(_ call: Call) { self.call = call }
        func leave() {
            if left { return }
            left = true
            call.leave()
        }
    }

    public func setMicrophoneMuted(_ muted: Bool) -> Bool {
        guard joined != nil else { return false }
        wantsMuted = muted
        return audio { call in await self.applyMicrophone(call) }
    }

    public func setSpeaker(_ speaker: Bool) -> Bool {
        audio { call in
            if speaker { try? await call.speaker.enableSpeakerPhone() } else { try? await call.speaker.disableSpeakerPhone() }
        }
    }

    public func setOnHold(_ onHold: Bool, microphoneMuted: Bool) -> Bool {
        guard joined != nil else { return false }
        wantsHold = onHold
        wantsMuted = microphoneMuted
        return audio { call in
            let held = await MainActor.run { self.wantsHold }
            if held { try? await call.speaker.disableAudioOutput() } else { try? await call.speaker.enableAudioOutput() }
            await self.applyMicrophone(call)
        }
    }

    /// Runs an audio command after the one before it, so two commands can't finish in the wrong order.
    /// False without a joined call.
    private func audio(_ step: @escaping (Call) async -> Void) -> Bool {
        guard let call = joined else { return false }
        let before = audioWork
        audioWork = Task {
            await before?.value
            // The call may have been left while this waited. Then nothing is changed: an unmute would open the
            // microphone of a call that is over.
            guard await MainActor.run(body: { self.joined === call }) else { return }
            await step(call)
        }
        return true
    }

    /// Sets the microphone from what the app asked for last, read now: a mute that came during a slow step counts.
    private func applyMicrophone(_ call: Call) async {
        // Off as well when the call was left meanwhile, during this command's own waits.
        let off = await MainActor.run { self.joined !== call || self.wantsHold || self.wantsMuted }
        if off { try? await call.microphone.disable() } else { try? await call.microphone.enable() }
    }

    public func disconnect() {
        eventsTask?.cancel()
        eventsTask = nil
        connection = nil
        callWatch = nil
        statsWatch.removeAll()
        joined?.leave()
        joined = nil
        audioWork = nil
        pendingRings.removeAll()
        withdrawn.removeAll()
        listener = nil
        let client = self.client
        self.client = nil
        Task { await client?.disconnect() }
    }

    private func call(_ callType: String, _ callId: String) throws -> Call {
        guard let client else { throw NotConnected() }
        return client.call(callType: callType, callId: callId)
    }

    /// Finds the call first, on the caller's thread, the main one: `client` is set and cleared there. Then runs the step.
    private func run(_ callType: String, _ callId: String, _ completion: @escaping LKStreamCompletion, _ step: @escaping (Call) async throws -> Void) {
        let call: Call
        do { call = try self.call(callType, callId) } catch { return completion(String(describing: error)) }
        run(completion) { try await step(call) }
    }

    /// Runs an async step and answers on the main queue, with the error's text or nil.
    private func run(_ completion: @escaping LKStreamCompletion, _ step: @escaping () async throws -> Void) {
        Task {
            var failure: String?
            do { try await step() } catch { failure = String(describing: error) }
            let result = failure
            DispatchQueue.main.async { completion(result) }
        }
    }

    /// A join's failure with the call's ring facts added. Its description is the text Kotlin reports.
    private struct JoinFailure: Error, CustomStringConvertible {
        let text: String
        var description: String { text }
    }

    /// A call's ID from Stream's "type:id".
    private func callId(_ cid: String) -> String {
        cid.split(separator: ":", maxSplits: 1).last.map(String.init) ?? cid
    }

    private func forward(_ event: VideoEvent) {
        guard let listener else { return }
        switch event {
        case let .typeCallRingEvent(ring):
            guard ring.user.id != userId else { return }
            var custom: String?
            if case let .string(text)? = ring.call.custom[Self.customKey] { custom = text }
            // Fetching the call makes Stream send this phone the call's custom events: the backend's messages.
            // A ring alone doesn't. It runs beside the ring, and a failure only leaves the phone without them.
            if let call = client?.call(callType: ring.call.type, callId: ring.call.id) {
                Task { _ = try? await call.get() }
            }
            listener.onRing(withCallType: ring.call.type, callId: ring.call.id, callerId: ring.user.id, custom: custom)
        case let .typeCallAcceptedEvent(accepted):
            if accepted.user.id != userId {
                listener.onAccepted(withCallId: accepted.call.id)
            } else {
                listener.onAnsweredOnOtherDevice(withCallId: accepted.call.id, accepted: true)
            }
        case let .typeCallRejectedEvent(rejected):
            // This user, on this device or another.
            if rejected.user.id == userId {
                listener.onAnsweredOnOtherDevice(withCallId: rejected.call.id, accepted: false)
                return
            }
            // The caller rejecting their own call is a ring withdrawn.
            if rejected.user.id == rejected.call.createdBy.id {
                listener.onEnded(withCallId: rejected.call.id, reason: rejected.reason)
            } else {
                listener.onRejected(withCallId: rejected.call.id, reason: rejected.reason)
            }
        case let .typeCustomVideoEvent(custom):
            if custom.user.id != userId {
                listener.onCustomEvent(withRaw: String(describing: custom))
                // A phone's message is one text value. Anything else is passed on whole: the backend sends plain JSON.
                if case let .string(text)? = custom.custom[Self.customKey] {
                    listener.onMessage(withCallId: callId(custom.callCid), senderId: custom.user.id, message: text)
                } else if let data = try? JSONEncoder().encode(custom.custom), let json = String(data: data, encoding: .utf8) {
                    listener.onCustomData(withCallId: callId(custom.callCid), senderId: custom.user.id, json: json)
                }
            }
        case let .typeCallEndedEvent(ended):
            listener.onEnded(withCallId: ended.call.id, reason: nil)
        case let .typeCallSessionParticipantJoinedEvent(joined):
            if joined.participant.user.id != userId { listener.onRemoteJoined(withCallId: callId(joined.callCid)) }
        case let .typeCallSessionParticipantLeftEvent(left):
            // Nobody ended the call, so the other phone dropped: a phone that hangs up ends the call first.
            if left.participant.user.id != userId { listener.onRemoteLeft(withCallId: callId(left.callCid)) }
        default:
            break
        }
    }

    /// The key of the call's custom data that holds this SDK's data, as JSON text. Android uses the same.
    private static let customKey = "lokal"
    /// How long leaving waits for Stream to end the call for the other phone.
    private static let endCallWaitMillis: UInt64 = 1_500
    private static let dropSettleMillis = 500
}

private struct NotConnected: Error, CustomStringConvertible {
    var description: String { "Stream is not connected." }
}

private struct NoToken: Error {}

/// Passes each line of Stream's log on, with its level, the file it came from and the line there.
final class LokalLogDestination: BaseLogDestination, @unchecked Sendable {
    /// Where the lines go. Stream makes the destination itself, so this can't be handed to it.
    nonisolated(unsafe) static var sink: ((Int, String) -> Void)?

    override func process(logDetails: LogDetails) {
        let file = (String(describing: logDetails.fileName) as NSString).lastPathComponent
        var line = "[\(file):\(logDetails.lineNumber)] \(logDetails.message)"
        if let error = logDetails.error { line += ", problem=\(error)" }
        Self.sink?(logDetails.level.rawValue, line)
    }
}
