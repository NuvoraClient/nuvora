package dev.nuvora.player

import java.util.Calendar
import java.util.TimeZone

// The same five-field subset as core/schedule.ts. Sunday is day zero.
data class ClockSchedule(val cron: String, val zone: String) {
    private val fields = cron.split(" ")
    val minute = fields[0].toInt()
    val hour = fields[1].takeUnless { it == "*" }?.toInt()
    val days = fields[4].let { if (it == "*") (0..6).toList() else it.split(",").map(String::toInt) }
    init {
        require(fields.size == 5 && fields[2] == "*" && fields[3] == "*")
        require(minute in 0..59 && (hour == null || hour in 0..23))
        require(days.all { it in 0..6 } && days.distinct() == days)
        require(TimeZone.getTimeZone(zone).id != "GMT" || zone == "GMT")
    }

    fun next(afterMillis: Long): Long {
        val clock = Calendar.getInstance(TimeZone.getTimeZone(zone))
        clock.timeInMillis = (afterMillis / 60000 + 1) * 60000
        // Check both half-hours across 30-minute daylight saving changes.
        repeat(48 * 16) {
            val delta = (minute - clock.get(Calendar.MINUTE) + 60) % 60
            if (delta == 0 && (hour == null || clock.get(Calendar.HOUR_OF_DAY) == hour) &&
                clock.get(Calendar.DAY_OF_WEEK) - 1 in days) return clock.timeInMillis
            clock.add(Calendar.MINUTE, if (delta % 30 == 0) 30 else delta % 30)
        }
        error("No matching time for schedule")
    }
}
