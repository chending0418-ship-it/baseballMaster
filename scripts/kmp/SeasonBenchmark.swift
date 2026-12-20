import Foundation
import ScoringKit

// Measure the public Swift call, including both language crossings and the JSON
// work inside the library. Fixture generation and verification are not timed.
typealias Row = [String: Any]
let sample = try JSONSerialization.jsonObject(with: Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))) as! Row
let games = sample["games"] as! [Row]
let copies: [Row] = (0..<1_000).map { index in
    var row = games[index.isMultiple(of: 2) ? 0 : 2]
    row["id"] = "fixture-\(index)"
    row["source"] = row["id"]
    return row
}
let summaryOnly = CommandLine.arguments.last != "--full"
var query: Row = ["team": "B"]
if summaryOnly { query["summaryOnly"] = true }
let request: Row = ["version": 1, "games": copies, "query": query]
let input = String(decoding: try JSONSerialization.data(withJSONObject: request), as: UTF8.self)
let engine = SeasonEngine()
var timings = [UInt64]()
var reference: String?
for index in 0..<33 {
    try autoreleasepool {
        let start = DispatchTime.now().uptimeNanoseconds
        let output = engine.evaluate(input: input)
        let micros = (DispatchTime.now().uptimeNanoseconds - start) / 1000
        if let reference {
            precondition(output == reference)
        } else {
            reference = output
            let record = try JSONSerialization.jsonObject(with: Data(output.utf8)) as! Row
            let result = record["result"] as! Row
            precondition((result["ids"] as! [String]).count == 1000)
            precondition(result["wins"] as? Int == 500 && result["runs"] as? Int == 3500)
            precondition((result["totals"] as! Row)["average"] as? String == ".250")
            let player = (result["players"] as! [Row]).first { $0["id"] as? String == "B7" }!
            precondition(player["average"] as? String == ".400" && (player["ids"] as! [String]).count == 1000)
            precondition((player["lines"] as! [Row]).count == (summaryOnly ? 0 : 1000))
        }
        if index >= 3 { timings.append(micros) }
    }
}
let ordered = timings.sorted()
let summary: Row = ["summaryOnly": summaryOnly, "games": 1000, "warmups": 3, "inputBytes": input.utf8.count,
                    "outputBytes": reference!.utf8.count, "medianUs": Double(ordered[14] + ordered[15]) / 2,
                    "p95Us": ordered[28], "measurementsUs": timings]
print("BM_BENCH " + String(decoding: try JSONSerialization.data(withJSONObject: summary), as: UTF8.self))
