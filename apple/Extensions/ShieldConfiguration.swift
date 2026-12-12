import ManagedSettings
import ManagedSettingsUI
import UIKit

final class ShieldAppearance: ShieldConfigurationDataSource {
    override func configuration(shielding application: Application) -> ShieldConfiguration {
        let rule = (try? Plans.read())?.rules.first { $0.token == application.token }
        let now = Date()
        var title = "Choose a stop time"
        var detail = "Open Zen Mode to start a visit."
        if rule?.capped(now) == true {
            title = "Daily limit reached"
            detail = "Available again tomorrow."
        } else if let visit = rule?.visit, visit.resting(at: now) {
            title = "Time for a break"
            detail = "Your next visit starts after " + visit.available.formatted(date: .omitted, time: .shortened)
        }
        let button: String
        if #available(iOS 26.5, *) { button = "Open Zen Mode" } else { button = "Close app" }
        return ShieldConfiguration(backgroundColor: .systemBackground, icon: UIImage(systemName: "moon.zzz"),
            title: .init(text: title, color: .label), subtitle: .init(text: detail, color: .secondaryLabel),
            primaryButtonLabel: .init(text: button, color: .white), primaryButtonBackgroundColor: .systemIndigo)
    }
}
