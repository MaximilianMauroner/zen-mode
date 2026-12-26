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
let midnight = Calendar.current.startOfDay(for: Date())
let threshold = midnight.addingTimeInterval(-120)
let original = Visit(id: UUID(), end: midnight.addingTimeInterval(600), restMinutes: 60)
let capped = original.endingBy(threshold)
precondition(!capped.active(at: threshold))
precondition(capped.resting(at: midnight))
precondition(capped.available == midnight.addingTimeInterval(58 * 60))
precondition(!capped.resting(at: capped.available))
precondition(capped.endingBy(threshold.addingTimeInterval(30)) == capped)
let resting = Visit(id: UUID(), end: threshold.addingTimeInterval(-60), restMinutes: 60)
precondition(resting.endingBy(threshold) == resting)

// Reload ends an unmonitored visit immediately. Reopening must not restart rest.
let interrupted = original.endingBy(midnight)
precondition(interrupted.id == original.id)
precondition(interrupted.resting(at: midnight))
precondition(interrupted.available == midnight.addingTimeInterval(3600))
precondition(interrupted.endingBy(midnight.addingTimeInterval(60)) == interrupted)

print("Passed \(cases.count) visit scenarios")

#if PLAN_TESTS
// Screen Time tokens are opaque on device. The policy only needs equality and Codable.
typealias ApplicationToken = UUID
let key = UUID()
let now = Date()
var previous = Plan(rules: [Rule(id: UUID(), token: UUID(), cap: 30, maximum: 5, rest: 5)], credential: key)
var safariOnly = previous
safariOnly.rules = []
safariOnly.hideShorts = true
var verified = false
try previous.authorizeEdit(to: safariOnly, changingLock: false, now: now) {
    precondition($0 == key)
    verified = true
}
precondition(verified)
let reloaded = try JSONDecoder().decode(Plan.self, from: JSONEncoder().encode(safariOnly))
precondition(reloaded.hideShorts && !reloaded.needsDailyMonitor && reloaded.rules.isEmpty)
do {
    try previous.authorizeEdit(to: safariOnly, changingLock: false, now: now) { _ in throw LockError.passcode }
    fatalError("Incorrect passcode allowed removal")
} catch LockError.passcode {}
previous.lockedUntil = now.addingTimeInterval(60)
do {
    try previous.authorizeEdit(to: safariOnly, changingLock: false, now: now) { _ in fatalError() }
    fatalError("Time lock allowed removal")
} catch LockError.wait(_) {}
#endif
