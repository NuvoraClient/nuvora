package dev.nuvora.player

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

// Keep the numeric, name and wildcard semantics aligned with core/cron.ts.
internal class Cron(expression:String) {
    private val minutes:Set<Int>
    private val hours:Set<Int>
    private val days:Set<Int>
    private val months:Set<Int>
    private val week:Set<Int>
    private val either:Boolean

    companion object {
        val simple=Regex("""([0-9]|[1-5][0-9]) (\*|[0-9]|1[0-9]|2[0-3]) \* \* (\*|[0-6](?:,[0-6]){0,6})""")
        private val characters=Regex("""[a-zA-Z0-9@*,/ \t-]{1,512}""")
        private val digits=Regex("[0-9]{1,2}")
        private val monthNames="JAN FEB MAR APR MAY JUN JUL AUG SEP OCT NOV DEC".split(" ")
        private val dayNames="SUN MON TUE WED THU FRI SAT".split(" ")
        private val lengths=listOf(31,29,31,30,31,30,31,31,30,31,30,31)
        private const val MINUTE=60000L
        private const val HOUR=60*MINUTE
        private const val DAY=24*HOUR
        val labels = listOf("Minutes", "Hours", "Day of month", "Month", "Weekday")
        val ranges = listOf(0..59, 0..23, 1..31, 1..12, 0..6)
        fun values(index:Int,part:String):List<Int> {
            val names=when(index) { 3 -> monthNames; 4 -> dayNames; else -> emptyList() }
            val range=if(index==4) 0..7 else ranges[index]
            return field(part,range,labels[index],names).map { if(index==4) it%7 else it }.distinct().sorted()
        }

        fun parts(expression:String):List<String> {
            require(characters.matches(expression)) { "Enter a five-field schedule without a command." }
            val upper=expression.trim().uppercase(Locale.ROOT)
            val fields=when(upper) {
                "@YEARLY","@ANNUALLY" -> "0 0 1 1 *"
                "@MONTHLY" -> "0 0 1 * *"
                "@WEEKLY" -> "0 0 * * 0"
                "@DAILY","@MIDNIGHT" -> "0 0 * * *"
                "@HOURLY" -> "0 * * * *"
                else -> upper
            }.split(Regex("[ \t]+"))
            require(fields.size==5) { "Enter minute, hour, day of month, month and weekday." }
            return fields
        }

        private fun field(text:String,range:IntRange,label:String,names:List<String> = emptyList()):Set<Int> {
            fun invalid():Nothing = throw IllegalArgumentException("Check $label (${range.first}–${range.last}).")
            fun number(s:String):Int {
                val index=names.indexOf(s)
                if(index>=0)return index+range.first
                if(!digits.matches(s))invalid()
                return s.toInt().takeIf { it in range } ?: invalid()
            }
            val parts=text.split(',')
            if(parts.distinct().size!=parts.size)invalid()
            return buildSet {
                for(item in parts) {
                    val base=item.substringBefore('/')
                    val step=if('/' in item) {
                        val n=item.substringAfter('/')
                        if(!digits.matches(n))invalid()
                        n.toInt().takeIf { it in 1..range.count() } ?: invalid()
                    } else 1
                    val start=if(base=="*")range.first else number(base.substringBefore('-'))
                    val end=when {
                        '-' in base -> number(base.substringAfter('-'))
                        base=="*" || '/' in item -> range.last
                        else -> start
                    }
                    if(start>end)invalid()
                    for(value in start..end step step)add(value)
                }
            }
        }

    }

    init {
        val fields=parts(expression)
        minutes=field(fields[0],0..59,"minutes")
        hours=field(fields[1],0..23,"hours")
        days=field(fields[2],1..31,"day of month")
        months=field(fields[3],1..12,"month",monthNames)
        week=field(fields[4],0..7,"weekday",dayNames).map { it%7 }.toSet()
        either=!fields[2].startsWith('*') && !fields[4].startsWith('*')
        require(either || months.any { days.min()<=lengths[it-1] }) { "That day does not exist in the selected months." }
    }

    private fun matches(day:Calendar):Boolean {
        if(day.get(Calendar.MONTH)+1 !in months)return false
        val date=day.get(Calendar.DAY_OF_MONTH) in days
        val dow=day.get(Calendar.DAY_OF_WEEK)-1 in week
        return if(either)date||dow else date&&dow
    }

    fun next(after:Long,zone:TimeZone):Long {
        val first=(after/MINUTE+1)*MINUTE
        val local=GregorianCalendar(zone).apply { timeInMillis=first }
        // Enumerate possible dates on a UTC calendar, then test actual instants
        // in the chosen zone. Repeated wall minutes have two distinct instants.
        val day=GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(local.get(Calendar.YEAR),local.get(Calendar.MONTH),local.get(Calendar.DAY_OF_MONTH))
        }
        // Match the server's two 28-year cycles, including century leap-year exceptions.
        repeat(56*366+1) {
            if(matches(day)) {
                val midnight=day.timeInMillis
                var time=maxOf(first,midnight-14*HOUR)
                while(time<midnight+DAY+14*HOUR) {
                    local.timeInMillis=time
                    val minute=local.get(Calendar.MINUTE)
                    val step=30-minute%30
                    if(local.get(Calendar.YEAR)==day.get(Calendar.YEAR) &&
                        local.get(Calendar.DAY_OF_YEAR)==day.get(Calendar.DAY_OF_YEAR) &&
                        local.get(Calendar.HOUR_OF_DAY) in hours) {
                        for(i in 0 until step)if(minute+i in minutes)return time+i*MINUTE
                    }
                    time+=step*MINUTE
                }
            }
            day.add(Calendar.DAY_OF_YEAR,1)
        }
        throw IllegalArgumentException("No matching local time for this schedule.")
    }
}
