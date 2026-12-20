import Foundation

/// The time since [date] in whole units, as the shared `rememberLocalizedRelativeTime` counts
/// it: "now" under a minute.
func relativeTimeShort(since date: Date, now: Date) -> String {
    let minutes = Int(max(0, now.timeIntervalSince(date)) / 60)
    let hours = minutes / 60
    let days = hours / 24
    if days >= 7 { return L10n.relativeTimeWeekShort(String(days / 7)) }
    if days > 0 { return L10n.relativeTimeDayShort(String(days)) }
    if hours > 0 { return L10n.relativeTimeHourShort(String(hours)) }
    if minutes > 0 { return L10n.relativeTimeMinuteShort(String(minutes)) }
    return L10n.relativeTimeJustNowShort
}
