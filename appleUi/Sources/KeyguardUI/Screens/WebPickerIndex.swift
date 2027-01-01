#if os(iOS)
import Foundation
import KeyguardShared

/// Search display strings only. Offsets refer to the original, immutable picker revision.
struct WebPickerIndex: Sendable {
    struct Query: Hashable, Sendable {
        let term: String
        let locale: Locale

        init(_ text: String, locale: Locale) {
            term = text.trimmingCharacters(in: .whitespacesAndNewlines)
            self.locale = locale
        }
    }

    private let entries: [(label: String, detail: String)]

    init(_ rows: [WebShareRow]) {
        entries = rows.map { ($0.label, $0.detail) }
    }

    @concurrent
    func matches(_ query: Query) async throws -> [Int] {
        try entries.indices.filter { index in
            try Task.checkCancellation()
            let entry = entries[index]
            return entry.label.range(of: query.term, options: .caseInsensitive, locale: query.locale) != nil
                || entry.detail.range(of: query.term, options: .caseInsensitive, locale: query.locale) != nil
        }
    }
}
#endif
