import Foundation

/// Recherche de l'appareil sur le réseau local (même ordre qu'Android, `SubnetScan`) : adresse saisie, dernière
/// adresse qui a répondu sur ce sous-réseau, puis balayage du /24 : connexion TCP en parallèle sur le port CCAPI,
/// `GET /ccapi` seulement sur les ports ouverts. Lecture seule.
public enum CameraLocator {
    public static func candidates(manual: String?, remembered: String?) -> [String] {
        var out: [String] = []
        for c in [manual, remembered] {
            guard let t = c?.trimmingCharacters(in: .whitespaces), !t.isEmpty, !out.contains(t) else { continue }
            out.append(t)
        }
        return out
    }

    /// Interfaces à balayer : IPv4 hors boucle locale et hors lien local (169.254), sans doublon.
    public static func scannable(_ all: [LocalInterface]) -> [LocalInterface] {
        var out: [LocalInterface] = []
        for i in all {
            guard let a = ipv4(i.address), ipv4(i.netmask) != nil, a >> 24 != 127, a >> 16 != 0xA9FE, !out.contains(i) else { continue }
            out.append(i)
        }
        return out
    }

    /// Clé de mémorisation : « 192.168.1.0/24 » (le BSSID exigerait la localisation sur macOS).
    public static func subnetKey(_ i: LocalInterface) -> String {
        let (net, bits) = network(i)
        return "\(dotted(net))/\(bits)"
    }

    /// Hôtes à essayer : le sous-réseau entier s'il est un /24 ou plus petit, sinon le /24 du Mac ; sans le Mac lui-même.
    public static func hosts(_ i: LocalInterface) -> [String] {
        guard let me = ipv4(i.address) else { return [] }
        var (net, bits) = network(i)
        if bits < 24 { bits = 24; net = me & 0xFFFF_FF00 }
        let size = UInt32(1) << UInt32(32 - bits)
        guard size > 2 else { return [] }
        return (1..<(size - 1)).map { net + $0 }.filter { $0 != me }.map(dotted)
    }

    /// Premier hôte (ordre de `hosts`) au port ouvert ET confirmé par `confirm` ; nil sinon.
    public static func find(hosts: [String], port: Int,
                            connect: @escaping @Sendable (String, Int, Int) async -> Bool,
                            confirm: @escaping @Sendable (String) async -> Bool,
                            timeoutMs: Int = 400, parallelism: Int = 64) async -> String? {
        var open = [Bool](repeating: false, count: hosts.count)
        await withTaskGroup(of: (Int, Bool).self) { g in
            var next = 0
            func launch() {
                let i = next, h = hosts[i]; next += 1
                g.addTask { (i, await connect(h, port, timeoutMs)) }
            }
            while next < min(parallelism, hosts.count) { launch() }
            for await (i, ok) in g {
                open[i] = ok
                if next < hosts.count { launch() }
            }
        }
        for (i, h) in hosts.enumerated() where open[i] {
            if await confirm(h) { return h }
        }
        return nil
    }

    private static func network(_ i: LocalInterface) -> (UInt32, Int) {
        let a = ipv4(i.address) ?? 0, m = ipv4(i.netmask) ?? 0
        return (a & m, m.nonzeroBitCount)
    }

    static func ipv4(_ s: String) -> UInt32? {
        let parts = s.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var v: UInt32 = 0
        for p in parts { guard let n = UInt32(p), n < 256 else { return nil }; v = v << 8 | n }
        return v
    }

    static func dotted(_ v: UInt32) -> String { "\(v >> 24).\(v >> 16 & 255).\(v >> 8 & 255).\(v & 255)" }
}
