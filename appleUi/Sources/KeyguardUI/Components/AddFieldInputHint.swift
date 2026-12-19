import KeyguardShared

enum AddFieldInputHint {
    case plain
    case username
    case password
    case url
    case totp
    case code
    case digits
    case email
    case phone
    case cardNumber

    init(purpose: AddTextPurpose) {
        switch purpose {
        case .code: self = .code
        case .digits: self = .digits
        case .email: self = .email
        case .phone: self = .phone
        case .cardNumber: self = .cardNumber
        default: self = .plain
        }
    }
}
