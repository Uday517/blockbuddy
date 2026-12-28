package com.blockbuddy.engine

import com.blockbuddy.model.BlockSchedule
import java.time.ZonedDateTime

/**
 * Evaluates whether a [BlockSchedule] is active at a given [ZonedDateTime].
 * Supports both same-day windows (e.g. 08:00 - 23:00) and overnight windows (e.g. 22:00 - 06:00).
 */
object ScheduleEvaluator {

    fun isScheduleActive(schedule: BlockSchedule, now: ZonedDateTime): Boolean {
        if (!schedule.enabled) return false
        if (schedule.daysOfWeek.isEmpty()) return false

        val currentMinute = now.hour * 60 + now.minute
        val today = now.dayOfWeek.value // 1 (Mon) .. 7 (Sun)

        val start = schedule.startMinuteOfDay
        val end = schedule.endMinuteOfDay

        return when {
            start == end -> {
                // 24-hour schedule on enabled days
                today in schedule.daysOfWeek
            }
            start < end -> {
                // Same-day window, e.g. 08:00 to 23:00
                today in schedule.daysOfWeek && currentMinute in start until end
            }
            else -> {
                // Overnight window, e.g. 22:00 to 06:00
                val yesterday = if (today == 1) 7 else today - 1
                (today in schedule.daysOfWeek && currentMinute >= start) ||
                    (yesterday in schedule.daysOfWeek && currentMinute < end)
            }
        }
    }
}
