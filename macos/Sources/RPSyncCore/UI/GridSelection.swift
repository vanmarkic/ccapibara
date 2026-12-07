import Foundation

/// Sélection multiple dans une grille, à la manière du Finder : ⌘-clic bascule, ⇧-clic ajoute la plage depuis l'ancre.
/// Un clic simple n'est pas un geste de sélection (il ouvre la photo).
public struct GridSelection: Equatable, Sendable {
    public private(set) var ids: Set<String> = []
    private var anchor: String?

    public init() {}

    /// `true` si le clic a été consommé par la sélection.
    @discardableResult
    public mutating func click(_ id: String, command: Bool, shift: Bool, order: [String]) -> Bool {
        if shift, let a = anchor ?? ids.first, let i = order.firstIndex(of: a), let j = order.firstIndex(of: id) {
            ids.formUnion(order[min(i, j)...max(i, j)])
            return true
        }
        guard command || shift else { return false }
        if ids.contains(id) { ids.remove(id) } else { ids.insert(id) }
        anchor = id
        return true
    }

    public func ordered(_ order: [String]) -> [String] { order.filter(ids.contains) }
    public mutating func clear() { ids = []; anchor = nil }
}
