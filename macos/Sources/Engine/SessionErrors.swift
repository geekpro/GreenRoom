import Bridge
import Foundation

enum SessionErrors {
    private static let harmless = [11: "try again", 22: "invalid argument"]
    /// Reported by some networks and of no use for anybody
    private static let hidden: Set<String> = ["Operation not supported on transport endpoint, code 95"]

    static func isNonCritical(_ event: GREvent) -> Bool {
        guard event.errorCode != 0 else { return true }
        return harmless[Int(event.errorCode)] == event.errorMessage.lowercased()
    }

    static func message(_ event: GREvent) -> String { "\(event.errorMessage), code \(event.errorCode)" }

    static func skip(_ message: String) -> Bool { hidden.contains(message) }
}
