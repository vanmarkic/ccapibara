import RPSyncCore
import SwiftUI

@main
struct RPSyncApp: App {
    var body: some Scene {
        WindowGroup("RP Sync") {
            Text("RP Sync \(RPSync.version)")
                .frame(minWidth: 800, minHeight: 500)
        }
    }
}
