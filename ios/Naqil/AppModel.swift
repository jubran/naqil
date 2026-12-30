import Network
import Observation
import Photos
import SwiftUI
import UIKit
import UniformTypeIdentifiers

enum Phase { case preparing, connecting, waiting, asking, moving, done, failed }

enum Problem { case unreachable, unreadable, failure(Failure) }

struct Transfer {
    let sending: Bool
    let peer: String
    var phase: Phase
    var code = ""
    var names: [String] = []
    var total: Int64 = 0
    var fileIndex = 0
    var bytes: Int64 = 0
    var bytesPerSecond: Int64 = 0
    var fits = true
    /// What arrived, once it is over.
    var saved: [URL] = []
    var problem: Problem?

    var isOver: Bool { phase == .done || phase == .failed }
}

struct SavedFile: Identifiable, Equatable {
    let url: URL
    let size: Int64
    let date: Date
    var id: URL { url }
    var name: String { url.lastPathComponent }
    var type: UTType { UTType(filenameExtension: url.pathExtension) ?? .data }
    var isMedia: Bool { type.conforms(to: .image) || type.conforms(to: .movie) }
}

/// The one place that knows about the running transfer.
@MainActor
@Observable
final class AppModel {
    let nearby = Nearby()
    private(set) var transfer: Transfer?
    private(set) var received: [SavedFile] = []
    /// Files handed over by another app, waiting for a device to be picked.
    private(set) var shared: [OutgoingFile] = []
    private(set) var deviceName: String

    // A number tells late events of an old transfer from the current one.
    @ObservationIgnored private var turn = 0
    @ObservationIgnored private var session: Session?
    @ObservationIgnored private var started: Date?
    @ObservationIgnored private var backgroundTask = UIBackgroundTaskIdentifier.invalid
    @ObservationIgnored private let id: String

    private static let folder = URL.documentsDirectory

    init() {
        let defaults = UserDefaults.standard
        deviceName = defaults.string(forKey: "name") ?? UIDevice.current.name
        if let known = defaults.string(forKey: "id") {
            id = known
        } else {
            id = String(UUID().uuidString.lowercased().prefix(8))
            defaults.set(id, forKey: "id")
        }
        Outbox.empty()
        nearby.onConnection = { [weak self] in self?.receive($0) }
    }

    private var myself: PeerName { PeerName(name: deviceName, id: id, platform: "i") }

    // MARK: Life of the screen

    func becameVisible() {
        endBackgroundTask()
        nearby.start(as: myself)
        refreshReceived()
        #if DEBUG
        runSimulatorTest()
        #endif
    }

    #if DEBUG
    /// scripts/simulator.sh has nobody to tap the buttons. Not in the released app.
    private func runSimulatorTest() {
        let environment = ProcessInfo.processInfo.environment
        guard let address = environment["NAQIL_TEST_SEND_TO"], let endpoint = Nearby.endpoint(address: address), transfer == nil else { return }
        let urls = received.map(\.url)
        send(to: endpoint, named: address) { await Outbox.add(urls) }
    }
    #endif

    func wentToBackground() {
        // iOS closes listening sockets of a sleeping app, so they are opened anew on return.
        nearby.stop()
        guard let transfer, !transfer.isOver else { return }
        // Gives a running transfer some more seconds, which finishes the short ones.
        backgroundTask = UIApplication.shared.beginBackgroundTask { [weak self] in
            MainActor.assumeIsolated { self?.endBackgroundTask() }
        }
    }

