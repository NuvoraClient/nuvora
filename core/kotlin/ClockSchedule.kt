package dev.nuvora.player

import java.util.Calendar
import java.util.TimeZone

// Minute of local day. Sunday is day zero, as in core/schedule.ts.
data class ClockSlot(val minute: Int, val days: List<Int>) {
    init {
        require(minute in 0..1439 && days.isNotEmpty())
        require(days.all { it in 0..6 } && days.distinct() == days)
    }
}

data class ClockSchedule(
    val cron: String = "",
    val zone: String = "UTC",
    val slots: List<ClockSlot> = emptyList(),
    val intervalMinutes: Int? = null,
    val rules: List<String> = emptyList()
) {
    val expression = cron.isNotEmpty() && !Cron.simple.matches(cron)
    private val calendar = if(expression) Cron(cron) else null
    private val calendars: List<Cron>
    val hourly: Boolean
    val rows: List<ClockSlot>
    private val times: List<Int>

    init {
        require(listOf(cron.isNotEmpty(), slots.isNotEmpty(), intervalMinutes != null, rules.isNotEmpty()).count { it } == 1)
        require(rules.isEmpty() || (rules.size in 2..64 && rules.distinct() == rules))
        calendars = rules.map(::Cron)
        require(intervalMinutes == null || intervalMinutes in 15..43200)
        require(TimeZone.getTimeZone(zone).id != "GMT" || zone == "GMT")
        if (cron.isNotEmpty() && !expression) {
            val fields = cron.split(" ")
            require(fields.size == 5 && fields[2] == "*" && fields[3] == "*")
            val minute = fields[0].toInt()
            hourly = fields[1] == "*"
            val hour = if (hourly) 0 else fields[1].toInt()
            require(minute in 0..59 && hour in 0..23)
            val days = fields[4].let { if (it == "*") (0..6).toList() else it.split(",").map(String::toInt) }
            rows = listOf(ClockSlot(hour * 60 + minute, days))
        } else {
            require(slots.size <= 64)
            hourly = false
            rows = slots
        }
        times = rows.flatMap { slot ->
            val hours = if (hourly) 0..23 else 0..0
            slot.days.flatMap { day -> hours.map { day * 1440 + it * 60 + slot.minute } }
        }.sorted()
        if (times.isNotEmpty()) {
            require(times.zipWithNext().all { (a,b) -> b - a >= 15 })
            require(times.first() + 10080 - times.last() >= 15)
        }
    }

    fun next(afterMillis: Long): Long {
        intervalMinutes?.let { return afterMillis + it * 60000L }
        if (calendars.isNotEmpty()) {
            val timeZone = TimeZone.getTimeZone(zone)
            return calendars.minOf { it.next(afterMillis, timeZone) }
        }
        calendar?.let { return it.next(afterMillis,TimeZone.getTimeZone(zone)) }
        val clock = Calendar.getInstance(TimeZone.getTimeZone(zone))
        clock.timeInMillis = (afterMillis / 60000 + 1) * 60000
        // Step along the absolute timeline, including both occurrences of a
        // repeated wall minute. A missing weekly time may be two weeks away.
        repeat(48 * 16) {
            val minute = (clock.get(Calendar.DAY_OF_WEEK) - 1) * 1440 +
                clock.get(Calendar.HOUR_OF_DAY) * 60 + clock.get(Calendar.MINUTE)
            val index = times.binarySearch(minute)
            if (index >= 0) return clock.timeInMillis
            val next = times.getOrNull(-index - 1) ?: (times.first() + 10080)
            clock.add(Calendar.MINUTE, minOf(30 - minute % 30, next - minute))
        }
        error("No matching time for schedule")
    }
}
