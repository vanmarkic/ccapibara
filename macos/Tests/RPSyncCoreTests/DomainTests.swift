@testable import RPSyncCore
import XCTest

final class PhotoStateMachineTests: XCTestCase {
    private func s(_ st: PhotoState) -> StateSnapshot { StateSnapshot(state: st) }

    func testHappyPath() throws {
        var x = s(.discovered)
        for e: StateEvent in [.startDownload, .downloadOk, .startUpload, .uploadOk, .verified] { x = try PhotoStateMachine.next(x, e) }
        XCTAssertEqual(x.state, .verified)
    }

    func testFailureCountsAndRetryResumesFromStableState() throws {
        let f = try PhotoStateMachine.next(s(.uploading), .failure("507"))
        XCTAssertEqual(f.state, .failed); XCTAssertEqual(f.attempts, 1); XCTAssertEqual(f.failedFrom, .downloaded)
        let r = try PhotoStateMachine.next(f, .retry)
        XCTAssertEqual(r.state, .downloaded); XCTAssertEqual(r.attempts, 1)
        let f2 = try PhotoStateMachine.next(try PhotoStateMachine.next(r, .startUpload), .failure("x"))
        XCTAssertEqual(f2.attempts, 2)
    }

    func testInterruptedTransientStatesGoBack() throws {
        XCTAssertEqual(try PhotoStateMachine.next(s(.downloading), .interrupted).state, .discovered)
        XCTAssertEqual(try PhotoStateMachine.next(s(.uploading), .interrupted).state, .downloaded)
    }

    func testCannotUploadBeforeDownload() {
        XCTAssertThrowsError(try PhotoStateMachine.next(s(.discovered), .startUpload))
    }

    func testVerifyMismatchReturnsToDownloaded() throws {
        XCTAssertEqual(try PhotoStateMachine.next(s(.uploaded), .verifyMismatch).state, .downloaded)
    }

    func testAlreadyOnKDriveGoesStraightToVerified() throws {
        XCTAssertEqual(try PhotoStateMachine.next(s(.discovered), .alreadyRemote).state, .verified)
        XCTAssertEqual(try PhotoStateMachine.next(s(.downloaded), .alreadyRemote).state, .verified)
        XCTAssertThrowsError(try PhotoStateMachine.next(s(.downloading), .alreadyRemote))
    }

    func testNoFailureFromVerified() {
        XCTAssertThrowsError(try PhotoStateMachine.next(s(.verified), .failure("x")))
    }
}

final class PhotoKeyTests: XCTestCase {
    func testSamePhotoSameKeyOverWifiAndUsb() {
        let wifi = PhotoKey.final("/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG", size: 3_372_215, date: "Sat, 05 Dec 2026 00:25:38 GMT")
        let usb = PhotoKey.final("sd/100CANON/IMG_4739.JPG", size: 3_372_215, date: "20261205T002538")
        XCTAssertEqual(wifi, usb)
        XCTAssertEqual(PhotoKey.provisional("/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG"), PhotoKey.provisional("sd/100CANON/IMG_4739.JPG"))
        // contrat Android ↔ macOS : valeurs de référence communes (docs/android/usb-key-contract-review.md)
        XCTAssertEqual(usb, "k:cc2befb42e5378eeb82b350975d0cf83")
        XCTAssertEqual(PhotoKey.provisional("sd/100CANON/IMG_4739.JPG"), "p:fc5811642f5fbf3cd7dc3c45048efcec")
    }

    func testNormalizedCardPath() {
        XCTAssertEqual(PhotoKey.normalizedPath("/ccapi/ver100/contents/sd/100CANON/IMG_1.JPG"), "sd/100CANON/IMG_1.JPG")
        XCTAssertEqual(PhotoKey.normalizedPath("/ccapi/ver110/contents/SD2/100CANON/IMG_1.JPG"), "sd2/100CANON/IMG_1.JPG")
        XCTAssertEqual(PhotoKey.normalizedPath("sd/DCIM/100CANON/IMG_1.JPG"), "sd/100CANON/IMG_1.JPG")
        XCTAssertEqual(PhotoKey.normalizedPath("/sd/100CANON/IMG_1.JPG"), "sd/100CANON/IMG_1.JPG")
        XCTAssertEqual(PhotoKey.normalizedPath("sd/MISC/DCIM/x.JPG"), "sd/MISC/DCIM/x.JPG", "DCIM retiré seulement en tête")
        XCTAssertEqual(PhotoKey.normalizedPath("sd/100CANON/img_1.jpg"), "sd/100CANON/img_1.jpg", "casse des fichiers inchangée")
    }

