import AVFoundation
import ExpoModulesCore

/// Test only: a game's own sound, to test how a call meets it. It plays a short melody in a loop through an
/// `AVAudioEngine`, as games do, without changing the audio session. When the session changes under it, as when a
/// call starts, iOS stops the engine and says its configuration changed. A game starts it again, and so does this.
/// The Compose demo's GameSound.ios.kt does the same. Main queue.
public class GameSoundModule: Module {
  private static let sampleRate = 44_100
  private var engine: AVAudioEngine?
  private var changes: NSObjectProtocol?

  public func definition() -> ModuleDefinition {
    Name("GameSound")
    // A restart after the audio changed: { message, good }.
    Events("onReport")
    // Starts the loop. Returns why it couldn't, or nil.
    AsyncFunction("start") { () -> String? in self.start() }.runOnQueue(.main)
    AsyncFunction("stop") { () -> Void in self.stop() }.runOnQueue(.main)
    OnDestroy { DispatchQueue.main.async { self.stop() } }
  }

  private func start() -> String? {
    if engine != nil { return nil }
    let engine = AVAudioEngine()
    let player = AVAudioPlayerNode()
    let samples = GameSoundModule.melody(sampleRate: GameSoundModule.sampleRate)
    guard let format = AVAudioFormat(standardFormatWithSampleRate: Double(GameSoundModule.sampleRate), channels: 1),
      let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(samples.count)),
      let channel = buffer.floatChannelData?[0]
    else { return "Can't make the sound's buffer" }
    for (index, sample) in samples.enumerated() { channel[index] = sample }
    buffer.frameLength = AVAudioFrameCount(samples.count)
    engine.attach(player)
    engine.connect(player, to: engine.mainMixerNode, format: format)
    self.engine = engine
    changes = NotificationCenter.default.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: .main) { [weak self] _ in
      let failure = GameSoundModule.play(engine, player, buffer)
      // Nothing plays now. The engine is let go, so the next start makes a new one and doesn't report a sound that isn't there.
      if failure != nil { self?.stop() }
      self?.sendEvent("onReport", [
        "message": failure.map { "The audio changed under it, and it can't start again: \($0)" } ?? "The audio changed under it: started again",
        "good": failure == nil,
      ])
    }
    if let failure = GameSoundModule.play(engine, player, buffer) {
      stop()
      return "Can't play: \(failure)"
    }
    return nil
  }

  /// Starts the engine and plays the buffer in a loop. Returns why it couldn't, or nil.
  private static func play(_ engine: AVAudioEngine, _ player: AVAudioPlayerNode, _ buffer: AVAudioPCMBuffer) -> String? {
    do { try engine.start() } catch { return error.localizedDescription }
    // Drops what it had scheduled before a restart, so the loop isn't queued twice.
    player.stop()
    player.scheduleBuffer(buffer, at: nil, options: .loops, completionHandler: nil)
    player.play()
    return nil
  }

  private func stop() {
    if let changes { NotificationCenter.default.removeObserver(changes) }
    changes = nil
    engine?.stop()
    engine = nil
  }

  /// Four rising notes and a pause, 1.2 s in all, as mono samples from -1 to 1. A tune is easy to tell apart from a
  /// voice, so it's easy to hear when it reaches the other phone.
  private static func melody(sampleRate: Int) -> [Float] {
    // C5, E5, G5 and C6.
    let notes = [523.25, 659.25, 783.99, 1046.5]
    let note = sampleRate * 15 / 100
    let pause = sampleRate * 60 / 100
    // Each note fades in and out over 10 ms, so it doesn't click.
    let fade = sampleRate / 100
    var samples = [Float](repeating: 0, count: notes.count * note + pause)
    for (n, frequency) in notes.enumerated() {
      for i in 0..<note {
        let level = Double(min(i, note - 1 - i, fade)) / Double(fade)
        samples[n * note + i] = Float(0.3 * level * sin(2 * Double.pi * frequency * Double(i) / Double(sampleRate)))
      }
    }
    return samples
  }
}
