import CoreTransferable
import Foundation
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

/// Copies of the files to send. A copy stays readable for the whole transfer; on the phone's own storage it takes no extra space.
enum Outbox {
    private static let folder = FileManager.default.temporaryDirectory.appendingPathComponent("outbox")

    static func empty() { try? FileManager.default.removeItem(at: folder) }

    /// Nil when the file cannot be read. Folders are skipped the same way.
    static func add(_ url: URL) async -> OutgoingFile? {
        await Task.detached(priority: .userInitiated) { try? copy(url) }.value
    }

    static func add(_ urls: [URL]) async -> [OutgoingFile]? {
        var files: [OutgoingFile] = []
        for url in urls {
            guard let file = await add(url) else { return nil }
            files.append(file)
        }
        return files
    }

    static func add(_ items: [PhotosPickerItem]) async -> [OutgoingFile]? {
        var files: [OutgoingFile] = []
        for item in items {
            guard let picked = try? await item.loadTransferable(type: PickedMedia.self) else { return nil }
            files.append(picked.file)
        }
        return files
    }

    fileprivate static func copy(_ url: URL) throws -> OutgoingFile {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        // Each file has its own folder, so equal names do not clash.
        let place = folder.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: place, withIntermediateDirectories: true)
        let target = place.appendingPathComponent(url.lastPathComponent)

        var coordinationError: NSError?
        var result: Result<Void, Error> = .failure(CocoaError(.fileReadUnknown))
        // Downloads the file first when it is only in iCloud.
        NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &coordinationError) { source in
            result = Result { try FileManager.default.copyItem(at: source, to: target) }
        }
        if let coordinationError { throw coordinationError }
        try result.get()

        let values = try target.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
        guard values.isRegularFile == true, let size = values.fileSize else { throw CocoaError(.fileReadUnknown) }
        return OutgoingFile(name: url.lastPathComponent, size: Int64(size), url: target)
    }
}

/// A photo or video as a file, never loaded whole into memory.
private struct PickedMedia: Transferable {
    let file: OutgoingFile

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .movie) { PickedMedia(file: try Outbox.copy($0.file)) }
        FileRepresentation(importedContentType: .image) { PickedMedia(file: try Outbox.copy($0.file)) }
    }
}