    private func endBackgroundTask() {
        guard backgroundTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTask)
        backgroundTask = .invalid
    }

    func rename(_ raw: String) {
        let name = cleanLabel(raw)
        deviceName = name.isEmpty ? UIDevice.current.name : name
        UserDefaults.standard.set(deviceName, forKey: "name")
        nearby.stop()
        nearby.start(as: myself)
    }

    // MARK: Received files

    func refreshReceived() {
        let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey]
        let urls = (try? FileManager.default.contentsOfDirectory(at: Self.folder, includingPropertiesForKeys: Array(keys), options: .skipsHiddenFiles)) ?? []
        received = urls.compactMap { url in
            guard let values = try? url.resourceValues(forKeys: keys), values.isRegularFile == true else { return nil }
            return SavedFile(url: url, size: Int64(values.fileSize ?? 0), date: values.contentModificationDate ?? .distantPast)
        }
        .sorted { $0.date > $1.date }
    }

    func delete(_ file: SavedFile) {
        try? FileManager.default.removeItem(at: file.url)
        refreshReceived()
    }

    func saveToPhotos(_ file: SavedFile) async -> Bool {
        let url = file.url
        let isVideo = file.type.conforms(to: .movie)
        let access = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard access == .authorized || access == .limited else { return false }
        do {
            try await PHPhotoLibrary.shared().performChanges {
                _ = isVideo ? PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url)
                    : PHAssetChangeRequest.creationRequestForAssetFromImage(atFileURL: url)
            }
            return true
        } catch {
            return false
        }
    }

    // MARK: Sending

    func takeShared(_ url: URL) {
        Task {
            if let file = await Outbox.add(url) { shared.append(file) }
        }
    }

    func dropShared() { shared = [] }

    func sendShared(to endpoint: NWEndpoint, named name: String) {
        let files = shared
        shared = []
        send(to: endpoint, named: name) { files }
    }

    /// `prepare` gives nil when a file cannot be read.
    func send(to endpoint: NWEndpoint, named name: String, prepare: @escaping () async -> [OutgoingFile]?) {
        guard let turn = begin(Transfer(sending: true, peer: name, phase: .preparing)) else { return }
        Task {
            guard let files = await prepare(), !files.isEmpty else { return end(turn, .unreadable) }
            guard turn == self.turn else { return }
            transfer?.phase = .connecting
            transfer?.names = files.map(\.name)
            transfer?.total = files.reduce(0) { $0 + $1.size }

            let stream = ConnectionStream(NWConnection(to: endpoint, using: Nearby.parameters()))
            do { try await stream.open() } catch { return end(turn, .unreachable) }
            guard turn == self.turn else { return stream.close() }

            let progress = Throttle()
            let session = SendSession(stream: stream, device: deviceName, files: files) { [weak self] event in
                if case .progress = event, !progress.isDue() { return }
                Task { @MainActor in self?.handle(event, turn) }
            }
            self.session = session
            await run(session, turn)
        }
    }

    private func handle(_ event: SendSession.Event, _ turn: Int) {
        guard turn == self.turn, transfer?.isOver == false else { return }
        switch event {
        case .code(let code):
            transfer?.code = code
            transfer?.phase = .waiting
        case .accepted:
            startMoving()
        case .progress(let index, let bytes):
            show(index, bytes)
        }
    }

    // MARK: Receiving

    private func receive(_ connection: NWConnection) {
        let stream = ConnectionStream(connection)
        let holder = Holder()
        let progress = Throttle()
        let sink = FolderSink(folder: Self.folder)
        let session = ReceiveSession(stream: stream, sink: sink) { [weak self] event in
            if case .progress = event, !progress.isDue() { return }
            Task { @MainActor in self?.handle(event, holder) }
        }
        holder.session = session
        Task {
            do { try await stream.open() } catch { return }
            do {
                try await session.run()
                if let turn = holder.turn { end(turn, nil, sink.saved) }
            } catch {
                holder.isOver = true
                if let turn = holder.turn { end(turn, .failure(error as? Failure ?? .connectionLost), sink.saved) }
            }
        }
    }

    private func handle(_ event: ReceiveSession.Event, _ holder: Holder) {
        switch event {
        case .offer(let offer, let code):
            // The other side can be gone before this reaches the screen.
            guard !holder.isOver, let session = holder.session else { return }
            var asking = Transfer(sending: false, peer: offer.device, phase: .asking, code: code)
            asking.names = offer.files.map(\.name)
            asking.total = offer.totalSize
            asking.fits = offer.totalSize < Self.freeSpace()
            guard let turn = begin(asking, session) else { return session.refuseAsBusy() }
            holder.turn = turn
            #if DEBUG
            if ProcessInfo.processInfo.environment["NAQIL_TEST_ACCEPT"] != nil { accept() }
            #endif
        case .progress(let index, let bytes):
            guard holder.turn == turn, transfer?.isOver == false else { return }
            show(index, bytes)
        }
    }

    func accept() {
        guard transfer?.phase == .asking, let session = session as? ReceiveSession else { return }
        startMoving()
        session.accept()
    }

    func reject() {
        let session = session as? ReceiveSession
        clear()
        session?.reject()
    }

    private static func freeSpace() -> Int64 {
        let values = try? folder.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return values?.volumeAvailableCapacityForImportantUsage ?? .max
    }

    // MARK: Both

    func cancel() {
        let session = session
        clear()
        session?.cancel()
    }

    /// Closes the result.
    func dismiss() {
        if transfer?.isOver == true { clear() }
    }

    private func begin(_ new: Transfer, _ session: Session? = nil) -> Int? {
        if let transfer, !transfer.isOver { return nil }
        turn += 1
        self.session = session
        transfer = new
        started = nil
        UIApplication.shared.isIdleTimerDisabled = true
        return turn
    }

    private func clear() {
        turn += 1
        session = nil
        transfer = nil
        UIApplication.shared.isIdleTimerDisabled = false
    }

    private func run(_ session: Session, _ turn: Int) async {
        do {
            try await session.run()
            end(turn, nil)
        } catch {
            end(turn, .failure(error as? Failure ?? .connectionLost))
        }
    }

    private func end(_ turn: Int, _ problem: Problem?, _ saved: [URL] = []) {
        refreshReceived()
        guard turn == self.turn, transfer != nil else { return }
        session = nil
        transfer?.saved = saved
        if let problem {
            transfer?.phase = .failed
            transfer?.problem = problem
        } else {
            transfer?.phase = .done
        }
        UIApplication.shared.isIdleTimerDisabled = false
        endBackgroundTask()
        if transfer?.sending == true, shared.isEmpty { Outbox.empty() }
    }

    private func startMoving() {
        started = .now
        transfer?.phase = .moving
    }

    private func show(_ index: Int, _ bytes: Int64) {
        if started == nil { startMoving() }
        // Updates hop to the main actor one by one and can arrive out of order.
        guard let started, let shown = transfer?.bytes, bytes >= shown else { return }
        let elapsed = Date.now.timeIntervalSince(started)
        transfer?.fileIndex = index
        transfer?.bytes = bytes
        transfer?.bytesPerSecond = elapsed > 0.7 ? Int64(Double(bytes) / elapsed) : 0
    }
}

/// Joins an incoming session to its place on the screen.
@MainActor
private final class Holder {
    nonisolated init() {}
    var session: ReceiveSession?
    var turn: Int?
    var isOver = false
}

/// Lets a few progress events a second through.
private final class Throttle: @unchecked Sendable {
    private let lock = NSLock()
    private var last = Date.distantPast
    func isDue() -> Bool {
        lock.withLock {
            guard Date.now.timeIntervalSince(last) > 0.1 else { return false }
            last = .now
            return true
        }
    }
}
