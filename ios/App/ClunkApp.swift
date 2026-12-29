import ClunkKit
import SwiftUI

struct Screen: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController { MainKt.mainViewController() }
    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

@main
struct ClunkApp: App {
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup { Screen().ignoresSafeArea() }
            .onChange(of: phase) { now in if now == .background { MainKt.leaving() } }
    }
}
