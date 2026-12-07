import SwiftUI
import UIKit
import KmpGalleryShared

struct ComposeKmpGalleryView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {
        // State is managed inside Compose Multiplatform's KmpGalleryApp().
    }
}

struct ContentView: View {
    var body: some View {
        ComposeKmpGalleryView()
            .ignoresSafeArea(.keyboard)
    }
}
