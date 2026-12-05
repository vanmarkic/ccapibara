@testable import RPSyncCore
import Foundation

struct Overload: Error {}
struct ClientError: Error {}

func classifyForTests(_ e: Error) -> FailureKind { e is Overload ? .overload : .client }

/// Laisse les tâches concurrentes avancer jusqu'à leur prochain point d'attente.
func settle() async { try? await Task.sleep(nanoseconds: 20_000_000) }

/// Porte ouverte une seule fois ; les tâches en attente reprennent toutes.
final class Gate: @unchecked Sendable {
    private let lock = NSLock()
    private var opened = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    func wait() async {
        await withCheckedContinuation { c in
            lock.lock(); defer { lock.unlock() }
            if opened { c.resume() } else { waiters.append(c) }
        }
    }

    func open() {
        lock.lock(); opened = true; let w = waiters; waiters = []; lock.unlock()
        w.forEach { $0.resume() }
    }
}

/// Horloge virtuelle : `sleep` attend qu'`advance` dépasse l'échéance.
final class TestClock: @unchecked Sendable {
    private let lock = NSLock()
    private var t: Int64 = 0
    private var sleepers: [(deadline: Int64, c: CheckedContinuation<Void, Error>)] = []

    var now: Int64 { lock.lock(); defer { lock.unlock() }; return t }

    func sleep(_ ms: Int64) async throws {
        try await withCheckedThrowingContinuation { c in
            lock.lock(); sleepers.append((t + ms, c)); lock.unlock()
        }
    }

    func advance(_ ms: Int64) async {
        await settle()   // laisser les tâches qui viennent de démarrer enregistrer leur `sleep`
        let target = now + ms
        while let due = popDue(before: target) {
            due.resume()
            await settle()
        }
        lock.withLock { t = target }
        await settle()
    }

    private func popDue(before target: Int64) -> CheckedContinuation<Void, Error>? {
        lock.withLock {
            let i = sleepers.indices.filter { sleepers[$0].deadline <= target }.min { sleepers[$0].deadline < sleepers[$1].deadline }
            guard let i else { return nil }
            let due = sleepers.remove(at: i)
            t = Swift.max(t, due.deadline)
            return due.c
        }
    }
}

/// Compteur partagé entre tâches de test.
final class Recorder<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [T] = []
    func add(_ x: T) { lock.lock(); items.append(x); lock.unlock() }
    var all: [T] { lock.lock(); defer { lock.unlock() }; return items }
}
