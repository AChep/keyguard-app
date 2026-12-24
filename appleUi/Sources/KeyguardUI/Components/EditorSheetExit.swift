import SwiftUI

extension View {
    /// On iOS every swipe asks the live session. The latest snapshot can still
    /// say "clean" just after the first keystroke.
    func editorSheetExit(active: Bool, dirty: Bool, onAttempt: @escaping () -> Void) -> some View {
        #if os(iOS)
        interactiveDismissDisabled(active)
            .background {
                if active { EditorDismissAttempt(onAttempt: onAttempt) }
            }
        #else
        interactiveDismissDisabled(dirty)
        #endif
    }
}

#if os(iOS)
private struct EditorDismissAttempt: UIViewControllerRepresentable {
    let onAttempt: () -> Void

    func makeUIViewController(context: Context) -> Observer {
        let observer = Observer()
        observer.onAttempt = onAttempt
        return observer
    }

    func updateUIViewController(_ observer: Observer, context: Context) {
        observer.onAttempt = onAttempt
        observer.attach()
    }

    static func dismantleUIViewController(_ observer: Observer, coordinator: ()) {
        observer.detach()
    }

    // SwiftUI can prevent a swipe but does not expose its attempted dismissal.
    // Observe only the containing sheet, never a picker presented above it.
    final class Observer: UIViewController, UIAdaptivePresentationControllerDelegate {
        var onAttempt: (() -> Void)?
        private weak var sheet: UIPresentationController?
        private weak var previous: (any UIAdaptivePresentationControllerDelegate)?

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            attach()
        }

        func attach() {
            var owner = parent
            while let next = owner?.parent { owner = next }
            guard let owner, owner.presentingViewController != nil,
                let controller = owner.presentationController,
                controller.presentedViewController === owner,
                controller.delegate !== self
            else { return }
            detach()
            sheet = controller
            previous = controller.delegate
            controller.delegate = self
        }

        func detach() {
            if sheet?.delegate === self { sheet?.delegate = previous }
            sheet = nil
            previous = nil
        }

        func presentationControllerShouldDismiss(_ presentationController: UIPresentationController) -> Bool {
            false
        }

        func presentationControllerDidAttemptToDismiss(_ presentationController: UIPresentationController) {
            onAttempt?()
        }

        func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
            previous?.presentationControllerDidDismiss?(presentationController)
        }
    }
}
#endif
