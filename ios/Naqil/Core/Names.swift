import Foundation

private let bidiControls = Set("\u{200E}\u{200F}\u{202A}\u{202B}\u{202C}\u{202D}\u{202E}\u{2066}\u{2067}\u{2068}\u{2069}".unicodeScalars)

private func isHarmless(_ scalar: Unicode.Scalar) -> Bool {
    scalar.properties.generalCategory != .control && !bidiControls.contains(scalar)
}

/// Keeps a name from another device from leaving the folder, hiding itself or breaking the screen.
func safeFileName(_ raw: String) -> String {
    let last = raw.replacingOccurrences(of: "\\", with: "/").components(separatedBy: "/").last ?? ""
    var scalars = String.UnicodeScalarView()
    scalars.append(contentsOf: last.unicodeScalars.filter { isHarmless($0) && !":*?\"<>|".unicodeScalars.contains($0) })
    var base = String(scalars).trimmingCharacters(in: .whitespacesAndNewlines)
    base = String(base.drop { $0 == "." }).trimmingCharacters(in: .whitespacesAndNewlines)
    if base.isEmpty { return "file" }
    if base.utf8.count <= 200 { return base }
    let ending = (base as NSString).pathExtension
    let ext = ending.isEmpty || ending.count > 12 ? "" : "." + ending
    return cut(String(base.dropLast(ext.count)), toBytes: 200 - ext.utf8.count) + ext
}

func cleanLabel(_ raw: String) -> String {
    var scalars = String.UnicodeScalarView()
    scalars.append(contentsOf: raw.unicodeScalars.filter { isHarmless($0) && $0 != "~" })
    return cut(String(scalars).trimmingCharacters(in: .whitespacesAndNewlines), toBytes: 48).trimmingCharacters(in: .whitespacesAndNewlines)
}

private func cut(_ text: String, toBytes limit: Int) -> String {
    var result = ""
    var used = 0
    for character in text {
        used += character.utf8.count
        if used > limit { break }
        result.append(character)
    }
    return result
}

/// What a device advertises on the network: `<name>~<id>~<i|a>`.
struct PeerName: Hashable, Sendable {
    static let serviceType = "_naqil._tcp"
    static let defaultPort: UInt16 = 47821

    var name: String
    var id: String
    var platform: Character

    var encoded: String { "\(cleanLabel(name))~\(id)~\(platform)" }

    init(name: String, id: String, platform: Character) {
        self.name = name
        self.id = id
        self.platform = platform
    }

    init?(encoded raw: String) {
        let parts = raw.components(separatedBy: "~")
        guard parts.count == 3, !parts[1].isEmpty else { return nil }
        name = parts[0].trimmingCharacters(in: .whitespaces).isEmpty ? "؟" : parts[0]
        id = parts[1]
        // The system adds " (2)" to the end when a name is taken.
        platform = parts[2].first ?? "?"
    }
}
