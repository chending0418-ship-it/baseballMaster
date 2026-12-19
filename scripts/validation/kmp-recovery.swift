import Foundation
import ScoringKit

// Run on a disposable simulator with copies of the synthetic host records.
@main
struct RecoveryReader {
    typealias Payload = [String: Any]

    // Exercise the same atomic Swift document writer as the XCTest host, once
    // per action, with a fresh process on the other side of the 120-pitch stop.
    static func record(_ bytes: Data) throws {
        let input = try JSONSerialization.jsonObject(with: bytes) as! Payload
        let operations = input["requests"] as! [Payload]
        let store = OfflineTrialStore(file: URL(fileURLWithPath: input["path"] as! String))
        var notifications = [Payload]()
        for request in operations {
            let access = request["access"] as! Payload
            let proposal = try store.prepare(request)
            let changed = try store.commit(proposal) { access }
            // A restored document contains no new commands, so it stays silent.
            precondition(changed == (proposal.trace.count == 1))
            if changed {
                notifications.append(proposal.trace[0])
                let repeated = try store.commit(proposal) { access }
                precondition(!repeated)
            }
        }
        let receipt: Payload = ["writes": store.writeCount, "notifications": notifications,
                                "pid": ProcessInfo.processInfo.processIdentifier]
        print(String(decoding: try JSONSerialization.data(withJSONObject: receipt), as: UTF8.self))
    }

    static func main() throws {
        let input = try String(contentsOfFile: CommandLine.arguments[1], encoding: .utf8)
        for request in input.split(separator: "\n") {
            let payload = String(request.dropFirst())
            switch request.first {
            case "R": print(ScoringRoutes().evaluate(input: payload))
            case "E": print(OfflineMatch().evaluate(input: payload))
            case "C": print(OfflineMatch().checkCommit(input: payload))
            case "P": try record(Data(payload.utf8))
            default: fatalError("Unknown probe")
            }
        }
    }
}
