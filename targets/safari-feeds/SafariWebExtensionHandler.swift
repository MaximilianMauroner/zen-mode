import SafariServices

final class SafariWebExtensionHandler: NSObject, NSExtensionRequestHandling {
    private struct Preferences: Decodable { let version: Int; let hideShorts: Bool }

    func beginRequest(with context: NSExtensionContext) {
        let root = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.com.lab4code.zenmode")
        let settings = root.flatMap { try? Data(contentsOf: $0.appendingPathComponent("plan.json")) }
            .flatMap { try? JSONDecoder().decode(Preferences.self, from: $0) }
        let response = NSExtensionItem()
        response.userInfo = [SFExtensionMessageKey: ["shortsEnabled": settings?.version == 1 && settings?.hideShorts == true]]
        context.completeRequest(returningItems: [response])
    }
}
