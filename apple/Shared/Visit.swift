import Foundation

struct Visit: Codable, Equatable {
    let id: UUID
    let end: Date
    let restMinutes: Int

    var available: Date { end.addingTimeInterval(Double(restMinutes * 60)) }
    func active(at date: Date) -> Bool { date < end }
    func resting(at date: Date) -> Bool { end <= date && date < available }
}
