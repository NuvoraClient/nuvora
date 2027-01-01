package dev.nuvora.player

import android.app.AlertDialog
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import androidx.core.widget.doAfterTextChanged
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

internal fun ClockSchedule.json(): JSONObject = when {
    intervalMinutes != null -> JSONObject().put("intervalMinutes",intervalMinutes)
    slots.isNotEmpty() -> JSONObject().put("zone",zone).put("slots",JSONArray(slots.map {
        JSONObject().put("minute",it.minute).put("days",JSONArray(it.days))
    }))
    else -> JSONObject().put("cron",cron).put("zone",zone)
}

internal fun JSONObject.clockSchedule(key:String):ClockSchedule? = optJSONObject(key)?.let { plan ->
    when {
        plan.has("intervalMinutes") -> {
            require(plan.length()==1)
            ClockSchedule(intervalMinutes=plan.getInt("intervalMinutes"))
        }
        plan.has("slots") -> {
            val slots=plan.getJSONArray("slots")
            require(plan.length()==2 && slots.length() in 1..64)
            ClockSchedule(zone=plan.getString("zone"),slots=List(slots.length()) { i ->
                val row=slots.getJSONObject(i)
                val days=row.getJSONArray("days")
                require(days.length() in 1..7)
                ClockSlot(row.getInt("minute"),List(days.length(),days::getInt))
            })
        }
        else -> ClockSchedule(plan.getString("cron"),plan.getString("zone"))
    }
}

private val weekdays = listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat")
private val order = listOf(1,2,3,4,5,6,0)
private fun digits(value:Int) = value.toString().padStart(2,'0')
private fun List<Int>.weekLabel() = if(size==7) "Every day" else order.filter { it in this }.joinToString(", ") { weekdays[it] }
private fun unit(minutes:Int) = when {
    minutes%1440==0 -> 1440
    minutes%60==0 -> 60
    else -> 1
}
private fun frequency(minutes:Int,scale:Int=unit(minutes)):String {
    val n=minutes/scale
    val name=when(scale){1440->"day";60->"hour";else->"minute"}
    return "Every $n $name"+if(n==1)"" else "s"
}

internal fun ClockSchedule.label(twelve:Boolean):String {
    intervalMinutes?.let { return frequency(it) }
    if(expression)return "$cron · $zone"
    return rows.joinToString(" · ") {
        val h=it.minute/60
        val m=digits(it.minute%60)
        val time=when {
            hourly -> "Hourly at :$m"
            twelve -> "${(h+11)%12+1}:$m "+if(h<12)"AM" else "PM"
            else -> digits(h)+":"+m
        }
        it.days.weekLabel()+" · "+time
    }+" · "+zone
}

