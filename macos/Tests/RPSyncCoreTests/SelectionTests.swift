@testable import RPSyncCore
import XCTest

final class SelectionTests: XCTestCase {
    private let ids = ["a", "b", "c", "d", "e"]

    func testCommandClickToggles() {
        var s = GridSelection()
        s.click("b", command: true, shift: false, order: ids)
        s.click("d", command: true, shift: false, order: ids)
        XCTAssertEqual(s.ids, ["b", "d"])
        s.click("b", command: true, shift: false, order: ids)
        XCTAssertEqual(s.ids, ["d"])
    }

    func testShiftClickSelectsTheRangeFromTheAnchor() {
        var s = GridSelection()
        s.click("b", command: true, shift: false, order: ids)
        s.click("d", command: false, shift: true, order: ids)
        XCTAssertEqual(s.ids, ["b", "c", "d"])
        s.click("a", command: false, shift: true, order: ids)
        XCTAssertEqual(s.ids, ["a", "b", "c", "d"], "plage ajoutée, ancre gardée")
    }

    func testPlainClickIsNotASelectionGesture() {
        var s = GridSelection()
        XCTAssertFalse(s.click("b", command: false, shift: false, order: ids))
        XCTAssertTrue(s.ids.isEmpty)
        XCTAssertTrue(s.click("b", command: true, shift: false, order: ids))
    }

    func testOrderedKeepsGridOrder() {
        var s = GridSelection()
        s.click("d", command: true, shift: false, order: ids); s.click("a", command: true, shift: false, order: ids)
        XCTAssertEqual(s.ordered(ids), ["a", "d"])
        s.clear(); XCTAssertTrue(s.ids.isEmpty)
    }
}
