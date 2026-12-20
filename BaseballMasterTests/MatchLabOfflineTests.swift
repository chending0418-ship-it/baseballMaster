import CryptoKit
import XCTest
@testable import BaseballMaster

@MainActor final class MatchLabOfflineTests: XCTestCase {
    typealias Payload = OfflineTrialStore.Payload

    private var area: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("OfflineLab")
    }
    private var file: URL { area.appendingPathComponent("record.json") }

    private func examples() throws -> [Payload] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: offlineLabCases) as? [Payload])
    }

    private func encode(_ value: Any) throws -> Data {
        try JSONSerialization.data(withJSONObject: value, options: [.sortedKeys, .withoutEscapingSlashes])
    }

    private func digest() throws -> String {
        SHA256.hash(data: try Data(contentsOf: file)).map { String(format: "%02x", $0) }.joined()
    }

    private func runSeries(_ sequence: [Payload], key: String) throws {
        let writer = OfflineTrialStore(file: file)
        var trace = [Payload]()
        let start = Date()
        for item in sequence {
            let name = try XCTUnwrap(item["name"] as? String)
            let request = try XCTUnwrap(item["request"] as? Payload)
            let expected = try XCTUnwrap(item["expected"] as? Payload)
            let access = try XCTUnwrap(request["access"] as? Payload)
            let proposal = try writer.prepare(request)
            let actual = Dictionary(uniqueKeysWithValues: try expected.keys.map { field in
                (field, try XCTUnwrap(proposal.result[field], "\(name) / \(field)"))
            })
            let projected = try encode(actual)
            XCTAssertEqual(projected, try encode(expected), name)
            XCTAssertEqual(proposal.trace.count, (request["steps"] as? [Payload])?.count, name)
            XCTAssertEqual(try writer.commit(proposal) { access }, name != "restored", name)
            let durable = try digest()
            XCTAssertFalse(try writer.commit(proposal) { access }, name)
            XCTAssertEqual(try digest(), durable)
            trace.append(contentsOf: proposal.trace)
            print("BM_GAME \(name) " + String(decoding: projected, as: UTF8.self))
        }
        try encode(trace).write(to: area.appendingPathComponent(key + ".json"), options: .atomic)
        let elapsed = Int(Date().timeIntervalSince(start) * 1000)
        print("BM_OFFLINE \(key) pid=\(ProcessInfo.processInfo.processIdentifier) writes=\(writer.writeCount) steps=\(trace.count) ms=\(elapsed) sha256=\(try digest())")
    }

    func testOpeningBeforeProcessRestart() throws {
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        let series = try examples()
        let end = try XCTUnwrap(series.firstIndex { $0["name"] as? String == "pitch120" })
        try runSeries(Array(series[...end]), key: "opening")
        let receipt: Payload = ["pid": ProcessInfo.processInfo.processIdentifier, "sha256": try digest()]
        try encode(receipt).write(to: area.appendingPathComponent("receipt.json"), options: .atomic)
    }

    func testReopenInAnotherProcessAndFinish() throws {
        let receipt = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: area.appendingPathComponent("receipt.json"))) as? Payload)
        XCTAssertNotEqual(receipt["pid"] as? Int32, ProcessInfo.processInfo.processIdentifier)
        XCTAssertEqual(receipt["sha256"] as? String, try digest())
        let series = try examples()
        let begin = try XCTUnwrap(series.firstIndex { $0["name"] as? String == "restored" })
        try runSeries(Array(series[begin...]), key: "continuation")
    }

    func testRefusedAndFailedWritesPreserveCommittedBytes() throws {
        let independent = area.appendingPathComponent("faults.json")
        let writer = OfflineTrialStore(file: independent)
        let series = try examples()
        var first = try XCTUnwrap(series[0]["request"] as? Payload)
        let second = try XCTUnwrap(series[1]["request"] as? Payload)
        let access = try XCTUnwrap(first["access"] as? Payload)
        var disabled = access
        disabled["allowNew"] = false
        first["access"] = disabled
        XCTAssertThrowsError(try writer.prepare(first)) { error in
            XCTAssertEqual(error as? OfflineTrialStore.Failure, .rejected("NEW_DISABLED"))
        }
        first["access"] = access
        let opening = try writer.prepare(first)
        XCTAssertTrue(try writer.commit(opening) { access })
        let saved = try Data(contentsOf: independent)
        let preview = try writer.prepare(second, preview: true)
        XCTAssertThrowsError(try writer.commit(preview) { access })
        let prior = try writer.prepare(second)
        var revoked = access
        revoked["canWrite"] = false
        var moved = access
        moved["epoch"] = (try XCTUnwrap(access["epoch"] as? Int)) + 1
        for permissions in [revoked, moved] {
            XCTAssertThrowsError(try writer.commit(prior) { permissions }) { error in
                XCTAssertEqual(error as? OfflineTrialStore.Failure, .rejected("ACCESS_DENIED"))
            }
        }
        let broken = OfflineTrialStore(file: independent) { _, _ in throw CocoaError(.fileWriteOutOfSpace) }
        XCTAssertThrowsError(try broken.commit(prior) { access }) { error in
            XCTAssertEqual((error as? CocoaError)?.code, .fileWriteOutOfSpace)
        }
        XCTAssertEqual(broken.writeCount, 0)
        XCTAssertEqual(try Data(contentsOf: independent), saved)
        let restarted = OfflineTrialStore(file: independent)
        XCTAssertTrue(try restarted.commit(prior) { disabled })
        let advanced = try Data(contentsOf: independent)
        XCTAssertNotEqual(advanced, saved)
        XCTAssertFalse(try writer.commit(prior) { access })
        XCTAssertThrowsError(try writer.commit(opening) { access })
        XCTAssertEqual(try Data(contentsOf: independent), advanced)
        let corrupt = Data("damaged".utf8)
        try corrupt.write(to: independent, options: .atomic)
        XCTAssertThrowsError(try restarted.prepare(second))
        XCTAssertEqual(try Data(contentsOf: independent), corrupt)
        print("BM_GUARDS newDisabled preview revoked epoch diskFull retry duplicate stale damaged=passed")
    }
}

