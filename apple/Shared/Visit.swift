import Foundation

struct Visit: Codable, Equatable {
    let id: UUID
    let end: Date
    let restMinutes: Int

    func endingBy(_ threshold: Date) -> Visit {
        guard active(at: threshold) else { return self }
        return Visit(id: id, end: threshold, restMinutes: restMinutes)
    }

    var available: Date { end.addingTimeInterval(Double(restMinutes * 60)) }
    func active(at date: Date) -> Bool { date < end }
    func resting(at date: Date) -> Bool { end <= date && date < available }
}
