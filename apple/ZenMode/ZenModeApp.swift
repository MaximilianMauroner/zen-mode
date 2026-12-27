import SwiftUI
import FamilyControls
import ManagedSettings
import DeviceActivity

@main
struct ZenModeApp: App {
    var body: some Scene { WindowGroup { Today() } }
}

// Stop times show minutes. A visit or rest can end between minute boundaries.
private struct VisitSchedule: TimelineSchedule {
    let visit: Visit?

    func entries(from startDate: Date, mode: TimelineScheduleMode) -> some Sequence<Date> {
        sequence(first: startDate) { date in
            let minute = floor(date.timeIntervalSinceReferenceDate / 60) + 1
            let nextMinute = Date(timeIntervalSinceReferenceDate: minute * 60)
            guard let visit else { return nextMinute }
            if date < visit.end { return min(nextMinute, visit.end) }
            if date < visit.available { return min(nextMinute, visit.available) }
            return nextMinute
        }
    }
}

struct Today: View {
    @Environment(\.scenePhase) private var phase
    @ObservedObject private var authorization = AuthorizationCenter.shared
    @State private var plan = Plan()
    @State private var editing = false
    @State private var error: String?
    @State private var selected: Rule.ID?

    var body: some View {
        Group {
            if authorization.authorizationStatus.allowsVisits { dashboard }
            else { setup }
        }
        .onAppear { reload() }
        .onChange(of: phase) { _, value in if value == .active { reload() } }
        .onChange(of: authorization.authorizationStatus) { _, status in
            if status.allowsVisits {
                reload()
            } else {
                editing = false
                selected = nil
                plan = Plan()
            }
        }
        .sheet(isPresented: $editing, onDismiss: reload) { Editor(plan: plan) }
        .alert("Zen Mode", isPresented: Binding(get: { error != nil }, set: { _ in error = nil })) { Button("OK") {} }
            message: { Text(error ?? "") }
    }

