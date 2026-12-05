@testable import RPSyncCore
import XCTest

final class ConcurrencyControllerTests: XCTestCase {
    private final class Clock: @unchecked Sendable { var t: Int64 = 0 }
    private let clock = Clock()

    private func controller(_ cfg: SchedulerConfig = SchedulerConfig(), max: Int = 5, window: Int = 4,
                            initial: Int = 1, baseline: Double? = nil) -> ConcurrencyController {
        let c = clock
        return ConcurrencyController(cfg, max: max, window: window, now: { c.t }, initialLimit: initial, baselineMs: baseline)
    }

    /// Fenêtre complète de requêtes successives de [latency] ms et [bytes] octets.
    private func feed(_ c: inout ConcurrencyController, latency: Int64, bytes: Int64 = 1000, count: Int = 4) {
        for _ in 0..<count {
            let start = clock.t
            clock.t += latency
            c.onSuccess(startMs: start, endMs: clock.t, bytes: bytes)
        }
    }

    func testInitialLimitIsClamped() {
        XCTAssertEqual(controller(initial: 0).limit, 1)
        XCTAssertEqual(controller(initial: 99).limit, 5)
    }

    func testRampsUpWhileFast() {
        var c = controller(SchedulerConfig(stabilityMs: 0))
        feed(&c, latency: 30)
        XCTAssertEqual(c.limit, 2)
        XCTAssertEqual(c.baselineMs, 30)
    }

    func testOverloadHalvesAndCounts() {
        var c = controller(initial: 4)
        c.onOverload()
        XCTAssertEqual(c.limit, 2)
        c.onOverload(); c.onOverload()
        XCTAssertEqual(c.limit, 1)
        XCTAssertEqual(c.errors, 3)
    }

    func testLatencyFloorIgnoresWifiJitter() {
        var c = controller(SchedulerConfig(stabilityMs: 0), initial: 4, baseline: 30)
        feed(&c, latency: 200)                     // > 30 × 3 mais < plancher 250 ms
        XCTAssertEqual(c.limit, 4, "pas de recul sous le plancher")
        feed(&c, latency: 300)
        XCTAssertEqual(c.limit, 2, "recul au-dessus du plancher")
    }

    func testWaitsForStabilityAfterBackoff() {
        var c = controller(SchedulerConfig(stabilityMs: 10_000), initial: 4, baseline: 30)
        c.onOverload()
        feed(&c, latency: 30)
        XCTAssertEqual(c.limit, 2, "trop tôt pour remonter")
        clock.t += 10_000
        feed(&c, latency: 30)
        XCTAssertEqual(c.limit, 3)
    }

    func testPlateauWhenThroughputStopsGrowing() {
        var c = controller(SchedulerConfig(stabilityMs: 0, lowLatencyFactor: 100, highLatencyFactor: 1000, highLatencyFloorMs: 0))
        feed(&c, latency: 100)                     // palier 1 mesuré, montée à 2
        XCTAssertEqual(c.limit, 2)
        feed(&c, latency: 140)                     // palier 2 : plus lent, pas plus de débit
        XCTAssertEqual(c.limit, 1)
        XCTAssertEqual(c.plateauLimit, 1)
        XCTAssertEqual(c.stableLimit, 1)
    }

    func testPercentile() {
        XCTAssertEqual(ConcurrencyController.pct([], 0.5), 0)
        XCTAssertEqual(ConcurrencyController.pct([10, 20, 30, 40], 0.5), 20)
        XCTAssertEqual(ConcurrencyController.pct([10, 20, 30, 40], 0.95), 30)
    }
}
