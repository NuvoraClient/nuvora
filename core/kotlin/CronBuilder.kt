package dev.nuvora.player

// The editor reads individual fields so changing one leaves the others intact,
// even while a draft date (for example 31 February) still needs correcting.
internal object CronBuilder {
    private val months = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(" ")
    private val weekdays = "Sun Mon Tue Wed Thu Fri Sat".split(" ")
    private fun digits(n:Int) = n.toString().padStart(2,'0')
    private fun hour(h:Int,twelve:Boolean) = if(twelve) ((h+11)%12+1).toString() else digits(h)
    private fun period(h:Int,twelve:Boolean) = if(!twelve) "" else if(h<12) " AM" else " PM"

    fun value(index:Int,n:Int,twelve:Boolean) = when(index) {
        0 -> digits(n)
        1 -> hour(n,twelve)+period(n,twelve)
        3 -> months[n-1]
        4 -> weekdays[n]
        else -> n.toString()
    }

    fun expressions(plan:ClockSchedule?):List<String> = when {
        plan==null || plan.intervalMinutes!=null -> listOf("0 3 * * *")
        plan.rules.isNotEmpty() -> plan.rules
        plan.cron.isNotEmpty() -> listOf(plan.cron)
        else -> plan.slots.map {
            val days=if(it.days.size==7)"*" else it.days.joinToString(",")
            "${it.minute%60} ${it.minute/60} * * $days"
        }
    }

    fun span(index:Int,from:Int,to:Int,step:Int):String {
        val range=Cron.ranges[index]
        val base=when {
            from==range.first && to==range.last -> "*"
            from==to -> from.toString()
            else -> "$from-$to"
        }
        return if(step==1 || from==to) base else "$base/$step"
    }

    fun label(index:Int,part:String,twelve:Boolean):String {
        if(part=="*")return "Any"
        val numbers=Cron.values(index,part)
        if(index==4) {
            if(numbers==listOf(1,2,3,4,5))return "Weekdays"
            if(numbers==listOf(0,6))return "Weekends"
        }
        if(part.startsWith("*/") && ',' !in part)return "Every "+part.drop(2)
        fun name(n:Int)=value(index,n,twelve)
        if(numbers.size>2 && numbers.last()-numbers.first()==numbers.size-1)
            return name(numbers.first())+"–"+name(numbers.last())
        return numbers.joinToString(", ") { name(it) }
    }

    fun describe(expression:String,twelve:Boolean):String {
        val parts=Cron.parts(expression)
        fun field(i:Int)=label(i,parts[i],twelve)
        val minutes=Cron.values(0,parts[0])
        val hours=Cron.values(1,parts[1])
        val dates=parts[2]!="*"
        val days=parts[4]!="*"
        fun time(h:Int,m:Int)=hour(h,twelve)+":"+digits(m)+period(h,twelve)
        val step=if(parts[0]=="*")1 else parts[0].removePrefix("*/").toIntOrNull() ?: 0
        val regular=step>0 && 60%step==0 && (parts[0]=="*" || parts[0].startsWith("*/"))
        return buildString {
            if(minutes.size*hours.size<=4) {
                append("At ")
                append(hours.flatMap { h->minutes.map { m->time(h,m) } }.joinToString(", "))
            } else {
                append(when {
                    regular -> if(step==1)"Every minute" else "Every $step minutes"
                    minutes.size==1 -> "At minute "+digits(minutes.first())
                    field(0).startsWith("Every") -> "At minutes "+minutes.joinToString(", ",transform=::digits)
                    else -> "At minutes "+field(0)
                })
                if(parts[1]=="*") { if(!regular)append(" of every hour") }
                else if(regular && hours.last()-hours.first()==hours.size-1)
                    append(" from "+time(hours.first(),minutes.first())+" to "+time(hours.last(),minutes.last()))
                else if(field(1).startsWith("Every"))append(", "+field(1).lowercase()+" hours")
                else append(" during "+field(1)+if(twelve)"" else " h")
            }
            if(!dates && !days && parts[1]!="*")append(" every day")
            if(dates)append(if(field(2).startsWith("Every"))", "+field(2).lowercase()+" days of the month" else " on day "+field(2))
            if(days) {
                append(if(!dates)" on " else if(parts[2].startsWith("*")||parts[4].startsWith("*"))" and " else " or ")
                append(when {
                    field(4).startsWith("Week") -> field(4).lowercase()
                    field(4).startsWith("Every") -> Cron.values(4,parts[4]).joinToString(", ") { weekdays[it] }
                    else -> field(4)
                })
            }
            if(parts[3]!="*")append(if(field(3).startsWith("Every"))", "+field(3).lowercase()+" months" else " in "+field(3))
        }
    }
}
