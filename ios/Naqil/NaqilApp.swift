import SwiftUI

@main
struct NaqilApp: App {
    @State private var model = AppModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            HomeView()
                .environment(model)
                // The app speaks Arabic whatever the phone's language is.
                .environment(\.layoutDirection, .rightToLeft)
                .environment(\.locale, Locale(identifier: "ar@numbers=latn"))
                .onOpenURL { model.takeShared($0) }
        }
        .onChange(of: phase, initial: true) { _, phase in
            switch phase {
            case .active: model.becameVisible()
            case .background: model.wentToBackground()
            default: break
            }
        }
    }
}
