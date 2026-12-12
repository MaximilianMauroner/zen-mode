import Foundation

struct Scenario: Decodable {
    let visitMinutes, restMinutes, elapsedMs: Int
    let active, resting: Bool
}

let file = URL(fileURLWithPath: CommandLine.arguments[1])
let cases = try JSONDecoder().decode([Scenario].self, from: Data(contentsOf: file))
for item in cases {
    let stop = Date(timeIntervalSince1970: Double(item.visitMinutes * 60))
    let visit = Visit(id: UUID(), end: stop, restMinutes: item.restMinutes)
    let now = Date(timeIntervalSince1970: Double(item.elapsedMs) / 1000)
    precondition(visit.active(at: now) == item.active)
    precondition(visit.resting(at: now) == item.resting)
}
print("Passed \(cases.count) visit scenarios")
