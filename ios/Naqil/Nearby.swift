import Foundation
import Network
import Observation

struct Peer: Identifiable, Equatable {
    let name: PeerName
    let endpoint: NWEndpoint
    var id: String { name.id }
}

/// Finds nearby devices, shows this one to them and takes their connections.
@MainActor
@Observable
final class Nearby {
    private(set) var peers: [Peer] = []
    /// What to type on the other device when it does not find this one.
    private(set) var address: String?
    /// The person refused the local network permission.
    private(set) var isDenied = false

    @ObservationIgnored var onConnection: ((NWConnection) -> Void)?
    @ObservationIgnored private var listener: NWListener?
    @ObservationIgnored private var browser: NWBrowser?
    @ObservationIgnored private var monitor: NWPathMonitor?
    @ObservationIgnored private var myself: PeerName?
    @ObservationIgnored private var port = PeerName.defaultPort

    func start(as myself: PeerName) {
        guard browser == nil else { return }
        self.myself = myself
        listen(on: NWEndpoint.Port(rawValue: PeerName.defaultPort) ?? .any)
        browse()

        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] _ in
            Task { @MainActor in self?.refreshAddress() }
        }
        monitor.start(queue: .main)
        self.monitor = monitor
        refreshAddress()
    }

    func stop() {
        listener?.cancel()
        listener = nil
        browser?.cancel()
        browser = nil
        monitor?.cancel()
        monitor = nil
        peers = []
    }

    private func listen(on wanted: NWEndpoint.Port) {
        guard let myself else { return }
        let parameters = Self.parameters()
        parameters.allowLocalEndpointReuse = true
        guard let listener = try? NWListener(using: parameters, on: wanted) else { return }
        listener.service = NWListener.Service(name: myself.encoded, type: PeerName.serviceType)
        listener.newConnectionHandler = { [weak self] connection in
            Task { @MainActor in
                if let self, let onConnection = self.onConnection { onConnection(connection) } else { connection.cancel() }
            }
        }
        listener.stateUpdateHandler = { [weak self, weak listener] state in
            Task { @MainActor in
                guard let self, let listener, self.listener === listener else { return }
                switch state {
                case .ready:
                    self.port = listener.port?.rawValue ?? PeerName.defaultPort
                    self.refreshAddress()
                case .failed:
                    listener.cancel()
                    self.listener = nil
                    // The usual port is taken: any other works, the address then shows it.
                    if wanted != .any { self.listen(on: .any) }
                default: break
                }
            }
        }
        self.listener = listener
        listener.start(queue: .main)
    }

    private func browse() {
        let browser = NWBrowser(for: .bonjour(type: PeerName.serviceType, domain: nil), using: Self.parameters())
        browser.browseResultsChangedHandler = { [weak self] results, _ in
            Task { @MainActor in self?.show(results) }
        }
        browser.stateUpdateHandler = { [weak self, weak browser] state in
            Task { @MainActor in
                guard let self, let browser, self.browser === browser else { return }
                switch state {
                case .ready: self.isDenied = false
                case .waiting(let error), .failed(let error):
                    // kDNSServiceErr_PolicyDenied
                    if case .dns(let code) = error, code == -65570 { self.isDenied = true }
                default: break
                }
            }
        }
        self.browser = browser
        browser.start(queue: .main)
    }

    private func show(_ results: Set<NWBrowser.Result>) {
        var found: [String: Peer] = [:]
        for result in results {
            guard case .service(let raw, _, _, _) = result.endpoint, let name = PeerName(encoded: raw), name.id != myself?.id else { continue }
            found[name.id] = Peer(name: name, endpoint: result.endpoint)
        }
        peers = found.values.sorted { ($0.name.name, $0.id) < ($1.name.name, $1.id) }
    }

    private func refreshAddress() {
        guard let own = Self.localAddress() else { address = nil; return }
        address = port == PeerName.defaultPort ? own : "\(own):\(port)"
    }

    nonisolated static func parameters() -> NWParameters {
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.connectionTimeout = 8
        let parameters = NWParameters(tls: nil, tcp: tcp)
        parameters.includePeerToPeer = false
        parameters.prohibitedInterfaceTypes = [.cellular]
        return parameters
    }

    /// `192.168.1.5` or `192.168.1.5:50000`.
    nonisolated static func endpoint(address: String) -> NWEndpoint? {
        let parts = address.trimmingCharacters(in: .whitespacesAndNewlines).components(separatedBy: ":")
        guard parts.count <= 2, parts[0].components(separatedBy: ".").count == 4, let host = IPv4Address(parts[0]) else { return nil }
        guard let number = parts.count == 2 ? UInt16(parts[1]) : PeerName.defaultPort, number > 0,
              let port = NWEndpoint.Port(rawValue: number) else { return nil }
        return .hostPort(host: .ipv4(host), port: port)
    }

    /// The Wi-Fi address, or the hotspot's when this phone is the hotspot.
    private static func localAddress() -> String? {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0 else { return nil }
        defer { freeifaddrs(list) }
        var found: [String: String] = [:]
        var next = list
        while let entry = next {
            next = entry.pointee.ifa_next
            guard let socketAddress = entry.pointee.ifa_addr, socketAddress.pointee.sa_family == UInt8(AF_INET) else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(socketAddress, socklen_t(socketAddress.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            found[String(cString: entry.pointee.ifa_name)] = String(cString: host)
        }
        return found["en0"] ?? found["bridge100"]
    }
}

/// The app's sockets, on Network.framework.
final class ConnectionStream: ByteStream, @unchecked Sendable {
    private let connection: NWConnection
    init(_ connection: NWConnection) { self.connection = connection }

    /// Waits until the connection is up.
    func open() async throws {
        let once = Once()
        try await withCheckedThrowingContinuation { (done: CheckedContinuation<Void, Error>) in
            connection.stateUpdateHandler = { [connection] state in
                switch state {
                case .ready: once.run { done.resume() }
                case .failed, .cancelled: once.run { done.resume(throwing: Failure.connectionLost) }
                case .waiting: connection.cancel()
                default: break
                }
            }
            connection.start(queue: .global(qos: .userInitiated))
            DispatchQueue.global().asyncAfter(deadline: .now() + 10) { [connection] in
                once.run {
                    connection.cancel()
                    done.resume(throwing: Failure.connectionLost)
                }
            }
        }
    }

    func read(_ count: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { done in
            connection.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, _ in
                if let data, data.count == count { done.resume(returning: data) } else { done.resume(throwing: Failure.connectionLost) }
            }
        }
    }

    func write(_ data: Data) async throws {
        try await withCheckedThrowingContinuation { (done: CheckedContinuation<Void, Error>) in
            connection.send(content: data, completion: .contentProcessed { error in
                if error == nil { done.resume() } else { done.resume(throwing: Failure.connectionLost) }
            })
        }
    }

    func close() { connection.cancel() }
}

private final class Once: @unchecked Sendable {
    private let lock = NSLock()
    private var ran = false
    func run(_ block: () -> Void) {
        let first = lock.withLock { () -> Bool in
            defer { ran = true }
            return !ran
        }
        if first { block() }
    }
}
