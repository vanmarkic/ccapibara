@testable import RPSyncCore
import XCTest

final class SchedulerQueueTests: XCTestCase {
    private func scheduler(_ cfg: SchedulerConfig = SchedulerConfig(initialSmallLimit: 1, highLatencyFloorMs: 0),
                           profile: CameraProfile? = nil) -> CameraRequestScheduler {
        CameraRequestScheduler(config: cfg, now: { 0 }, sleep: { _ in }, classify: classifyForTests,
                               jitter: { $0 }, profile: profile)
    }

    func testFreshCameraStartsThumbnailsAtTwo() async {
        let st = await scheduler(SchedulerConfig()).stats
        XCTAssertEqual(st.limits[.small], 2); XCTAssertEqual(st.limits[.medium], 1); XCTAssertEqual(st.limits[.large], 1)
    }

    func testPrioritiesAreRespected() async throws {
        let s = scheduler()
        let gate = Gate(), order = Recorder<String>()
        let first = Task { try await s.run(.visible, .small) { await gate.wait(); order.add("first") } }
        await settle()
        var others: [Task<Void, Error>] = []
        for (p, name) in [(Priority.backup, "backup"), (.prefetch, "prefetch"), (.visible, "visible"), (.fullscreen, "fullscreen")] {
            others.append(Task { try await s.run(p, .small) { order.add(name) } })
            await settle()
        }
        gate.open()
        try await first.value
        for t in others { try await t.value }
        XCTAssertEqual(order.all, ["first", "fullscreen", "visible", "prefetch", "backup"])
    }

    func testCancelledWaitingRequestLeavesQueue() async throws {
        let s = scheduler()
        let gate = Gate(), ran = Recorder<Bool>()
        let busy = Task { try await s.run(.visible, .small) { await gate.wait() } }
        await settle()
        let offscreen = Task { try await s.run(.visible, .small) { ran.add(true) } }
        await settle()
        let queued = await s.stats.queued[.visible]
        XCTAssertEqual(queued, 1)
        offscreen.cancel(); await settle()
        let after = await s.stats.queued[.visible]
        XCTAssertNil(after)
        gate.open(); try await busy.value
        XCTAssertTrue(ran.all.isEmpty)
        let inFlight = await s.stats.inFlight[.small]
        XCTAssertEqual(inFlight, 0)
    }

    func testRetriesOverloadThenSucceeds() async throws {
        let s = scheduler(SchedulerConfig(initialSmallLimit: 1, highLatencyFloorMs: 0, breakerThreshold: 10, maxRetries: 3))
        let calls = Recorder<Int>()
        let r = try await s.run(.visible, .small) { () -> String in
            calls.add(1); if calls.all.count < 3 { throw Overload() }; return "ok"
        }
        XCTAssertEqual(r, "ok"); XCTAssertEqual(calls.all.count, 3)
    }

    func testClientErrorsAreNotRetried() async {
        let s = scheduler()
        let calls = Recorder<Int>()
        do { try await s.run(.visible, .small) { calls.add(1); throw ClientError() }; XCTFail() } catch {}
        XCTAssertEqual(calls.all.count, 1)
    }

    func testOverloadHalvesLimit() async {
        let s = scheduler(profile: CameraProfile(smallLimit: 4, smallBaselineMs: 30, largeLimit: 1, largeBaselineMs: nil))
        _ = try? await s.run(.visible, .small) { throw Overload() } as Void
        let limit = await s.stats.limits[.small]
        XCTAssertEqual(limit, 1, "4 → 2 → 1 : chaque tentative en surcharge recule")
    }

    func testLargeDownloadReducesSmallConcurrency() async throws {
        let s = scheduler(profile: CameraProfile(smallLimit: 4, smallBaselineMs: 50, largeLimit: 1, largeBaselineMs: 1000))
        let gate = Gate()
        let dl = Task { try await s.run(.backup, .large) { await gate.wait() } }
        await settle()
        var eff = await s.stats.effectiveSmallLimit
        XCTAssertEqual(eff, 3)
        gate.open(); try await dl.value
        eff = await s.stats.effectiveSmallLimit
        XCTAssertEqual(eff, 4)
    }

    /// Plafonds mesurés sur EOS RP : originaux 1, aperçus 2, vignettes 5 (− 1 original en cours).
    func testCalibratedCapsHoldUnderLoad() async throws {
        let s = scheduler(SchedulerConfig(), profile: CameraProfile(smallLimit: 99, smallBaselineMs: 30, largeLimit: 99,
                                                                     largeBaselineMs: 1000, mediumLimit: 99))
        let gate = Gate(), peaks = PeakCounter()
        var tasks: [Task<Void, Error>] = []
        for cls in [LoadClass.large, .medium, .small] {
            for _ in 0..<10 { tasks.append(Task { try await s.run(.visible, cls) { peaks.enter(cls); await gate.wait(); peaks.leave(cls) } }) }
            await settle()
        }
        XCTAssertEqual(peaks.peak(.large), 1); XCTAssertEqual(peaks.peak(.medium), 2); XCTAssertEqual(peaks.peak(.small), 4)
        gate.open()
        for t in tasks { try await t.value }
    }

    func testProfileIsRemembered() async {
        let p = await scheduler(profile: CameraProfile(smallLimit: 3, smallBaselineMs: 42, largeLimit: 1, largeBaselineMs: 900)).profile()
        XCTAssertEqual(p.smallLimit, 3); XCTAssertEqual(p.smallBaselineMs, 42)
    }
}

final class PeakCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var cur: [LoadClass: Int] = [:], max: [LoadClass: Int] = [:]
    func enter(_ c: LoadClass) { lock.lock(); cur[c, default: 0] += 1; max[c] = Swift.max(max[c] ?? 0, cur[c]!); lock.unlock() }
    func leave(_ c: LoadClass) { lock.lock(); cur[c, default: 0] -= 1; lock.unlock() }
    func peak(_ c: LoadClass) -> Int { lock.lock(); defer { lock.unlock() }; return max[c] ?? 0 }
}
