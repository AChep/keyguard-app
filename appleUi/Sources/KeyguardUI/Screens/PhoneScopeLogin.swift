#if os(iOS)
import Foundation
import KeyguardShared

/// Value types can be sorted away from the UI without transferring the Kotlin session.
struct PhoneScopeLogin: Identifiable, Sendable {
    struct Key: Hashable {
        let accountId: String
        let locale: Locale
    }

    let id: String
    let title: String

    init(_ login: PhoneShareLogin) {
        id = login.id
        title = login.title
    }

    @concurrent
    static func sorted(_ rows: [Self], locale: Locale) async throws -> [Self] {
        try rows.sorted {
            try Task.checkCancellation()
            return $0.title.compare($1.title, options: .caseInsensitive, locale: locale) == .orderedAscending
        }
    }
}
#endif
