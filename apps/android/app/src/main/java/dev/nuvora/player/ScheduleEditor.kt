package dev.nuvora.player

import android.app.AlertDialog
import android.widget.Button
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject

internal fun ClockSchedule.json() = JSONObject().put("cron",cron).put("zone",zone)
internal fun JSONObject.clockSchedule(key:String):ClockSchedule? = optJSONObject(key)?.let {
    ClockSchedule(it.getString("cron"),it.getString("zone"))
}
private val weekdays = listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat")
private fun digits(value:Int) = value.toString().padStart(2,'0')

internal fun ClockSchedule.label():String {
    val repeat = if (days.size == 7) "Every day" else days.joinToString(", ") { weekdays[it] }
    val time = hour?.let { digits(it)+":"+digits(minute) } ?: "Hourly at :"+digits(minute)
    return "$repeat · $time · $zone"
}

// A single focus stop opens a draft. Cancelling leaves the parent form untouched.
internal class ScheduleEditor(private val design:Design, private val title:String,
    initial:Int, plan:ClockSchedule? = null, private val backup:Boolean = false) {
    var interval = initial
        private set
    var schedule = plan
        private set
    private fun summary() = schedule?.label() ?: when(interval) {
        0 -> "Manual only"
        else -> "Every $interval " + (if(backup)"day" else "hour") + (if(interval==1)"" else "s")
    }
    val button = design.button("") { edit() }.apply { maxLines=4 }
    init { update() }
    private fun update() { button.text = design.context.getString(R.string.schedule_summary,title,summary()) }

    fun edit(intro:android.view.View?=null, present:(AlertDialog.Builder)->AlertDialog={it.show()},
             saved:(()->Unit)?=null):Unit = with(design) {
        val existing = schedule
        var mode = when {
            existing != null -> if(existing.hour == null) "Hourly" else "At a set time"
            interval == 0 -> "Manual only"
            else -> "Regular interval"
        }
        var period = interval.coerceAtLeast(1)
        var hour = existing?.hour ?: 3
        var minute = existing?.minute ?: 0
        val order = listOf(1,2,3,4,5,6,0)
        val days = (existing?.days ?: order).toMutableSet()
        val local = TimeZone.getDefault().id
        var zone = existing?.zone ?: local
        fun draft():ClockSchedule? {
            if (mode!="Hourly" && mode!="At a set time") return null
            val h = if(mode=="Hourly") "*" else hour.toString()
            val week = if(days.size==7) "*" else order.filter { it in days }.joinToString(",")
            return ClockSchedule("$minute $h * * $week",zone)
        }
        val box=column().apply { setPadding(dp(20),dp(8),dp(20),dp(8)) }
        val modes=listOfNotNull("Manual only".takeUnless { backup },"Regular interval","At a set time","Hourly")
        fun pick(label:String,values:List<String>,selected:Int,apply:(Int)->Unit) {
            AlertDialog.Builder(context).setTitle(label)
                .setSingleChoiceItems(values.toTypedArray(),selected) { dialog,index ->
                    dialog.dismiss()
                    apply(index)
                }.setNegativeButton("Cancel",null).show()
        }
        val notice=text("",14)
        val form=column()
        lateinit var repeat:Button
        fun render() {
            form.removeAllViews()
            repeat.text=context.getString(R.string.schedule_repeat,mode)
            val rule=draft()
            if(rule==null) {
                if(mode=="Regular interval") {
                    val values=(1..(if(backup)30 else 24)).map {
                        "Every $it " + (if(backup)"day" else "hour") + (if(it==1)"" else "s")
                    }
                    val intervalButton=button(values[period-1]) {}
                    intervalButton.setOnClickListener {
                        pick("Interval",values,period-1) { period=it+1;intervalButton.text=values[it] }
                    }
                    form.stack(intervalButton)
                }
                notice.text=if(mode=="Manual only")"Automatic updates are off." else "Count from the last successful run."
                return
            }
            fun refresh() {
                val current=requireNotNull(draft())
                val date=SimpleDateFormat("EEE, d MMM · HH:mm",Locale.getDefault())
                date.timeZone=TimeZone.getTimeZone(zone)
                notice.text=context.getString(R.string.schedule_next,date.format(Date(current.next(System.currentTimeMillis()))),zone)
            }
            fun number(label:String,value:Int,limit:Int,change:(Int)->Unit):Button {
                val field=button(context.getString(R.string.schedule_unit,label,digits(value))) {}
                var index=value
                field.setOnClickListener {
                    pick(label,(0 until limit).map(::digits),index) {
                        change(it)
                        index=it
                        field.text=context.getString(R.string.schedule_unit,label,digits(it))
                        refresh()
                    }
                }
                return field
            }
            form.stack(row().apply {
                if(mode!="Hourly")flex(number("Hour",hour,24) { hour=it })
                flex(number("Minute",minute,60) { minute=it },gap=4)
            })
            val week=button("") {}
            fun labelDays() {
                week.text=if(days.size==7)"Every day" else order.filter { it in days }.joinToString(", ") { weekdays[it] }
            }
            labelDays()
            week.setOnClickListener {
                val checked=BooleanArray(7) { order[it] in days }
                val dialog=AlertDialog.Builder(context).setTitle("Run on")
                    .setMultiChoiceItems(order.map { weekdays[it] }.toTypedArray(),checked,null)
                    .setNegativeButton("Cancel",null).setPositiveButton("Apply",null).show()
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener applyDays@{
                    val selected=order.filterIndexed { i,_ -> dialog.listView.isItemChecked(i) }
                    if(selected.isEmpty()) { dialog.setTitle("Choose at least one day"); return@applyDays }
                    days.clear()
                    days.addAll(selected)
                    labelDays()
                    refresh()
                    dialog.dismiss()
                }
            }
            form.stack(week)
            val zones=listOf(zone,local,"UTC").distinct()
            if(zones.size>1) {
                val location=button(context.getString(R.string.schedule_zone,zone)) {}
                location.setOnClickListener {
                    pick("Time zone",zones,zones.indexOf(zone)) {
                        zone=zones[it]
                        location.text=context.getString(R.string.schedule_zone,zone)
                        refresh()
                    }
                }
                form.stack(location)
            }
            refresh()
        }
        repeat=button("") { pick("Repeat",modes,modes.indexOf(mode)) { mode=modes[it];render() } }
        if(intro!=null)box.stack(intro,0)
        box.stack(repeat)
        box.stack(form)
        box.stack(notice)
        render()
        present(AlertDialog.Builder(context).setTitle(title).setView(scroll(box))
            .setPositiveButton(if(saved==null)"Apply" else "Save") { _,_ ->
                schedule=draft()
                interval=when(mode) { "Manual only" -> 0; "Regular interval" -> period; "At a set time" -> if(backup)1 else 24; else -> 1 }
                update()
                saved?.invoke()
            }.setNegativeButton("Cancel",null))
    }
}
