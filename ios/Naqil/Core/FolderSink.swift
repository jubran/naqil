import Foundation

/// Saves received files into a folder. A file appears there only once it is complete.
final class FolderSink: FileSink {
    private(set) var saved: [URL] = []
    private let folder: URL
    private let part: URL
    private var name = ""
    private var handle: FileHandle?

    init(folder: URL) {
        self.folder = folder
        part = FileManager.default.temporaryDirectory.appendingPathComponent("receiving-" + UUID().uuidString)
    }

    func begin(_ file: FileInfo) throws {
        name = file.name
        guard FileManager.default.createFile(atPath: part.path, contents: nil) else { throw Failure.noSpace }
        handle = try FileHandle(forWritingTo: part)
    }

    func write(_ data: Data) throws {
        do { try handle?.write(contentsOf: data) } catch { throw Failure.noSpace }
    }

    func finish() throws {
        try handle?.close()
        handle = nil
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let target = freeURL(for: name)
        try FileManager.default.moveItem(at: part, to: target)
        saved.append(target)
    }

    func abort() {
        try? handle?.close()
        handle = nil
        try? FileManager.default.removeItem(at: part)
    }

    private func freeURL(for name: String) -> URL {
        let ext = (name as NSString).pathExtension
        let stem = ext.isEmpty ? name : (name as NSString).deletingPathExtension
        var url = folder.appendingPathComponent(name)
        var number = 2
        while FileManager.default.fileExists(atPath: url.path) {
            url = folder.appendingPathComponent(ext.isEmpty ? "\(stem) (\(number))" : "\(stem) (\(number)).\(ext)")
            number += 1
        }
        return url
    }
}
