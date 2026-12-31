//! Schedule evaluator supporting same-day, 24-hour, and overnight schedules.

/// Evaluates whether a schedule is active.
/// - `days_mask`: bitmask where bit (iso_day - 1) is set (Monday = bit 0 .. Sunday = bit 6).
/// - `today_iso`: 1 = Monday .. 7 = Sunday.
/// - `current_minute`: 0..1439.
pub fn is_schedule_active(
    enabled: bool,
    start_minute_of_day: i32,
    end_minute_of_day: i32,
    days_mask: u8,
    today_iso: u8,
    current_minute: i32,
) -> bool {
    if !enabled || days_mask == 0 || !(1..=7).contains(&today_iso) {
        return false;
    }

    let today_bit = 1u8 << (today_iso - 1);
    let start = start_minute_of_day.clamp(0, 1439);
    let end = end_minute_of_day.clamp(0, 1439);

    if start == end {
        // 24-hour schedule on enabled days
        (days_mask & today_bit) != 0
    } else if start < end {
        // Same-day window, e.g. 08:00–23:00
        (days_mask & today_bit) != 0 && current_minute >= start && current_minute < end
    } else {
        // Overnight window, e.g. 22:00–06:00
        let yesterday_iso = if today_iso == 1 { 7 } else { today_iso - 1 };
        let yesterday_bit = 1u8 << (yesterday_iso - 1);
        ((days_mask & today_bit) != 0 && current_minute >= start)
            || ((days_mask & yesterday_bit) != 0 && current_minute < end)
    }
}