    private var setup: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                Image(.refuge).resizable().scaledToFit().frame(width: 152, height: 152)
                    .clipShape(RoundedRectangle(cornerRadius: 28)).frame(maxWidth: .infinity).accessibilityHidden(true)
                Text("Choose when to stop").font(.largeTitle.bold()).accessibilityAddTraits(.isHeader)
                Text("Pick your apps and set a daily cap. Each time you start a visit, choose when it should end.")
                    .font(.title3)
                Label("Zen Mode needs individual Screen Time access to limit apps on this device.", systemImage: "hourglass")
                Button {
                    Task {
                        do {
                            try await authorization.requestAuthorization(for: .individual)
                            reload()
                        } catch {
                            #if targetEnvironment(simulator)
                            self.error = "Testing Screen Time requires a signed build on an iPhone or iPad."
                            #else
                            self.error = error.localizedDescription
                            #endif
                        }
                    }
                } label: {
                    Text("Allow Screen Time access").font(.headline).frame(maxWidth: .infinity).padding(.vertical, 8)
                }.buttonStyle(.borderedProminent).tint(Color(red: 0.65, green: 0.91, blue: 0.51)).foregroundStyle(.black)
                Text("For a child").font(.headline)
                Text("Anyone with device access can revoke permission. Use a separate Screen Time passcode and disallow deleting apps in Content & Privacy Restrictions.")
                    .foregroundStyle(.secondary)
                Text("Preview build. Screen Time can deliver a stop late.").font(.footnote).foregroundStyle(.secondary)
            }
            .padding(24).frame(maxWidth: 560)
        }.frame(maxWidth: .infinity).background(Color(red: 0.05, green: 0.07, blue: 0.06)).preferredColorScheme(.dark)
    }

    private var dashboard: some View {
        NavigationSplitView {
            List(selection: $selected) {
                Section {
                    if plan.rules.isEmpty {
                        Button("Choose apps and limits") { editing = true }
                    }
                    ForEach(plan.rules) { rule in
                        NavigationLink(value: rule.id) {
                            VStack(alignment: .leading) {
                                Label(rule.token)
                                Text(summary(rule, Date())).font(.subheadline).foregroundStyle(.secondary)
                            }
                        }
                    }
                    Button("Settings and sites") { editing = true }
                    if plan.credential != nil { Label("Passcode required", systemImage: "lock") }
                    if let until = plan.lockedUntil, until > Date() { Text("Locked until " + until.formatted()) }
                }
                Section("About access") {
                    Text("Individual authorization can be revoked. For a child, set a separate Screen Time passcode and disallow deleting apps in Content & Privacy Restrictions.")
                    Text("Preview build. Screen Time may deliver the stop late. Exact remaining usage is unavailable.")
                }.font(.footnote).foregroundStyle(.secondary)
            }
            .navigationTitle("Today")
        } detail: {
            if let rule = plan.rules.first(where: { $0.id == selected }), authorization.authorizationStatus.allowsVisits {
                TimelineView(VisitSchedule(visit: rule.visit)) { context in
                    Form {
                        Section {
                            Label(rule.token).font(.headline)
                            Text(summary(rule, context.date))
                            Text("Daily cap · \(rule.cap) min").foregroundStyle(.secondary)
                        }
                        if !rule.capped(context.date) && (rule.visit?.available ?? .distantPast) <= context.date {
                            Section("Choose a stop time") {
                                ForEach(rule.choices, id: \.self) { minutes in
                                    Button("\(minutes) min · until " + context.date.addingTimeInterval(Double(minutes * 60)).formatted(date: .omitted, time: .shortened)) {
                                        do { plan = try Plans.start(rule.id, minutes: minutes) }
                                        catch { self.error = error.localizedDescription }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                ContentUnavailableView("Choose an app", systemImage: "hourglass", description: Text("Start a visit here, then open the app."))
            }
        }
        .tint(.indigo)
    }

    func reload() {
        guard authorization.authorizationStatus.allowsVisits else { return }
        do {
            plan = try Plans.access { data in
                guard !data.rules.isEmpty else { return }
                let activities = Set(DeviceActivityCenter().activities)
                let needsDay = !activities.contains(Plans.day(data.revision))
                let now = Date()
                for i in data.rules.indices {
                    guard let visit = data.rules[i].visit, visit.active(at: now) else { continue }
                    if needsDay || !activities.contains(Plans.stop(visit.id)) {
                        data.rules[i].visit = visit.endingBy(now)
                    }
                }
                if needsDay {
                    data.apply(at: now)
                    try Plans.arm(data)
                }
            }
        } catch { self.error = error.localizedDescription }
    }

    func summary(_ rule: Rule, _ now: Date) -> String {
        if rule.capped(now) { return "Daily limit reached. Available tomorrow." }
        if let visit = rule.visit, visit.active(at: now) { return "Visit ends " + visit.end.formatted(date: .omitted, time: .shortened) }
        if let visit = rule.visit, visit.resting(at: now) { return "Available " + visit.available.formatted() }
        return "Choose up to \(rule.maximum) min"
    }
}

struct Editor: View {
    @Environment(\.dismiss) private var dismiss
    @State var plan: Plan
    @State private var apps = FamilyActivitySelection()
    @State private var picking = false
    @State private var lock = "Passcode"
    @State private var days = 7
    @State private var current = ""
    @State private var password = ""
    @State private var confirmation = ""
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                Picker("Set up", selection: $plan.parent) {
                    Text("For me").tag(false)
                    Text("For a child").tag(true)
                }
                Button("Choose individual apps") { picking = true }
                ForEach($plan.rules) { $rule in
                    Section {
                        Label(rule.token)
                        Stepper("Daily cap · \(rule.cap)m", value: $rule.cap, in: 1...480)
                        Stepper("Longest visit · \(rule.maximum)m", value: $rule.maximum, in: 1...60)
                        Stepper("Rest · \(rule.rest)m", value: $rule.rest, in: 0...180)
                    }
                }
                Section("Sites") {
                    Toggle("Hide Shorts on m.youtube.com", isOn: $plan.hideShorts)
                    Text("Enable Zen Mode in Safari Extensions and reload the page.").font(.footnote)
                }
                Section("Settings lock") {
                    if plan.credential != nil { SecureField("Current passcode", text: $current) }
                    Picker("Lock", selection: $lock) {
                        if plan.credential != nil || plan.lockedUntil != nil { Text("Keep current").tag("Keep") }
                        Text("Passcode").tag("Passcode")
                        Text("Time").tag("Time")
                    }
                    if lock == "Passcode" {
                        SecureField("New passcode", text: $password)
                        SecureField("Confirm passcode", text: $confirmation)
                    } else if lock == "Time" {
                        Stepper("\(days) days", value: $days, in: 1...30)
                        Text("Anyone can edit after " + Date().addingTimeInterval(Double(days * 86400)).formatted())
                    }
                    Text(plan.parent ? "Every edit needs parent approval. A time lock freezes edits until it expires." : "You can tighten limits while locked.")
                }
                if let error { Text(error).foregroundStyle(.red) }
                Button("Save rules", action: save)
            }
            .navigationTitle("Settings")
            .toolbar { Button("Cancel") { dismiss() } }
            .onAppear {
                apps.applicationTokens = Set(plan.rules.map(\.token))
                if plan.credential != nil || plan.lockedUntil != nil { lock = "Keep" }
            }
            .familyActivityPicker(isPresented: $picking, selection: $apps)
            .onChange(of: apps.applicationTokens) { _, tokens in
                plan.rules = tokens.map { token in
                    plan.rules.first { $0.token == token } ?? Rule(id: UUID(), token: token, cap: 60, maximum: 5, rest: 5)
                }
            }
        }
    }

    private func save() {
        var staged: UUID?
        var next = plan
        next.revision = UUID()
        do {
            guard AuthorizationCenter.shared.authorizationStatus.allowsVisits else { throw PlanError.authorization }
            let previous = try Plans.read()
            guard previous.revision == plan.revision else { throw PlanError.conflict }
            try previous.authorizeEdit(to: next, changingLock: lock != "Keep", now: Date()) { key in
                try Credential.verify(key, current)
            }
            if lock == "Passcode" {
                guard password.count >= 6 && password == confirmation else { throw LockError.mismatch }
                staged = try Credential.create(password)
                next.credential = staged
                next.lockedUntil = nil
            } else if lock == "Time" {
                next.credential = nil
                next.lockedUntil = Date().addingTimeInterval(Double(days * 86400))
            }
            var obsolete: [UUID] = []
            try Plans.access { data in
                guard data.revision == previous.revision else { throw PlanError.conflict }
                guard AuthorizationCenter.shared.authorizationStatus.allowsVisits else { throw PlanError.authorization }
                for i in next.rules.indices {
                    let old = data.rules.first { $0.id == next.rules[i].id }
                    next.rules[i].blockedDay = old?.blockedDay
                    next.rules[i].visit = old?.visit
                }
                // A threshold for past usage may arrive as soon as the monitor starts.
                // Keep the new revision under the same lock as its registration.
                if next.needsDailyMonitor { try Plans.arm(next) }
                let retained = Set(next.rules.compactMap { $0.visit?.id })
                obsolete = data.rules.compactMap { $0.visit?.id }.filter { !retained.contains($0) }
                data = next
            }
            DeviceActivityCenter().stopMonitoring([Plans.day(previous.revision)] + obsolete.map(Plans.stop))
            if let key = previous.credential, key != next.credential { Credential.remove(key) }
            dismiss()
        } catch {
            if let staged { Credential.remove(staged) }
            DeviceActivityCenter().stopMonitoring([Plans.day(next.revision)])
            self.error = error.localizedDescription
        }
    }
}
