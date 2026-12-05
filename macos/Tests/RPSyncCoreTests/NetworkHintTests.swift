@testable import RPSyncCore
import XCTest

final class NetworkHintTests: XCTestCase {
    private let home = [LocalInterface(address: "192.168.0.88", netmask: "255.255.255.0")]

    func testOtherSubnetIsExplained() {
        XCTAssertEqual(NetworkHint.reason(host: "192.168.1.2", interfaces: home),
                       "l'adresse 192.168.1.2 n'est pas sur le réseau de ce Mac (192.168.0.x) : l'appareil photo est sans doute en mode point d'accès ou sur un autre Wi-Fi")
    }

    func testSameSubnetOrNameGivesNoHint() {
        XCTAssertNil(NetworkHint.reason(host: "192.168.0.244", interfaces: home))
        XCTAssertNil(NetworkHint.reason(host: "eos-rp.local", interfaces: home))
        XCTAssertNil(NetworkHint.reason(host: "10.0.0.5", interfaces: home + [LocalInterface(address: "10.0.0.2", netmask: "255.0.0.0")]))
    }

    func testNoNetworkAtAll() {
        XCTAssertEqual(NetworkHint.reason(host: "192.168.0.244", interfaces: []), "ce Mac n'est connecté à aucun réseau")
    }

    func testLoopbackIsIgnoredAndLocalhostTargetIsFine() {
        let lo = [LocalInterface(address: "127.0.0.1", netmask: "255.0.0.0")]
        XCTAssertEqual(NetworkHint.reason(host: "192.168.0.244", interfaces: lo), "ce Mac n'est connecté à aucun réseau")
        XCTAssertNil(NetworkHint.reason(host: "127.0.0.1", interfaces: lo))
    }

    func testReadsThisMacInterfaces() {
        XCTAssertTrue(NetworkHint.localInterfaces().contains { $0.address == "127.0.0.1" })
    }
}
