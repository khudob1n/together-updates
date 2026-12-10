import SwiftUI
import TogetherKit

struct TogetherScreen: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

@main
struct TogetherApp: App {
    var body: some Scene {
        WindowGroup {
            TogetherScreen().ignoresSafeArea()
        }
    }
}