// A single focus stop opens a draft. Cancelling leaves the parent form untouched.
internal class ScheduleEditor(private val design:Design, private val title:String,
    initial:Int, plan:ClockSchedule? = null, private val backup:Boolean = false,
    private val advanced:Boolean = !backup, private val last:Long = 0,
    private val cronEnabled:Boolean = true, private val onDevice:Boolean = true) {
    var interval = initial
        private set
    var schedule = plan
        private set
    private val twelve get() = !design.options.use24Hour(design.context)
    private val scale get() = if(backup)1440 else 60
    private fun summary() = schedule?.label(twelve) ?: if(interval==0)"Manual only" else frequency(interval*scale,scale)
    val button = design.button("") { edit() }.apply { maxLines=4 }
    init { update() }
    private fun update() { button.text = design.context.getString(R.string.schedule_summary,title,summary()) }

    private fun pick(label:String,values:List<String>,selected:Int,apply:(Int)->Unit) {
        AlertDialog.Builder(design.context).setTitle(label)
            .setSingleChoiceItems(values.toTypedArray(),selected) { dialog,index ->
                dialog.dismiss()
                apply(index)
            }.setNegativeButton("Cancel",null).show()
    }

    private fun custom(minutes:Int,apply:(Int)->Unit) = with(design) {
        val units=listOf(1,60,1440)
        val labels=listOf("Minutes","Hours","Days")
        var index=units.indexOf(unit(minutes))
        val input=EditText(context).apply {
            inputType=InputType.TYPE_CLASS_NUMBER
            setText(context.getString(R.string.managed_number,minutes/units[index]))
            setSelectAllOnFocus(true)
        }
        val unitButton=button(labels[index]) {}
        unitButton.setOnClickListener {
            pick("Unit",labels,index) { index=it;unitButton.text=labels[it] }
        }
        val panel=column().apply {
            setPadding(dp(20),dp(8),dp(20),dp(8))
            stack(input)
            stack(unitButton)
        }
        val dialog=AlertDialog.Builder(context).setTitle("Every 15 minutes to 30 days")
            .setView(panel).setPositiveButton("Apply",null).setNegativeButton("Cancel",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val amount=input.text.toString().toIntOrNull()
            val factor=units[index]
            if(amount==null || amount !in (if(factor==1)15 else 1)..43200/factor)
                input.error="Enter a whole number between ${if(factor==1)15 else 1} and ${43200/factor}"
            else { dialog.dismiss(); apply(amount*factor) }
        }
    }

    fun edit(intro:android.view.View?=null, present:(AlertDialog.Builder)->AlertDialog={it.show()},
             saved:(()->Unit)?=null):Unit = with(design) {
        val existing = schedule
        val fixed = if(advanced)"Times by weekday" else "At a set time"
        val cronMode="Cron expression"
        var expression=existing?.cron?.takeIf { it.isNotEmpty() } ?: "0 3 * * *"
        var mode = when {
            existing?.expression==true -> cronMode
            existing?.hourly==true -> "Hourly"
            existing!=null && existing.intervalMinutes==null -> fixed
            interval == 0 -> "Manual only"
            else -> "Regular interval"
        }
        var minutes=existing?.intervalMinutes ?: (interval.coerceAtLeast(1)*scale)
        val slots=existing?.rows?.takeIf { it.isNotEmpty() }?.toMutableList() ?: mutableListOf(ClockSlot(180,order))
        val local=TimeZone.getDefault().id
        var zone=existing?.takeIf { it.intervalMinutes==null }?.zone ?: local
        fun draft():ClockSchedule? {
            if(mode==cronMode) {
                require(expression.isNotBlank()) { "Enter a cron expression." }
                return ClockSchedule(expression.trim(),zone)
            }
            if(mode=="Regular interval" && advanced && (minutes%60!=0 || minutes>1440))
                return ClockSchedule(intervalMinutes=minutes)
            if(mode!="Hourly" && mode!=fixed) return null
            if(mode==fixed && slots.size>1) return ClockSchedule(zone=zone,slots=slots.toList())
            val slot=slots.first()
            val h=if(mode=="Hourly") "*" else (slot.minute/60).toString()
            val week=if(slot.days.size==7) "*" else slot.days.joinToString(",")
            return ClockSchedule("${slot.minute%60} $h * * $week",zone)
        }
        val box=column().apply { setPadding(dp(20),dp(8),dp(20),dp(8)) }
        val modes=listOfNotNull("Manual only".takeUnless { backup },"Regular interval",fixed,"Hourly",cronMode.takeIf { cronEnabled })
        val notice=text("",14).apply {isFocusable=tv}
        val form=column()
        lateinit var repeat:Button
        var saveButton:Button?=null
        fun refresh() {
            val rule=try { draft() } catch(error:IllegalArgumentException) {
                if(mode==cronMode)notice.text=error.message else notice.setText(R.string.schedule_gap)
                saveButton?.isEnabled=false
                return
            }
            saveButton?.isEnabled=true
            if(mode=="Manual only") { notice.setText(R.string.schedule_off);return }
            if(backup && rule==null) { notice.setText(R.string.schedule_from_last);return }
            val now=System.currentTimeMillis()
            val timed=mode!="Regular interval"
            val display=TimeZone.getTimeZone(if(timed)zone else local)
            var from=if(!timed && last>0)last*1000 else now
            val dates=List(if(backup && mode!=cronMode)1 else 3) {
                from=maxOf(now,rule?.next(from) ?: (from+minutes*60000L))
                options.stamp(context,from,display,now)
            }
            val format=when {
                backup && mode!=cronMode -> R.string.schedule_next
                !timed && last==0L -> R.string.schedule_estimate
                else -> R.string.schedule_runs
            }
            notice.text=context.getString(format,display.id,dates.joinToString("\n"))
        }
        fun render() {
            form.removeAllViews()
            repeat.text=context.getString(R.string.schedule_repeat,mode)
            refresh()
            if(mode=="Regular interval") {
                val values=(1..(if(backup)30 else 24)).map { frequency(it*scale,scale) }
                val label=if(minutes%scale==0 && minutes/scale in 1..values.size) values[minutes/scale-1] else frequency(minutes)
                form.stack(button(label) {
                    pick("Interval",values,values.indexOf(label)) {
                        minutes=(it+1)*scale
                        render()
                    }
                })
                if(advanced)form.stack(button("Custom interval") {
                    custom(minutes){ value -> minutes=value;render() }
                })
                return
            }
            if(mode=="Manual only")return
            fun number(label:String,value:Int,values:List<String>,change:(Int)->Unit):Button =
                button(context.getString(R.string.schedule_unit,label,values[value])) {
                    pick(label,values,value){ change(it);render() }
                }
            if(mode==cronMode) {
                val hint="Minute · Hour (0–23) · Day of month · Month · Weekday (0 or 7 = Sun)"
                val input=EditText(context).apply {
                    setSingleLine()
                    inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    filters=arrayOf(android.text.InputFilter.LengthFilter(512))
                    typeface=android.graphics.Typeface.MONOSPACE
                    contentDescription=cronMode
                    setText(expression)
                    doAfterTextChanged { expression=it.toString(); refresh() }
                }
                form.stack(text(hint,14))
                form.stack(input)
                form.stack(button("Examples") {
                    val choices=listOf("*/15 * * * *","0 8,18 * * MON-FRI","0 3 1 * *")
                    val labels=listOf("Every 15 minutes",
                        if(twelve)"Weekdays at 8:00 AM and 6:00 PM" else "Weekdays at 08:00 and 18:00",
                        if(twelve)"First of the month at 3:00 AM" else "First of the month at 03:00")
                    pick(cronMode,labels,choices.indexOf(expression)) { i->input.setText(choices[i]) }
                })
                form.stack(text("Use * for all values, commas for lists, a hyphen for ranges and / for steps. When both day fields are restricted, either can match.",14))
                if(onDevice)form.stack(text("Android may delay background jobs.",14))
            }
            val count=when(mode){cronMode->0;"Hourly"->1;else->slots.size}
            for(index in 0 until count) {
                val slot=slots[index]
                val hour=slot.minute/60
                val minute=slot.minute%60
                fun time(h:Int,m:Int){slots[index]=slot.copy(minute=h*60+m)}
                if(count>1) form.stack(text("Time ${index+1}",14))
                form.stack(row().apply {
                    if(mode!="Hourly") {
                        if(twelve)flex(number("Hour",hour%12,listOf("12")+(1..11).map(Int::toString)) { time(hour/12*12+it,minute) })
                        else flex(number("Hour",hour,(0..23).map(::digits)) { time(it,minute) })
                    }
                    flex(number("Minute",minute,(0..59).map(::digits)) { time(hour,it) },gap=4)
                    if(mode!="Hourly" && twelve) {
                        val periods=listOf("AM","PM")
                        flex(button(periods[hour/12]) {
                            pick("AM/PM",periods,hour/12){time(hour%12+12*it,minute);render()}
                        },gap=4)
                    }
                })
                form.stack(button(slot.days.weekLabel()) {
                    val checked=BooleanArray(7) { order[it] in slot.days }
                    val dialog=AlertDialog.Builder(context).setTitle("Run on")
                        .setMultiChoiceItems(order.map { weekdays[it] }.toTypedArray(),checked,null)
                        .setNegativeButton("Cancel",null).setPositiveButton("Apply",null).show()
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener applyDays@{
                        val selected=order.filterIndexed { i,_ -> dialog.listView.isItemChecked(i) }
                        if(selected.isEmpty()) { dialog.setTitle("Choose at least one day"); return@applyDays }
                        slots[index]=slot.copy(days=selected)
                        dialog.dismiss()
                        render()
                    }
                })
                if(count>1)form.stack(button("Remove time ${index+1}") { slots.removeAt(index);render() })
            }
            if(advanced && mode==fixed && count<64)form.stack(button("Add time"){
                slots.add(slots.last().copy(minute=(slots.last().minute+60)%1440))
                render()
            })
            form.stack(button(context.getString(R.string.schedule_zone,zone)) {
                val zones=(listOf(local,"UTC",zone)+TimeZone.getAvailableIDs().filter { '/' in it }.sorted()).distinct()
                pick("Time zone",zones,zones.indexOf(zone)) {zone=zones[it];render()}
            })
        }
        repeat=button("") { pick("Repeat",modes,modes.indexOf(mode)) { mode=modes[it];render() } }
        if(intro!=null)box.stack(intro,0)
        box.stack(repeat)
        box.stack(form)
        box.stack(notice)
        render()
        val dialog=present(AlertDialog.Builder(context).setTitle(title).setView(scroll(box))
            .setPositiveButton(if(saved==null)"Apply" else "Save") { _,_ ->
                schedule=draft()
                interval=when(mode) {
                    "Manual only" -> 0
                    "Regular interval" -> if(schedule!=null)1 else minutes/scale
                    fixed -> if(backup)1 else 24
                    else -> 1
                }
                update()
                saved?.invoke()
            }.setNegativeButton("Cancel",null))
        saveButton=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    }
}
