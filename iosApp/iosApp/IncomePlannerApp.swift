import ComposeApp
import SwiftUI
import UIKit

@main
struct IncomePlannerApp: App {
    var body: some Scene {
        WindowGroup {
            ComposeView()
                .ignoresSafeArea()
                // A plan opened from Files or another app.
                .onOpenURL { url in MainViewControllerKt.openIncomingPlan(url: url) }
        }
    }
}

/// The Compose Multiplatform UI (composeApp's MainViewController).
struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