    func testPtpDates() {
        XCTAssertEqual(PhotoKey.sortableDate("20261205T002538"), "2026-12-05T00:25:38")
        XCTAssertEqual(PhotoKey.sortableDate("20261205T002538.0+0100"), "2026-12-05T00:25:38")
        XCTAssertEqual(PhotoKey.dayKey("20261205T002538"), "2026-12-05")
    }

    func testSortableDateOrdersChronologicallyNotByWeekday() throws {
        let sat = try XCTUnwrap(PhotoKey.sortableDate("Sat, 05 Dec 2026 00:25:38 GMT"))
        let fri = try XCTUnwrap(PhotoKey.sortableDate("Fri, 04 Dec 2026 23:59:00 GMT"))
        XCTAssertEqual(sat, "2026-12-05T00:25:38"); XCTAssertLessThan(fri, sat)
        XCTAssertEqual(PhotoKey.sortableDate("2026:11:01 10:00:00"), "2026-11-01T10:00:00")
        XCTAssertEqual(PhotoKey.sortableDate("2026-12-04T10:10:00"), "2026-12-04T10:10:00")
        XCTAssertEqual(PhotoKey.sortableDate("2026-12-04"), "2026-12-04T00:00:00")
        XCTAssertNil(PhotoKey.sortableDate("n/a")); XCTAssertNil(PhotoKey.sortableDate(nil))
    }

    func testSameNameAfterCounterResetIsADifferentPhoto() {
        let a = PhotoKey.final("/sd/100CANON/IMG_0001.JPG", size: 6_000_000, date: "2026-11-01T10:00:00")
        let b = PhotoKey.final("/sd/100CANON/IMG_0001.JPG", size: 6_100_000, date: "2026-12-02T09:00:00")
        XCTAssertNotEqual(a, b)
        XCTAssertEqual(a, PhotoKey.final("/sd/100CANON/IMG_0001.JPG", size: 6_000_000, date: "2026-11-01T10:00:00"))
    }

    func testProvisionalFlag() {
        XCTAssertTrue(PhotoKey.isProvisional(PhotoKey.provisional("/x")))
        XCTAssertFalse(PhotoKey.isProvisional(PhotoKey.final("/x", size: 1, date: "d")))
    }

    func testDayKeyFormats() {
        XCTAssertEqual(PhotoKey.dayKey("2026:11:01 10:00:00"), "2026-11-01")
        XCTAssertEqual(PhotoKey.dayKey("2026-11-01T10:00:00"), "2026-11-01")
        XCTAssertEqual(PhotoKey.dayKey("Sat, 05 Dec 2026 00:25:38 GMT"), "2026-12-05", "format réel de la CCAPI")
        XCTAssertNil(PhotoKey.dayKey("bientôt"))
        XCTAssertNil(PhotoKey.dayKey(nil))
    }

    func testNames() {
        XCTAssertEqual(PhotoKey.fileName("/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG"), "IMG_4739.JPG")
        XCTAssertEqual(PhotoKey.baseName("/sd/IMG_4739.JPG"), "IMG_4739")
        XCTAssertEqual(PhotoKey.ext("/sd/MVI_4738.mp4"), "MP4")
    }
}

final class MediaTypesTests: XCTestCase {
    func testKinds() {
        XCTAssertEqual(MediaTypes.kind("jpg"), .jpeg)
        XCTAssertEqual(MediaTypes.kind("CR3"), .raw)
        XCTAssertEqual(MediaTypes.kind("MP4"), .video)
        XCTAssertEqual(MediaTypes.kind("TXT"), .other)
        XCTAssertEqual(MediaTypes.mime("MOV"), "video/quicktime")
    }
}

final class RemotePathPlannerTests: XCTestCase {
    func testTree() {
        XCTAssertEqual(RemotePathPlanner.join(RemotePathPlanner.dir(root: "/Photos/Backup/", day: "2026-11-01")),
                       "/Photos/Backup/EOS RP/2026/2026-11-01")
    }

    func testCollisionSuffix() {
        XCTAssertEqual(RemotePathPlanner.candidate("IMG_0001.CR3", attempt: 0), "IMG_0001.CR3")
        XCTAssertEqual(RemotePathPlanner.candidate("IMG_0001.CR3", attempt: 2), "IMG_0001_2.CR3")
        XCTAssertEqual(RemotePathPlanner.candidate("README", attempt: 1), "README_1")
    }
}
