import AVFoundation
import Speech

// Never fall back to sending audio to a speech service.
final class PlacementSpeech {
    private let engine = AVAudioEngine()
    private let recognizer = SFSpeechRecognizer(locale: Locale(identifier: "en-US"))
    private var task: SFSpeechRecognitionTask?
    private var completion: ((String) -> Void)?
    private var recording = false
    private var transcript = ""
    private var stopTimer: Timer?

    func start(_ completion: @escaping (String) -> Void) {
        self.completion = completion
        guard recognizer?.supportsOnDeviceRecognition == true else { finish(); return }
        SFSpeechRecognizer.requestAuthorization { [weak self] status in
            DispatchQueue.main.async {
                guard status == .authorized, self?.completion != nil else { self?.finish(); return }
                AVAudioApplication.requestRecordPermission { [weak self] granted in
                    DispatchQueue.main.async {
                        if granted { self?.record() } else { self?.finish() }
                    }
                }
            }
        }
    }

    private func record() {
        guard completion != nil else { return }
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.record, mode: .measurement)
            try session.setActive(true)
            let input = engine.inputNode
            let format = input.outputFormat(forBus: 0)
            guard format.channelCount > 0, format.sampleRate > 0 else { finish(); return }
            let request = SFSpeechAudioBufferRecognitionRequest()
            request.requiresOnDeviceRecognition = true
            request.shouldReportPartialResults = true
            input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in
                request.append(buffer)
            }
            recording = true
            try engine.start()
            stopTimer = Timer.scheduledTimer(withTimeInterval: 12, repeats: false) { [weak self] _ in
                self?.finish(accept: true)
            }
            task = recognizer?.recognitionTask(with: request) { [weak self] result, error in
                DispatchQueue.main.async {
                    guard let self, self.completion != nil else { return }
                    if let result {
                        self.transcript = result.bestTranscription.formattedString
                        self.stopTimer?.fireDate = Date().addingTimeInterval(1.6)
                    }
                    if result?.isFinal == true || error != nil { self.finish(accept: true) }
                }
            }
        } catch { finish() }
    }

    func finish(accept: Bool = false) {
        guard let callback = completion else { return }
        completion = nil
        stopTimer?.invalidate()
        if recording {
            engine.stop()
            engine.inputNode.removeTap(onBus: 0)
            recording = false
        }
        task?.cancel()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        callback(accept ? transcript : "")
    }
}