extension MatchLabOfflineTests {
    func testOfflineRoutesAndPreservedOriginalAfterFinal() throws {
        let saved = try String(contentsOf: file, encoding: .utf8)
        let series = try examples()
        let final = try XCTUnwrap(series.last)
        let last = try XCTUnwrap(final["request"] as? Payload)
        let expected = try XCTUnwrap(final["expected"] as? Payload)
        let id = try XCTUnwrap(last["gameID"] as? String)
        func text(_ input: Payload) throws -> String { String(decoding: try encode(input), as: UTF8.self) }
        func parse(_ returned: String) throws -> Payload {
            try XCTUnwrap(JSONSerialization.jsonObject(with: Data(returned.utf8)) as? Payload)
        }
        func route(_ source: String, fresh: Bool = false, record: String? = nil, reader: Int = 1,
                   switches: Payload = [:], writable: Bool = true) throws -> Payload {
            var input: Payload = ["version": 1, "source": source, "gameID": id, "new": fresh,
                                  "canWrite": writable, "switches": switches, "reader": reader]
            input["record"] = record
            return try parse(OfflineTrialStore.route(text(input)))
        }
        let trial: Payload = ["localTrial": true, "statistics": true, "shadow": true, "imports": true, "shared": true]
        XCTAssertEqual(try route("local", fresh: true)["writer"] as? String, "native")
        XCTAssertEqual(try route("local", fresh: true, switches: trial)["writer"] as? String, "kmp-local")
        let previous = try route("local", switches: trial)
        XCTAssertEqual(previous["writer"] as? String, "native")
        XCTAssertEqual(previous["statistics"] as? Bool, true)
        XCTAssertEqual(previous["shadow"] as? Bool, true)
        for source in ["apple", "android", "shared", "assignment"] {
            let result = try route(source, switches: trial)
            XCTAssertEqual(result["writer"] as? String, "native")
            XCTAssertEqual(result["shadow"] as? Bool, false)
            XCTAssertEqual(result["blocked"] as? [String], ["imports", "shared"])
        }
        XCTAssertEqual(try route("unknown", switches: trial)["writer"] as? String, "protected")
        XCTAssertEqual(try route("local", switches: trial, writable: false)["writer"] as? String, "protected")
        XCTAssertEqual(try route("local", record: saved)["writer"] as? String, "kmp-local")
        XCTAssertEqual(try route("local", record: saved, reader: 0)["writer"] as? String, "protected")
        XCTAssertEqual(try route("shared", record: saved)["writer"] as? String, "protected")
        XCTAssertEqual(try route("local", record: "damaged")["writer"] as? String, "protected")
        var resume = last
        resume["revision"] = expected["revision"]
        resume["record"] = saved
        resume["steps"] = [Payload]()
        resume["includeState"] = true
        let replayed = try parse(OfflineTrialStore.restore(text(resume)))
        XCTAssertEqual(replayed["ok"] as? Bool, true)
        var state = try XCTUnwrap(replayed["state"] as? Payload)
        func review(_ confirmed: Bool) throws -> Payload {
            let input: Payload = ["version": 1, "record": saved, "gameID": id, "confirmed": confirmed, "candidate": state]
            return try parse(OfflineTrialStore.review(text(input)))
        }
        XCTAssertEqual(try review(false)["eligible"] as? Bool, false)
        // A self-replay is a positive control for the checker, never evidence of
        // native conversion. The independent native comparison runs separately.
        XCTAssertEqual(try review(true)["eligible"] as? Bool, true)
        state["id"] = "different-game"
        let rejected = try review(true)
        XCTAssertEqual(rejected["eligible"] as? Bool, false)
        XCTAssertEqual(rejected["preserveOriginal"] as? Bool, true)
        XCTAssertEqual(try String(contentsOf: file, encoding: .utf8), saved)
        print("BM_ROUTE default=native new=kmp-local restored=kmp-local incompatible=protected alteredFallback=blocked")
    }
}
