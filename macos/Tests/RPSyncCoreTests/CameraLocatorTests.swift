@testable import RPSyncCore
import XCTest

final class CameraLocatorTests: XCTestCase {
    func testCandidatesOrderTrimmedAndDistinct() {
        XCTAssertEqual(CameraLocator.candidates(manual: " 192.168.0.244:8080 ", remembered: "192.168.1.10:8080"),
                       ["192.168.0.244:8080", "192.168.1.10:8080"])
        XCTAssertEqual(CameraLocator.candidates(manual: "", remembered: "192.168.1.10:8080"), ["192.168.1.10:8080"])
        XCTAssertEqual(CameraLocator.candidates(manual: "192.168.1.10:8080", remembered: "192.168.1.10:8080"), ["192.168.1.10:8080"])
        XCTAssertEqual(CameraLocator.candidates(manual: nil, remembered: nil), [])
    }

    func testHostsOfA24ExcludeSelfNetworkAndBroadcast() {
        let h = CameraLocator.hosts(LocalInterface(address: "192.168.1.9", netmask: "255.255.255.0"))
        XCTAssertEqual(h.count, 253)
        XCTAssertEqual(h.first, "192.168.1.1"); XCTAssertEqual(h.last, "192.168.1.254")
        XCTAssertFalse(h.contains("192.168.1.9"))
    }

    func testSmallerAndLargerSubnets() {
        let small = CameraLocator.hosts(LocalInterface(address: "10.0.0.70", netmask: "255.255.255.192"))
        XCTAssertEqual(small.first, "10.0.0.65"); XCTAssertEqual(small.last, "10.0.0.126"); XCTAssertEqual(small.count, 61)
        let big = CameraLocator.hosts(LocalInterface(address: "10.1.2.3", netmask: "255.255.0.0"))
        XCTAssertEqual(big.count, 253, "au-delà d'un /24 : seulement le /24 du Mac")
        XCTAssertEqual(big.first, "10.1.2.1")
    }

    func testScannableInterfacesSkipLoopbackAndLinkLocal() {
        let i = CameraLocator.scannable([LocalInterface(address: "127.0.0.1", netmask: "255.0.0.0"),
                                         LocalInterface(address: "169.254.3.4", netmask: "255.255.0.0"),
                                         LocalInterface(address: "192.168.1.9", netmask: "255.255.255.0"),
                                         LocalInterface(address: "192.168.1.9", netmask: "255.255.255.0")])
        XCTAssertEqual(i, [LocalInterface(address: "192.168.1.9", netmask: "255.255.255.0")])
        XCTAssertEqual(CameraLocator.subnetKey(i[0]), "192.168.1.0/24")
    }

    func testFindConfirmsOnlyOpenPortsAndPicksLowestCamera() async {
        let hosts = (1...254).map { "192.168.1.\($0)" }
        let confirmed = Recorder<String>()
        let found = await CameraLocator.find(hosts: hosts, port: 8080,
            connect: { h, _, _ in ["192.168.1.1", "192.168.1.10", "192.168.1.30"].contains(h) },
            confirm: { h in confirmed.add(h); return h != "192.168.1.1" })   // la box répond au 8080, pas en CCAPI
        XCTAssertEqual(found, "192.168.1.10")
        XCTAssertEqual(confirmed.all, ["192.168.1.1", "192.168.1.10"])
    }

    func testFindRunsInParallel() async {
        let hosts = (1...254).map { "10.0.0.\($0)" }
        let start = Date()
        let found = await CameraLocator.find(hosts: hosts, port: 8080,
            connect: { _, _, _ in try? await Task.sleep(nanoseconds: 50_000_000); return false }, confirm: { _ in true })
        XCTAssertNil(found)
        XCTAssertLessThan(Date().timeIntervalSince(start), 1.5, "254 × 50 ms en série prendraient 12 s")
    }
}
