import Foundation
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif

/// Same names as the Android app's `Failure`. See PROTOCOL.md.
enum Failure: String, Error {
    case connectionLost, incompatible, tampered, rejected, busy, cancelledByPeer, cancelled, fileChanged, noSpace, timeout
}

/// A connected socket. Writes keep the order in which they were called.
protocol ByteStream: AnyObject, Sendable {
    /// Returns exactly `count` bytes or throws.
    func read(_ count: Int) async throws -> Data
    func write(_ data: Data) async throws
    func close()
}

enum FrameKind: UInt8 { case json = 1, data = 2 }

struct Frame {
    let kind: FrameKind
    let body: Data
}

/// An encrypted, ordered stream of frames. Any task may send, one task receives.
final class SecureChannel: @unchecked Sendable {
    /// The six digits both people compare.
    let code: String

    private let stream: ByteStream
    private let writer: FrameWriter
    private let receiveKey: SymmetricKey
    private var received: UInt64 = 0

    private static let header = Data("NAQL".utf8) + [1]
    private static let publicKeySize = 65
    static let maxFrame = 1 << 20

    private init(stream: ByteStream, sendKey: SymmetricKey, receiveKey: SymmetricKey, code: String) {
        self.stream = stream
        self.receiveKey = receiveKey
        self.code = code
        writer = FrameWriter(stream: stream, key: sendKey)
    }

    static func asSender(_ stream: ByteStream) async throws -> SecureChannel {
        let own = P256.KeyAgreement.PrivateKey()
        let ownKey = own.publicKey.x963Representation
        try await stream.write(header + Data(SHA256.hash(data: ownKey)))
        try await readHeader(stream)
        let peerKey = try await stream.read(publicKeySize)
        let keys = try Keys(own: own, peer: peerKey, sender: ownKey, receiver: peerKey)
        try await stream.write(ownKey)
        return SecureChannel(stream: stream, sendKey: keys.senderToReceiver, receiveKey: keys.receiverToSender, code: keys.code)
    }

    static func asReceiver(_ stream: ByteStream) async throws -> SecureChannel {
        try await readHeader(stream)
        let commitment = try await stream.read(32)
        let own = P256.KeyAgreement.PrivateKey()
        let ownKey = own.publicKey.x963Representation
        try await stream.write(header + ownKey)
        let peerKey = try await stream.read(publicKeySize)
        guard Data(SHA256.hash(data: peerKey)) == commitment else { throw Failure.tampered }
        let keys = try Keys(own: own, peer: peerKey, sender: peerKey, receiver: ownKey)
        return SecureChannel(stream: stream, sendKey: keys.receiverToSender, receiveKey: keys.senderToReceiver, code: keys.code)
    }

    private static func readHeader(_ stream: ByteStream) async throws {
        guard try await stream.read(header.count) == header else { throw Failure.incompatible }
    }

    func send(_ kind: FrameKind, _ body: Data) async throws {
        try await writer.send(kind, body)
    }

    func receive() async throws -> Frame {
        let size = try await stream.read(4).reduce(0) { $0 << 8 | Int($1) }
        guard size >= 17, size <= Self.maxFrame else { throw Failure.tampered }
        let frame = try await stream.read(size)
        let nonce = try AES.GCM.Nonce(counter: received)
        received += 1
        guard let box = try? AES.GCM.SealedBox(nonce: nonce, ciphertext: frame.dropLast(16), tag: frame.suffix(16)),
              let plain = try? AES.GCM.open(box, using: receiveKey),
              let kind = plain.first.flatMap(FrameKind.init(rawValue:)) else { throw Failure.tampered }
        return Frame(kind: kind, body: plain.dropFirst())
    }

    private struct Keys {
        let senderToReceiver: SymmetricKey
        let receiverToSender: SymmetricKey
        let code: String

        init(own: P256.KeyAgreement.PrivateKey, peer: Data, sender: Data, receiver: Data) throws {
            guard let peerKey = try? P256.KeyAgreement.PublicKey(x963Representation: peer),
                  let secret = try? own.sharedSecretFromKeyAgreement(with: peerKey) else { throw Failure.tampered }
            let salt = Data(SHA256.hash(data: sender + receiver))
            func derive(_ info: String, _ size: Int) -> SymmetricKey {
                secret.hkdfDerivedSymmetricKey(using: SHA256.self, salt: salt, sharedInfo: Data(info.utf8), outputByteCount: size)
            }
            senderToReceiver = derive("naqil s2r", 32)
            receiverToSender = derive("naqil r2s", 32)
            let number = derive("naqil code", 4).withUnsafeBytes { $0.reduce(UInt32(0)) { $0 << 8 | UInt32($1) } }
            let digits = String(number % 1_000_000)
            code = String(repeating: "0", count: 6 - digits.count) + digits
        }
    }
}

/// Seals and writes one frame at a time, so that counters reach the wire in order.
private actor FrameWriter {
    private let stream: ByteStream
    private let key: SymmetricKey
    private var sent: UInt64 = 0
    private var last: Task<Void, Error>?

    init(stream: ByteStream, key: SymmetricKey) {
        self.stream = stream
        self.key = key
    }

    func send(_ kind: FrameKind, _ body: Data) async throws {
        let nonce = try AES.GCM.Nonce(counter: sent)
        sent += 1
        let box = try AES.GCM.seal(Data([kind.rawValue]) + body, using: key, nonce: nonce)
        let size = UInt32(box.ciphertext.count + box.tag.count)
        var frame = Data(capacity: 4 + Int(size))
        withUnsafeBytes(of: size.bigEndian) { frame.append(contentsOf: $0) }
        frame.append(box.ciphertext)
        frame.append(box.tag)

        let previous = last
        let stream = stream
        let bytes = frame
        let write = Task {
            try await previous?.value
            try await stream.write(bytes)
        }
        last = write
        try await write.value
    }
}

private extension AES.GCM.Nonce {
    init(counter: UInt64) throws {
        var bytes = Data(count: 4)
        Swift.withUnsafeBytes(of: counter.bigEndian) { bytes.append(contentsOf: $0) }
        try self.init(data: bytes)
    }
}
