import Foundation
#if canImport(Glibc)
import Glibc
private let streamType = Int32(SOCK_STREAM.rawValue)
private let systemSend = Glibc.send
private let systemListen = Glibc.listen
#else
import Darwin
private let streamType = SOCK_STREAM
private let systemSend = Darwin.send
private let systemListen = Darwin.listen
#endif

/// A plain socket, for tests only. The app uses Network.framework.
final class SocketStream: ByteStream, @unchecked Sendable {
    private let socket: Int32
    private let reads = DispatchQueue(label: "reads")
    private let writes = DispatchQueue(label: "writes")
    init(_ socket: Int32) { self.socket = socket }

    func read(_ count: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { done in
            reads.async { [socket] in
                var data = Data(count: count)
                var at = 0
                while at < count {
                    let got = data.withUnsafeMutableBytes { recv(socket, $0.baseAddress! + at, count - at, 0) }
                    guard got > 0 else { return done.resume(throwing: Failure.connectionLost) }
                    at += got
                }
                done.resume(returning: data)
            }
        }
    }

    func write(_ data: Data) async throws {
        try await withCheckedThrowingContinuation { (done: CheckedContinuation<Void, Error>) in
            writes.async { [socket] in
                var at = 0
                while at < data.count {
                    let put = data.withUnsafeBytes { systemSend(socket, $0.baseAddress! + at, data.count - at, 0) }
                    guard put > 0 else { return done.resume(throwing: Failure.connectionLost) }
                    at += put
                }
                done.resume()
            }
        }
    }

    func close() { shutdown(socket, Int32(SHUT_RDWR)) }
}

private func openSocket(port: UInt16, listen: Bool) -> Int32 {
    let fd = socket(AF_INET, streamType, 0)
    var yes: Int32 = 1
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, 4)
    var address = sockaddr_in()
    address.sin_family = sa_family_t(AF_INET)
    address.sin_port = port.bigEndian
    address.sin_addr.s_addr = inet_addr("127.0.0.1")
    let size = socklen_t(MemoryLayout<sockaddr_in>.size)
    let result = withUnsafePointer(to: &address) {
        $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { listen ? bind(fd, $0, size) : connect(fd, $0, size) }
    }
    guard result == 0 else { fatalError("socket: \(errno)") }
    guard listen else { return fd }
    _ = systemListen(fd, 1)
    return accept(fd, nil, nil)
}

final class Box<T>: @unchecked Sendable { var value: T?; }

// `receive <port> <folder> <accept|reject|cancel>` or `send <port> <ok|cancel> <file>…`. Used by scripts/interop.sh.
signal(SIGPIPE, SIG_IGN)
setvbuf(stdout, nil, _IOLBF, 0)
let arguments = Array(CommandLine.arguments.dropFirst())
let port = UInt16(arguments[1])!
let mode = arguments[0] == "receive" ? arguments[3] : arguments[2]
do {
    if arguments[0] == "receive" {
        let box = Box<ReceiveSession>()
        let session = ReceiveSession(stream: SocketStream(openSocket(port: port, listen: true)), sink: FolderSink(folder: URL(fileURLWithPath: arguments[2]))) { event in
            switch event {
            case .offer(let offer, let code):
                print("code \(code)")
                print("offer \(offer.device) \(offer.platform) \(offer.files.count) \(offer.totalSize)")
                if mode == "reject" { box.value?.reject() } else { box.value?.accept() }
            case .progress(_, let bytes):
                if mode == "cancel", bytes > 3_000_000 { box.value?.cancel() }
            }
        }
        box.value = session
        try await session.run()
    } else {
        let files = arguments.dropFirst(3).map { path -> OutgoingFile in
            let url = URL(fileURLWithPath: path)
            let size = try! FileManager.default.attributesOfItem(atPath: path)[.size] as! NSNumber
            return OutgoingFile(name: url.lastPathComponent, size: size.int64Value, url: url)
        }
        let box = Box<SendSession>()
        let session = SendSession(stream: SocketStream(openSocket(port: port, listen: false)), device: "آيفون", files: files) { event in
            switch event {
            case .code(let code): print("code \(code)")
            case .accepted: print("accepted")
            case .progress(_, let bytes):
                if mode == "cancel", bytes > 3_000_000 { box.value?.cancel() }
            }
        }
        box.value = session
        try await session.run()
    }
    print("result OK")
} catch {
    print("result \(error)")
}
