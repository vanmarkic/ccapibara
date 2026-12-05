@testable import RPSyncCore
import XCTest

final class SchedulerTimingTests: XCTestCase {
    private let clock = TestClock()

    private func scheduler(_ cfg: SchedulerConfig) -> CameraRequestScheduler {
        let c = clock
        return CameraRequestScheduler(config: cfg, now: { c.now }, sleep: { try await c.sleep($0) },
                                      classify: classifyForTests, jitter: { $0 })
    }

    func testBackupPausesOnUserActivityThenResumes() async {
        let s = scheduler(SchedulerConfig(initialSmallLimit: 1, highLatencyFloorMs: 0, backupIdleMs: 3000))
        await s.notifyUserActivity()
        let done = Recorder<Bool>()
        let t = Task { try await s.run(.backup, .large) { done.add(true) } }
        await clock.advance(2000)
        XCTAssertTrue(done.all.isEmpty, "en pause")
        let paused = await s.stats.backupPaused
        XCTAssertTrue(paused)
        await clock.advance(1500)
        XCTAssertEqual(done.all, [true], "reprise après inactivité")
        t.cancel()
    }

    func testHoldBlocksBackupButNotFullscreen() async {
        let s = scheduler(SchedulerConfig(initialSmallLimit: 1, highLatencyFloorMs: 0, backupIdleMs: 1000))
        await s.holdBackup()
        let ran = Recorder<String>()
        let b = Task { try await s.run(.backup, .large) { ran.add("backup") } }
        let f = Task { try await s.run(.fullscreen, .small) { ran.add("fullscreen") } }
        await clock.advance(60_000)
        XCTAssertEqual(ran.all, ["fullscreen"])
        await s.releaseBackupHold()
        await clock.advance(1001)
        XCTAssertEqual(ran.all, ["fullscreen", "backup"])
        b.cancel(); f.cancel()
    }

    func testBreakerOpensSuspendsThenClosesAndResumesQueue() async {
        let s = scheduler(SchedulerConfig(initialSmallLimit: 1, highLatencyFloorMs: 0, breakerThreshold: 3,
                                          breakerProbeInitialMs: 1000, maxRetries: 0))
        let healthy = Recorder<Bool>()
        await s.setHealthCheck { !healthy.all.isEmpty }
        for _ in 0..<3 { _ = try? await s.run(.visible, .small) { throw Overload() } as Void }
        var breaker = await s.stats.breaker
        XCTAssertEqual(breaker, .open)

        let done = Recorder<Bool>()
        let t = Task { try await s.run(.visible, .small) { done.add(true) } }
        await clock.advance(10_000)
        XCTAssertTrue(done.all.isEmpty, "suspendu tant que le boîtier ne répond pas")

        healthy.add(true)
        await clock.advance(20_000)
        breaker = await s.stats.breaker
        XCTAssertEqual(breaker, .closed)
        XCTAssertEqual(done.all, [true], "la file reprend")
        let limits = await s.stats.limits
        XCTAssertEqual(limits[.small], 1, "reprise prudente")
        t.cancel()
    }

    func testReconnectionClosesBreaker() async {
        let s = scheduler(SchedulerConfig(initialSmallLimit: 1, highLatencyFloorMs: 0, breakerThreshold: 1, maxRetries: 0))
        await s.setHealthCheck { false }
        _ = try? await s.run(.visible, .small) { throw Overload() } as Void
        var breaker = await s.stats.breaker
        XCTAssertEqual(breaker, .open)
        await s.onReconnected()
        breaker = await s.stats.breaker
        XCTAssertEqual(breaker, .closed)
    }
}
