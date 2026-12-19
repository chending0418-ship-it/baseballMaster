import Foundation
import ScoringKit

/// Single local document for the opt-in test host. The original KMP record is written
/// verbatim, so there is no second representation to merge on the next launch.
final class OfflineTrialStore {
    typealias Payload = [String: Any]
    enum Failure: Error, Equatable {
        case rejected(String)
        case invalidRecord
    }
    struct Proposal {
        fileprivate let bytes: Data
        let result: Payload
        let trace: [Payload]
        let preview: Bool
    }

    // All Kotlin calls stay in the application image. XCTest must not load its
    // own static copy of the Kotlin/Native runtime into the same process.
    static func history(_ input: String) -> String { HistoryIndex().evaluate(input: input) }
    static func route(_ input: String) -> String { ScoringRoutes().evaluate(input: input) }
    static func review(_ input: String) -> String { ScoringRoutes().reviewFallback(input: input) }
    static func restore(_ input: String) -> String { OfflineMatch().evaluate(input: input) }

    private let file: URL
    private let core = OfflineMatch()
    private static let lock = NSLock()
    private let persist: (Data, URL) throws -> Void
    private(set) var writeCount = 0

    init(file: URL, persist: @escaping (Data, URL) throws -> Void = { data, url in
        try data.write(to: url, options: [.atomic, .completeFileProtectionUnlessOpen])
    }) {
        self.file = file
        self.persist = persist
    }

    private static func encode(_ value: Payload) throws -> String {
        let bytes = try JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
        return String(decoding: bytes, as: UTF8.self)
    }

    private static func decode(_ bytes: Data) throws -> Payload {
        guard let object = try JSONSerialization.jsonObject(with: bytes) as? Payload else { throw Failure.invalidRecord }
        guard object["ok"] as? Bool == true else {
            throw Failure.rejected(object["error"] as? String ?? "UNKNOWN")
        }
        return object
    }

    private func record() throws -> String? {
        do { return try String(contentsOf: file, encoding: .utf8) }
        catch let error as CocoaError where error.code == .fileReadNoSuchFile { return nil }
    }

    func prepare(_ request: Payload, preview: Bool = false) throws -> Proposal {
        var input = request
        guard input["record"] == nil else { throw Failure.invalidRecord }
        input["record"] = try record()
        input["preview"] = preview
        let bytes = Data(core.evaluate(input: try Self.encode(input)).utf8)
        let envelope = try Self.decode(bytes)
        guard let result = envelope["result"] as? Payload, let trace = envelope["trace"] as? [Payload],
              let isPreview = envelope["preview"] as? Bool, isPreview == preview else { throw Failure.invalidRecord }
        return Proposal(bytes: bytes, result: result, trace: trace, preview: isPreview)
    }

    // A proposal may have been drawn before a write failure, role change, or
    // another local commit. Re-read both inputs under the same writer lock.
    @discardableResult
    func commit(_ proposal: Proposal, access: () throws -> Payload) throws -> Bool {
        Self.lock.lock()
        defer { Self.lock.unlock() }
        let candidate = try Self.decode(proposal.bytes)
        guard !proposal.preview, let value = candidate["record"] as? String else { throw Failure.invalidRecord }
        var payload: Payload = ["access": try access(), "candidate": candidate]
        payload["current"] = try record()
        let check = try Self.decode(Data(core.checkCommit(input: try Self.encode(payload)).utf8))
        guard let write = check["write"] as? Bool else { throw Failure.invalidRecord }
        guard write else { return false }
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try persist(Data(value.utf8), file)
        writeCount += 1
        return true
    }
}
