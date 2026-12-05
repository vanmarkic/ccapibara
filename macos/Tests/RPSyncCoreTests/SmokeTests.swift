import RPSyncCore
import XCTest

final class SmokeTests: XCTestCase {
    func testCoreLinks() {
        XCTAssertFalse(RPSync.version.isEmpty)
    }
}
