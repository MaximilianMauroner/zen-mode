import DeviceActivity
import Foundation

final class Monitor: DeviceActivityMonitor {
    override func intervalDidStart(for activity: DeviceActivityName) {
        reconcile(activity)
    }

    override func intervalDidEnd(for activity: DeviceActivityName) {
        reconcile(activity)
    }

    private func reconcile(_ activity: DeviceActivityName) {
        _ = try? Plans.access { plan in
            guard activity == Plans.day(plan.revision) || plan.rules.contains(where: {
                guard let visit = $0.visit else { return false }
                return activity == Plans.stop(visit.id)
            }) else { throw PlanError.conflict }
        }
    }

    override func eventDidReachThreshold(_ event: DeviceActivityEvent.Name, activity: DeviceActivityName) {
        _ = try? Plans.access { plan in
            guard activity == Plans.day(plan.revision),
                  let i = plan.rules.firstIndex(where: { $0.event == event }) else { throw PlanError.conflict }
            let now = Date()
            plan.rules[i].blockedDay = Calendar.current.startOfDay(for: now)
            plan.rules[i].visit = plan.rules[i].visit?.endingBy(now)
        }
    }
}
