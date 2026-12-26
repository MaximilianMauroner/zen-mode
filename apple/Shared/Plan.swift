import Foundation
#if !PLAN_TESTS
import FamilyControls
import ManagedSettings
import DeviceActivity

extension AuthorizationStatus {
    var allowsVisits: Bool {
        if #available(iOS 26.4, *), self == .approvedWithDataAccess { return true }
        return self == .approved
    }
}

#endif

struct Rule: Codable, Identifiable {
    let id: UUID
    let token: ApplicationToken
    var cap: Int
    var maximum: Int
    var rest: Int
    var blockedDay: Date?
    var visit: Visit?

    #if !PLAN_TESTS
    var event: DeviceActivityEvent.Name { .init(id.uuidString) }
    #endif
    func capped(_ now: Date) -> Bool {
        guard let day = blockedDay else { return false }
        return Calendar.current.isDate(day, inSameDayAs: now)
    }

    var choices: [Int] {
        let longest = min(cap, maximum)
        return Array(Set([1, max(1, longest / 2), longest])).sorted()
    }
}

struct Plan: Codable {
    var version = 1
    var revision = UUID()
    var rules: [Rule] = []
    var parent = false
    var lockedUntil: Date?
    var credential: UUID?
    var hideShorts = false

    var needsDailyMonitor: Bool { !rules.isEmpty }

    func authorizeEdit(to next: Plan, changingLock: Bool, now: Date, verify: (UUID) throws -> Void) throws {
        let weaker = rules.contains { old in
            guard let rule = next.rules.first(where: { $0.token == old.token }) else { return true }
            return old.cap < rule.cap || old.maximum < rule.maximum || old.rest > rule.rest
        }
        if parent || weaker || parent != next.parent || changingLock || (hideShorts && !next.hideShorts) {
            if let until = lockedUntil, until > now { throw LockError.wait(until) }
            if let key = credential { try verify(key) }
        }
    }

    #if !PLAN_TESTS
    func apply(at now: Date) {
        let blocked = rules.filter { $0.capped(now) || $0.visit?.active(at: now) != true }
        ManagedSettingsStore().shield.applications = blocked.isEmpty ? nil : Set(blocked.map(\.token))
    }
    #endif
}

enum LockError: LocalizedError {
    case wait(Date), passcode, mismatch
    var errorDescription: String? {
        switch self {
        case .wait(let date): "Settings are locked until " + date.formatted()
        case .passcode: "Incorrect passcode."
        case .mismatch: "Enter the same passcode twice, using at least six characters."
        }
    }
}

#if !PLAN_TESTS
enum PlanError: LocalizedError {
    case storage, conflict, unavailable, authorization
    var errorDescription: String? {
        switch self {
        case .storage: "Zen Mode could not read shared settings. Check the App Group and signing."
        case .conflict: "Settings changed. Review them and try again."
        case .unavailable: "This app is unavailable. Check today's limit and rest time."
        case .authorization: "Allow Screen Time access on this device first."
        }
    }
}

enum Plans {
    static let group = "group.com.lab4code.zenmode"

    static func read() throws -> Plan { try access(write: false) { _ in } }

    @discardableResult
    static func access(write: Bool = true, _ change: (inout Plan) throws -> Void) throws -> Plan {
        guard let root = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)
        else { throw PlanError.storage }
        let fd = open(root.appendingPathComponent("plan.lock").path, O_CREAT | O_RDWR, 0o600)
        guard fd >= 0 else { throw PlanError.storage }
        defer { close(fd) }
        guard flock(fd, LOCK_EX) == 0 else { throw PlanError.storage }
        defer { flock(fd, LOCK_UN) }
        let url = root.appendingPathComponent("plan.json")
        var plan = FileManager.default.fileExists(atPath: url.path)
            ? try JSONDecoder().decode(Plan.self, from: Data(contentsOf: url)) : Plan()
        guard plan.version == 1 else { throw PlanError.storage }
        try change(&plan)
        if write {
            try JSONEncoder().encode(plan).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            plan.apply(at: Date())
        }
        return plan
    }

    static func day(_ revision: UUID) -> DeviceActivityName { .init("day-" + revision.uuidString) }
    static func stop(_ id: UUID) -> DeviceActivityName { .init("stop-" + id.uuidString) }

    static func arm(_ plan: Plan) throws {
        let events = Dictionary(uniqueKeysWithValues: plan.rules.map {
            ($0.event, DeviceActivityEvent(applications: [$0.token], threshold: DateComponents(minute: $0.cap), includesPastActivity: true))
        })
        let schedule = DeviceActivitySchedule(intervalStart: DateComponents(hour: 0, minute: 0),
            intervalEnd: DateComponents(hour: 23, minute: 59, second: 59), repeats: true)
        try DeviceActivityCenter().startMonitoring(day(plan.revision), during: schedule, events: events)
    }

    static func start(_ id: UUID, minutes: Int) throws -> Plan {
        guard AuthorizationCenter.shared.authorizationStatus.allowsVisits else { throw PlanError.authorization }
        let center = DeviceActivityCenter()
        let grant = UUID()
        do {
            return try access { plan in
                guard AuthorizationCenter.shared.authorizationStatus.allowsVisits else { throw PlanError.authorization }
                let now = Date()
                guard let rule = plan.rules.firstIndex(where: { $0.id == id }),
                      plan.rules[rule].choices.contains(minutes),
                      !plan.rules[rule].capped(now),
                      (plan.rules[rule].visit?.available ?? .distantPast) <= now,
                      center.activities.contains(day(plan.revision)) else { throw PlanError.unavailable }
                let end = now.addingTimeInterval(Double(minutes * 60))
                // The stop is the start of a one-shot interval. Its length is independent of the visit.
                let fields: Set<Calendar.Component> = [.year, .month, .day, .hour, .minute, .second]
                let schedule = DeviceActivitySchedule(
                    intervalStart: Calendar.current.dateComponents(fields, from: end),
                    intervalEnd: Calendar.current.dateComponents(fields, from: end.addingTimeInterval(960)),
                    repeats: false)
                try center.startMonitoring(stop(grant), during: schedule)
                plan.rules[rule].visit = Visit(id: grant, end: end, restMinutes: plan.rules[rule].rest)
            }
        } catch {
            center.stopMonitoring([stop(grant)])
            throw error
        }
    }
}
#endif
