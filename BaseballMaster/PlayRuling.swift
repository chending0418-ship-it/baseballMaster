import Foundation

/// Original scorer inputs. Keep numeric positions independent of the local roster;
/// replay resolves them against the defense on the field at this instant.
struct PlayRuling: Codable, Hashable {
    var pitchCase: String?
    var pitchRoute: [Int]?
    var pitchOrigin: Int?
    var pitchErrorPosition: Int?
    var pitchAdvances: [Int]?
    var battingCall: String?
    var battingRoute: [Int]?
    var battingError: Int?
    var battingAtThrow: [Int]?
    var thirdOut: String?
    var appealOrigin: Int?
    var appealBase: Int?
    var walkOffBases: Int?

    func supports(_ command: HistoryCommand) -> Bool {
        if let pitchCase {
            guard battingCall == nil, battingRoute == nil, battingError == nil, battingAtThrow == nil,
                  thirdOut == nil, appealOrigin == nil, appealBase == nil, walkOffBases == nil else { return false }
            switch command {
            case .pitch(.ball): return ["fourthBallWP", "fourthBallPB"].contains(pitchCase)
            case .droppedThirdStrike:
                return ["thirdStrikeWP", "thirdStrikePB", "thirdStrikeOut", "thirdStrikeThrowError",
                        "thirdStrikeCatchError", "thirdStrikeAutomatic"].contains(pitchCase)
            case .runner:
                return ["looseBallOut", "rundownBack", "rundownForward", "rundownEscape",
                        "rundownError", "defensiveIndifference"].contains(pitchCase)
            default: return false
            }
        }
        guard case .play = command, pitchRoute == nil, pitchOrigin == nil, pitchErrorPosition == nil,
              pitchAdvances == nil, battingCall != nil || thirdOut != nil || walkOffBases != nil else { return false }
        if let battingCall, !["doublePlayWide", "doublePlayDrop", "groundDoublePlay", "sacrificeError",
                             "awardAtPitch", "awardAtThrow", "awardAllAdvanced",
                             "interferencePlay", "interferenceAward"].contains(battingCall) { return false }
        if let thirdOut, !["force", "beforeFirst", "tag", "appealForce", "appealMiss", "appealEarly"].contains(thirdOut) { return false }
        return true
    }
}

extension PlayRuling {
    // Codable normally ignores unknown keys. A partially understood ruling
    // could award a run or an out the scorer did not record.
    private struct AnyKey: CodingKey {
        let stringValue: String
        var intValue: Int? { nil }
        init?(intValue: Int) { return nil }
        init?(stringValue: String) { self.stringValue = stringValue }
    }

    init(from decoder: Decoder) throws {
        let keys = try decoder.container(keyedBy: AnyKey.self)
        let invalid = DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath,
                                                        debugDescription: "补充判定不完整或版本不兼容"))
        guard keys.allKeys.allSatisfy({ CodingKeys(stringValue: $0.stringValue) != nil }) else { throw invalid }
        let values = try decoder.container(keyedBy: CodingKeys.self)
        pitchCase = try values.decodeIfPresent(String.self, forKey: .pitchCase)
        pitchRoute = try values.decodeIfPresent([Int].self, forKey: .pitchRoute)
        pitchOrigin = try values.decodeIfPresent(Int.self, forKey: .pitchOrigin)
        pitchErrorPosition = try values.decodeIfPresent(Int.self, forKey: .pitchErrorPosition)
        pitchAdvances = try values.decodeIfPresent([Int].self, forKey: .pitchAdvances)
        battingCall = try values.decodeIfPresent(String.self, forKey: .battingCall)
        battingRoute = try values.decodeIfPresent([Int].self, forKey: .battingRoute)
        battingError = try values.decodeIfPresent(Int.self, forKey: .battingError)
        battingAtThrow = try values.decodeIfPresent([Int].self, forKey: .battingAtThrow)
        thirdOut = try values.decodeIfPresent(String.self, forKey: .thirdOut)
        appealOrigin = try values.decodeIfPresent(Int.self, forKey: .appealOrigin)
        appealBase = try values.decodeIfPresent(Int.self, forKey: .appealBase)
        walkOffBases = try values.decodeIfPresent(Int.self, forKey: .walkOffBases)

        guard pitchCase == nil || pitchDecision != nil,
              battingCall == nil || battingDecision != nil,
              thirdOut == nil || thirdDecision != nil,
              [pitchRoute, battingRoute].compactMap({ $0 }).allSatisfy({ $0.count <= 50 && $0.allSatisfy((1...9).contains) }),
              [pitchErrorPosition, battingError].compactMap({ $0 }).allSatisfy((1...9).contains),
              [pitchOrigin, appealOrigin].compactMap({ $0 }).allSatisfy((0...3).contains),
              [appealBase, walkOffBases].compactMap({ $0 }).allSatisfy((1...4).contains) else { throw invalid }
        if let battingAtThrow {
            guard battingAtThrow.count == 4, battingAtThrow.allSatisfy((-1...4).contains) else { throw invalid }
        }
        if let pitchAdvances {
            guard pitchAdvances.count <= 8, pitchAdvances.count.isMultiple(of: 2) else { throw invalid }
            for i in stride(from: 0, to: pitchAdvances.count, by: 2) {
                guard (0...3).contains(pitchAdvances[i]), (1...4).contains(pitchAdvances[i + 1]) else { throw invalid }
            }
        }
    }
}
