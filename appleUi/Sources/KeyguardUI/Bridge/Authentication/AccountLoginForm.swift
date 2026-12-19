import KeyguardShared

@MainActor
enum AccountLoginForm {
    case bitwarden(BitwardenLoginModel)
    case keepass(KeePassLoginModel)

    func close() {
        switch self {
        case .bitwarden(let model): model.stopLoginObservation()
        case .keepass(let model): model.stopKeePassLoginObservation()
        }
    }

    var hasUnsavedChanges: Bool {
        switch self {
        case .bitwarden(let model): model.login.hasUnsavedChanges
        case .keepass(let model): model.keepass.hasUnsavedChanges
        }
    }

    var exitId: String? {
        switch self {
        case .bitwarden(let model): model.login.exitId
        case .keepass(let model): model.keepass.exitId
        }
    }

    func requestExit(onApproved: @escaping () -> Void) {
        switch self {
        case .bitwarden(let model): model.requestLoginExit(onApproved: onApproved)
        case .keepass(let model): model.requestLoginExit(onApproved: onApproved)
        }
    }

    func answerExit(id: String, discard: Bool) {
        switch self {
        case .bitwarden(let model): model.answerLoginExit(id: id, discard: discard)
        case .keepass(let model): model.answerLoginExit(id: id, discard: discard)
        }
    }
}

extension FormPresentation where Model == AccountLoginForm {
    convenience init() { self.init(stop: { $0.close() }) }
}
