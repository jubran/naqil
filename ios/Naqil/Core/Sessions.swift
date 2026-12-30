import Foundation

struct FileInfo: Codable, Equatable, Sendable {
    var name: String
    var size: Int64
}

private struct Message: Codable {
    var t: String
    var device: String?
    var platform: String?
    var files: [FileInfo]?
}

struct OutgoingFile: Sendable {
    let name: String
    let size: Int64
    let url: URL
}

struct Offer: Sendable {
    let device: String
    let platform: String
    let files: [FileInfo]
    var totalSize: Int64 { files.reduce(0) { $0 + $1.size } }
}

/// Where received bytes go. Called in order, never from two tasks at once.
protocol FileSink: AnyObject {
    func begin(_ file: FileInfo) throws
    func write(_ data: Data) throws
    func finish() throws
    /// Drops the file in progress, if there is one. Finished files stay.
    func abort()
}

private let maxFiles = 2000
private let chunkSize = 256 * 1024
private let handshakeSeconds = 15.0
private let decisionSeconds = 180.0
private let idleSeconds = 45.0

private extension SecureChannel {
    func send(_ message: Message) async throws {
        try await send(.json, JSONEncoder().encode(message))
    }
}

private extension Frame {
    func message() throws -> Message {
        guard kind == .json, let message = try? JSONDecoder().decode(Message.self, from: body) else { throw Failure.tampered }
        return message
    }
}

/// What sending and receiving share: one stream, one outcome, a deadline and cancelling.
class Session: @unchecked Sendable {
    let stream: ByteStream
    private let lock = NSLock()
    private var _outcome: Failure?
    private var _deadline = Date.distantFuture
    private var _finished = false
    private var _goodbye: Task<Void, Never>?
    private var _channel: SecureChannel?

    init(stream: ByteStream) { self.stream = stream }

    fileprivate var channel: SecureChannel? {
        get { lock.withLock { _channel } }
        set { lock.withLock { _channel = newValue } }
    }

    /// Runs to the end. Throws only `Failure`.
    final func run() async throws {
        let watchdog = Task { [weak self] in
            while !Task.isCancelled {
                try await Task.sleep(nanoseconds: 500_000_000)
                guard let self else { return }
                if self.isLate { self.fail(.timeout) }
            }
        }
        var problem: Error?
        do {
            allow(handshakeSeconds)
            try await work()
        } catch {
            problem = error
        }
        let (outcome, goodbye) = lock.withLock { () -> (Failure?, Task<Void, Never>?) in
            _finished = true
            return (_outcome, _goodbye)
        }
        await goodbye?.value
        watchdog.cancel()
        cleanUp()
        stream.close()
        if let problem { throw outcome ?? (problem as? Failure) ?? .connectionLost }
    }

    /// Tells the other side, then closes. `run` waits for this, so the notice is not cut off.
    final func cancel() {
        lock.withLock {
            guard !_finished, _outcome == nil else { return }
            _outcome = .cancelled
            let stream = stream
            let channel = _channel
            _goodbye = Task {
                // A stuck connection must not hold the cancel back.
                let limit = Task {
                    try await Task.sleep(nanoseconds: 1_000_000_000)
                    stream.close()
                }
                try? await channel?.send(Message(t: "cancel"))
                try? await Task.sleep(nanoseconds: 300_000_000)
                limit.cancel()
                stream.close()
            }
        }
    }

    fileprivate func checkCancelled() throws {
        if let outcome = lock.withLock({ _outcome }) { throw outcome }
    }

    fileprivate func allow(_ seconds: Double) {
        lock.withLock { _deadline = Date(timeIntervalSinceNow: seconds) }
    }

    fileprivate func fail(_ failure: Failure) {
        // The first outcome wins.
        lock.withLock { if !_finished, _outcome == nil { _outcome = failure } }
        stream.close()
    }

    private var isLate: Bool { lock.withLock { Date() > _deadline } }

    fileprivate func work() async throws {}
    fileprivate func cleanUp() {}
}

final class SendSession: Session, @unchecked Sendable {
    enum Event: Sendable {
        case code(String)
        case accepted
        case progress(fileIndex: Int, bytes: Int64)
    }

    private let device: String
    private let files: [OutgoingFile]
    private let onEvent: @Sendable (Event) -> Void

    init(stream: ByteStream, device: String, files: [OutgoingFile], onEvent: @escaping @Sendable (Event) -> Void) {
        self.device = device
        self.files = files
        self.onEvent = onEvent
        super.init(stream: stream)
    }

