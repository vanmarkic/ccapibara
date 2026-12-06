import Darwin
import Foundation

public struct LocalInterface: Equatable, Sendable {
    public let address: String, netmask: String
    public init(address: String, netmask: String) { self.address = address; self.netmask = netmask }
}

/// Explique pourquoi le boîtier est injoignable quand la cause se voit depuis le Mac
/// (adresse hors du réseau local, Mac sans réseau). nil : rien d'évident, on dit seulement qu'il ne répond pas.
public enum NetworkHint {
    public static func reason(host: String, interfaces: [LocalInterface]) -> String? {
        guard let target = ipv4(host) else { return nil }   // nom d'hôte : pas de diagnostic
        let usable = interfaces.compactMap { i -> (UInt32, UInt32, String)? in
            guard let a = ipv4(i.address), let m = ipv4(i.netmask) else { return nil }
            return (a, m, i.address)
        }
        if usable.contains(where: { a, m, _ in a & m == target & m }) { return nil }
        guard let home = usable.first(where: { a, _, _ in a >> 24 != 127 }) else { return "ce Mac n'est connecté à aucun réseau" }
        let prefix = home.2.split(separator: ".").prefix(3).joined(separator: ".")
        return "l'adresse \(host) n'est pas sur le réseau de ce Mac (\(prefix).x) : l'appareil photo est sans doute en mode point d'accès ou sur un autre Wi-Fi"
    }

    public static func localInterfaces() -> [LocalInterface] {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0, let first = head else { return [] }
        defer { freeifaddrs(head) }
        var out: [LocalInterface] = []
        for p in sequence(first: first, next: { $0.pointee.ifa_next }) {
            guard let a = p.pointee.ifa_addr, a.pointee.sa_family == UInt8(AF_INET), let m = p.pointee.ifa_netmask else { continue }
            out.append(LocalInterface(address: string(a), netmask: string(m)))
        }
        return out
    }

    private static func string(_ sa: UnsafeMutablePointer<sockaddr>) -> String {
        var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
        sa.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { var a = $0.pointee.sin_addr; _ = inet_ntop(AF_INET, &a, &buf, socklen_t(buf.count)) }
        return String(cString: buf)
    }

    private static func ipv4(_ s: String) -> UInt32? {
        let parts = s.split(separator: ".").compactMap { UInt32($0) }
        guard parts.count == 4, s.split(separator: ".").count == 4, parts.allSatisfy({ $0 < 256 }) else { return nil }
        return parts.reduce(0) { $0 << 8 | $1 }
    }
}
