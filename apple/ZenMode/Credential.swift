import Foundation
import Security
import CommonCrypto

struct Credential: Codable {
    let salt: Data
    let digest: Data
    var failures = 0
    var retry = Date.distantPast

    static func derive(_ password: String, salt: Data) throws -> Data {
        var bytes = [UInt8](repeating: 0, count: 32)
        let result = salt.withUnsafeBytes { data in
            CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), password, password.utf8.count,
                data.bindMemory(to: UInt8.self).baseAddress, salt.count,
                CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), 600_000, &bytes, 32)
        }
        guard result == kCCSuccess else { throw PlanError.storage }
        return Data(bytes)
    }

    static func query(_ id: UUID) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrAccount as String: id.uuidString,
         kSecAttrService as String: "com.lab4code.zenmode.settings"]
    }

    static func create(_ password: String) throws -> UUID {
        let id = UUID()
        let salt = Data((0..<16).map { _ in UInt8.random(in: 0...255) })
        let record = Credential(salt: salt, digest: try derive(password, salt: salt))
        var request = query(id)
        request[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        request[kSecValueData as String] = try JSONEncoder().encode(record)
        guard SecItemAdd(request as CFDictionary, nil) == errSecSuccess else { throw PlanError.storage }
        return id
    }

    static func verify(_ id: UUID, _ password: String) throws {
        var request = query(id)
        request[kSecReturnData as String] = true
        var item: CFTypeRef?
        guard SecItemCopyMatching(request as CFDictionary, &item) == errSecSuccess, let data = item as? Data
        else { throw PlanError.storage }
        var record = try JSONDecoder().decode(Self.self, from: data)
        guard record.retry <= Date() else { throw LockError.wait(record.retry) }
        let valid = try derive(password, salt: record.salt) == record.digest
        record.failures = valid ? 0 : record.failures + 1
        if record.failures >= 5 {
            record.retry = Date().addingTimeInterval(min(900, 30 * pow(2, Double(record.failures - 5))))
        }
        let update = [kSecValueData as String: try JSONEncoder().encode(record)]
        guard SecItemUpdate(query(id) as CFDictionary, update as CFDictionary) == errSecSuccess else { throw PlanError.storage }
        if !valid { throw LockError.passcode }
    }

    static func remove(_ id: UUID) { SecItemDelete(query(id) as CFDictionary) }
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