    override fileprivate func work() async throws {
        let channel = try await SecureChannel.asSender(stream)
        self.channel = channel
        onEvent(.code(channel.code))
        try await channel.send(Message(t: "offer", device: device, platform: "ios", files: files.map { FileInfo(name: $0.name, size: $0.size) }))

        allow(decisionSeconds)
        switch try await channel.receive().message().t {
        case "accept": onEvent(.accepted)
        case "reject": throw Failure.rejected
        case "busy": throw Failure.busy
        case "cancel": throw Failure.cancelledByPeer
        default: throw Failure.tampered
        }

        // The receiver can cancel while we are busy writing, so its answer is read on the side.
        let answer = Task { [self] in
            do {
                switch try await channel.receive().message().t {
                case "done": return true
                case "cancel": fail(.cancelledByPeer)
                default: fail(.tampered)
                }
            } catch {
                fail(error as? Failure ?? .connectionLost)
            }
            return false
        }

        allow(idleSeconds)
        var total: Int64 = 0
        for (index, file) in files.enumerated() {
            onEvent(.progress(fileIndex: index, bytes: total))
            guard file.size > 0 else { continue }
            guard let handle = try? FileHandle(forReadingFrom: file.url) else { throw await unreadable() }
            defer { try? handle.close() }
            var left = file.size
            while left > 0 {
                try checkCancelled()
                guard let chunk = try? handle.read(upToCount: Int(min(left, Int64(chunkSize)))), !chunk.isEmpty else {
                    throw await unreadable()
                }
                try await channel.send(.data, chunk)
                allow(idleSeconds)
                left -= Int64(chunk.count)
                total += Int64(chunk.count)
                onEvent(.progress(fileIndex: index, bytes: total))
            }
        }
        try await channel.send(Message(t: "end"))
        guard await answer.value else {
            try checkCancelled()
            throw Failure.connectionLost
        }
    }

    private func unreadable() async -> Failure {
        try? await channel?.send(Message(t: "cancel"))
        return .fileChanged
    }
}

final class ReceiveSession: Session, @unchecked Sendable {
    enum Event: Sendable {
        /// Answer with `accept()` or `reject()`.
        case offer(Offer, code: String)
        case progress(fileIndex: Int, bytes: Int64)
    }

    private let sink: FileSink
    private let onEvent: @Sendable (Event) -> Void
    private let acceptLock = NSLock()
    private var _accepted = false

    init(stream: ByteStream, sink: FileSink, onEvent: @escaping @Sendable (Event) -> Void) {
        self.sink = sink
        self.onEvent = onEvent
        super.init(stream: stream)
    }

    func accept() {
        let first = acceptLock.withLock { () -> Bool in
            defer { _accepted = true }
            return !_accepted
        }
        guard first else { return }
        allow(idleSeconds)
        answer("accept")
    }

    func reject() { answer("reject") }

    /// Refuses without asking anyone, when another transfer is running.
    func refuseAsBusy() { answer("busy") }

    private func answer(_ type: String) {
        Task {
            do {
                try await channel?.send(Message(t: type))
                if type != "accept" { fail(.rejected) }
            } catch {
                fail(.connectionLost)
            }
        }
    }

    private var accepted: Bool { acceptLock.withLock { _accepted } }

    override fileprivate func work() async throws {
        let channel = try await SecureChannel.asReceiver(stream)
        self.channel = channel
        let message = try await channel.receive().message()
        if message.t == "cancel" { throw Failure.cancelledByPeer }
        let listed = message.files ?? []
        guard message.t == "offer", !listed.isEmpty, listed.count <= maxFiles,
              listed.allSatisfy({ $0.size >= 0 && $0.size <= 1 << 50 }) else { throw Failure.tampered }
        let files = listed.map { FileInfo(name: safeFileName($0.name), size: $0.size) }
        allow(decisionSeconds)
        onEvent(.offer(Offer(device: cleanLabel(message.device ?? ""), platform: message.platform ?? "", files: files), code: channel.code))

        var index = 0
        var isOpen = false
        var left: Int64 = 0
        var total: Int64 = 0

        /// Opens the next file that has bytes, saving the empty ones on the way.
        func openNext() throws -> Bool {
            while index < files.count {
                try sink.begin(files[index])
                if files[index].size > 0 {
                    left = files[index].size
                    isOpen = true
                    return true
                }
                try sink.finish()
                index += 1
            }
            return false
        }

        while true {
            let frame = try await channel.receive()
            if frame.kind == .data {
                let count = Int64(frame.body.count)
                guard accepted, count > 0 else { throw Failure.tampered }
                if !isOpen {
                    guard try openNext() else { throw Failure.tampered }
                }
                guard count <= left else { throw Failure.tampered }
                try sink.write(frame.body)
                left -= count
                total += count
                allow(idleSeconds)
                onEvent(.progress(fileIndex: index, bytes: total))
                if left == 0 {
                    try sink.finish()
                    isOpen = false
                    index += 1
                }
            } else {
                switch try frame.message().t {
                case "cancel": throw Failure.cancelledByPeer
                case "end":
                    guard accepted, !isOpen, try !openNext() else { throw Failure.tampered }
                    try await channel.send(Message(t: "done"))
                    return
                default: throw Failure.tampered
                }
            }
        }
    }

    override fileprivate func cleanUp() { sink.abort() }
}
