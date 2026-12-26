import Foundation

/// The engine counts everything it sends as upload, also the requests for the data it downloads.
/// A fast download needs more than 25 kB/s for them. With a low upload limit the requests then
/// wait in line and the downloads get slower one after another, although the line isn't full.
///
/// This measures these messages, so that the limit applies to uploaded files only.
struct UploadOverhead {
    private static let reserve = 6000 /* B/s */
    private static let minChange = 1500 /* B/s */

    private var lastOverhead: Int64 = -1
    private var lastTime = 0.0
    private var rate = 0.0
    private(set) var allowance = reserve * 2

    /// Returns true if the limit has to be changed
    mutating func update(sent: Int64, payload: Int64, time: Double) -> Bool {
        let overhead = sent - payload
        let previous = lastOverhead
        let elapsed = time - lastTime
        if previous >= 0 && elapsed < 0.5 { return false }
        lastOverhead = overhead
        lastTime = time
        if previous < 0 || overhead < previous { return false }
        /* Up at once, down slowly */
        rate = max(Double(overhead - previous) / elapsed, rate * 0.9)
        let wanted = Int(rate * 1.2) + Self.reserve
        if abs(wanted - allowance) < max(Self.minChange, allowance / 10) { return false }
        allowance = wanted
        return true
    }
}
