package dev.nuvora.player

import android.app.AlertDialog
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.view.View
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

internal fun ClockSchedule.json(): JSONObject = when {
    intervalMinutes != null -> JSONObject().put("intervalMinutes",intervalMinutes)
    rules.isNotEmpty() -> JSONObject().put("zone",zone).put("rules",JSONArray(rules))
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
        plan.has("rules") -> {
            val rules=plan.getJSONArray("rules")
            require(plan.length()==2 && rules.length() in 2..64)
            ClockSchedule(zone=plan.getString("zone"),rules=List(rules.length(),rules::getString))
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
        else -> {
            require(plan.length()==2)
            ClockSchedule(plan.getString("cron"),plan.getString("zone"))
        }
    }
}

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
    return CronBuilder.expressions(this).joinToString(" · ") { CronBuilder.describe(it,twelve) }+" · "+zone
}

// Keep calendar rules and the parent dialog independent until Apply.
internal class ScheduleEditor(private val design:Design, private val title:String,
    initial:Int, plan:ClockSchedule? = null, private val backup:Boolean = false,
    private val version:Int = 4, private val onDevice:Boolean = true, newSchedule:Boolean = false) {
    var interval = initial
        private set
    var schedule = if(newSchedule && initial>0) ClockSchedule("0 3 * * *",TimeZone.getDefault().id) else plan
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

    private fun field(index:Int,part:String,change:(String)->Unit) = with(design) {
        val label=Cron.labels[index]
        val range=Cron.ranges[index]
        val values=range.map { CronBuilder.value(index,it,twelve) }
        val selected=Cron.values(index,part)
        val items=mutableListOf("Any","One value","Pick several","Range or step")
        if(index==4)items.addAll(listOf("Weekdays","Weekends"))
        val current=when {
            part=="*" -> 0
            selected.size==1 -> 1
            ',' in part -> 2
            else -> 3
        }
        pick(label,items,current) { choice ->
            when(choice) {
                0 -> change("*")
                1 -> pick(label,values,selected.first()-range.first) { change((range.first+it).toString()) }
                2 -> {
                    val checked=BooleanArray(values.size){part!="*" && it+range.first in selected}
                    val dialog=AlertDialog.Builder(context).setTitle(label)
                        .setMultiChoiceItems(values.toTypedArray(),checked,null)
                        .setNegativeButton("Cancel",null).setPositiveButton("Apply",null).show()
                    // The adapter only binds visible rows. Initialize the off-screen selections too.
                    checked.forEachIndexed { i,selected -> dialog.listView.setItemChecked(i,selected) }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val picked=range.filter { dialog.listView.isItemChecked(it-range.first) }
                        if(picked.isEmpty())dialog.setTitle("Choose at least one value")
                        else {
                            dialog.dismiss()
                            change(picked.joinToString(","))
                        }
                    }
                }
                3 -> rangeDialog(index,part,change)
                4 -> change("1-5")
                5 -> change("0,6")
            }
        }
    }

    private fun rangeDialog(index:Int,part:String,change:(String)->Unit) = with(design) {
        val range=Cron.ranges[index]
        val previous=Cron.values(index,part)
        var start=if(previous.size==1)range.first else previous.first()
        val endPart=part.substringBefore('/').substringAfter('-',"")
        var end=if(endPart.isNotEmpty() && ',' !in part)
            Cron.values(index,endPart).first().coerceAtLeast(start) else range.last
        var step=part.substringAfter('/',"").toIntOrNull()?.coerceIn(1,range.count()) ?: 1
        val from=button("") {}
        val through=button("") {}
        val every=button("") {}
        val preview=text("",14)
        fun name(n:Int)=CronBuilder.value(index,n,twelve)
        fun updateRange() {
            from.text=context.getString(R.string.schedule_from,name(start))
            through.text=context.getString(R.string.schedule_through,name(end))
            every.text=context.getString(R.string.schedule_step,if(step==1)"Every value" else "Every $step")
            val rule=CronBuilder.span(index,start,end,step)
            preview.text=Cron.values(index,rule).joinToString(", ") { name(it) }
        }
        from.setOnClickListener {
            pick("From",range.map(::name),start-range.first) {
                start=range.first+it
                if(end<start)end=range.last
                updateRange()
            }
        }
        through.setOnClickListener {
            pick("Through",(start..range.last).map(::name),end-start) { end=start+it;updateRange() }
        }
        every.setOnClickListener {
            pick("Step",(1..range.count()).map { if(it==1)"Every value" else "Every $it" },step-1) {
                step=it+1
                updateRange()
            }
        }
        updateRange()
        val box=column().apply {
            setPadding(dp(20),dp(4),dp(20),dp(12))
            stack(from)
            stack(through)
            stack(every)
            stack(preview)
        }
        AlertDialog.Builder(context).setTitle(Cron.labels[index]).setView(scroll(box))
            .setNegativeButton("Cancel",null).setPositiveButton("Apply") { _,_ ->
                change(CronBuilder.span(index,start,end,step))
            }.show()
    }

    private fun expression(value:String,change:(String)->Unit) = with(design) {
        val input=EditText(context).apply {
            setSingleLine()
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters=arrayOf(android.text.InputFilter.LengthFilter(512))
            typeface=android.graphics.Typeface.MONOSPACE
            contentDescription="Cron expression"
            setText(value)
        }
        val box=column().apply {
            setPadding(dp(20),dp(8),dp(20),dp(8))
            stack(text("Minute · Hour (0–23) · Day of month · Month · Weekday",14))
            stack(input)
        }
        val panel=AlertDialog.Builder(context).setTitle("Cron expression").setView(box)
            .setNegativeButton("Cancel",null).setPositiveButton("Apply",null).show()
        panel.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val next=input.text.toString().trim()
            try {
                Cron(next)
                panel.dismiss()
                change(next)
            } catch(e:IllegalArgumentException) { input.error=e.message }
        }
    }

    fun edit(intro:View?=null, present:(AlertDialog.Builder)->AlertDialog={it.show()},
             saved:(()->Unit)?=null):Unit = with(design) {
        val existing=schedule
        var enabled=backup || interval>0
        var keepInterval=enabled && (existing==null || existing.intervalMinutes!=null)
        val original=CronBuilder.expressions(existing)
        val rules=original.toMutableList()
        val local=TimeZone.getDefault().id
        var zone=existing?.takeIf { it.intervalMinutes==null }?.zone ?: local
        val box=column().apply { setPadding(dp(18),dp(6),dp(18),dp(10)) }
        val form=column()
        val notice=text("",14).apply { isFocusable=tv }
        var apply:Button?=null
        var draft:ClockSchedule?=null
        var period=interval

        fun build():ClockSchedule {
            if(existing!=null && existing.zone==zone && rules==original && existing.intervalMinutes==null)return existing
            require(rules.distinct().size==rules.size) { "Two rules are identical. Change or remove one." }
            if(rules.size==1) {
                val value=ClockSchedule(rules.single(),zone)
                require(version>=3 || !value.expression) { "Update Nuvora Server for this schedule." }
                return value
            }
            if(version<4) {
                val slots=rules.map { ClockSchedule(it,zone) }
                require(slots.all { !it.expression && !it.hourly }) { "Update Nuvora Server to combine these rules." }
                return ClockSchedule(zone=zone,slots=slots.flatMap { it.rows })
            }
            return ClockSchedule(zone=zone,rules=rules.toList())
        }
        fun preview() {
            apply?.isEnabled=true
            when {
                !enabled -> { draft=null; period=0; notice.setText(R.string.schedule_off) }
                keepInterval -> { draft=existing;period=interval;notice.setText(R.string.schedule_from_last) }
                else -> try {
                    val next=build()
                    val now=System.currentTimeMillis()
                    var from=now
                    val display=TimeZone.getTimeZone(zone)
                    val dates=List(3) { from=next.next(from);options.stamp(context,from,display,now) }
                    notice.text=context.getString(R.string.schedule_runs,display.id,dates.joinToString("\n"))
                    draft=next
                    period=if(next==existing)interval else 1
                } catch(e:IllegalArgumentException) {
                    notice.text=e.message?.takeUnless { it=="Failed requirement." } ?: "Check the selected dates and times."
                    apply?.isEnabled=false
                }
            }
        }
        fun render(focus:String?=null) {
            form.removeAllViews()
            fun control(label:String,key:String,action:()->Unit)=button(label,click=action).apply {
                maxLines=3
                if(tv && key==focus)post { requestFocus() }
            }
            if(!backup)form.stack(control(if(enabled)"Automatic refresh · On" else "Automatic refresh · Off","enabled") {
                enabled=!enabled
                render("enabled")
            },0)
            if(enabled && keepInterval) {
                form.stack(text(summary()+" after the last successful run.",15))
                form.stack(control("Build a calendar schedule","build") {keepInterval=false;render("0-0")})
            } else if(enabled) {
                rules.forEachIndexed { i,rule ->
                    val parts=Cron.parts(rule)
                    val heading=if(rules.size>1)"Rule ${i+1} · " else ""
                    form.stack(text(heading+CronBuilder.describe(rule,twelve),16),14)
                    fun editRule(value:String,key:String){rules[i]=value;render(key)}
                    fun fieldButton(n:Int):Button {
                        val key="$i-$n"
                        return control(Cron.labels[n]+" · "+CronBuilder.label(n,parts[n],twelve),key) {
                            field(n,parts[n]) { part ->
                                editRule(parts.toMutableList().apply { this[n]=part }.joinToString(" "),key)
                            }
                        }
                    }
                    form.stack(row().apply {flex(fieldButton(0));flex(fieldButton(1),gap=6)},6)
                    form.stack(fieldButton(2),6)
                    form.stack(row().apply {flex(fieldButton(3));flex(fieldButton(4),gap=6)},6)
                    form.stack(row().apply {
                        flex(control("Cron · $rule","expr$i") {expression(rule) {editRule(it,"expr$i")}})
                        if(rules.size>1)flex(control("Remove rule ${i+1}","remove$i") {
                            rules.removeAt(i);render("0-0")
                        },gap=6)
                    },6)
                }
                if(rules.size<64 && version>=4)form.stack(control("Add rule","add") {
                    val hour=(listOf(18,9,3)+(0..23)).firstOrNull { "0 $it * * *" !in rules } ?: 3
                    rules.add("0 $hour * * *")
                    render("${rules.lastIndex}-0")
                })
                form.stack(control(context.getString(R.string.schedule_zone,zone),"zone") {
                    val zones=(listOf(local,"UTC",zone)+TimeZone.getAvailableIDs().filter { '/' in it }.sorted()).distinct()
                    pick("Time zone",zones,zones.indexOf(zone)) {zone=zones[it];render("zone")}
                })
                if(onDevice && intro==null)form.stack(text("Android may delay background jobs.",14))
            }
            preview()
        }
        if(intro!=null)box.stack(intro,0)
        box.stack(form)
        box.stack(notice)
        render()
        val dialog=present(AlertDialog.Builder(context).setTitle(title).setView(scroll(box))
            .setPositiveButton(if(saved==null)"Apply" else "Save") { _,_ ->
                schedule=draft
                interval=period
                update()
                saved?.invoke()
            }.setNegativeButton("Cancel",null))
        apply=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        preview()
    }
}
