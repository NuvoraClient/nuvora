package dev.nuvora.player

import android.content.Context
import android.icu.text.DateTimePatternGenerator
import android.icu.util.ULocale
import android.text.format.DateFormat
import android.text.format.DateUtils
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal val clockFormats = listOf("Automatic","AM/PM","24-hour")

private val regionalClocks=java.util.concurrent.ConcurrentHashMap<String,Boolean>()

// The display zone is independent of the zone pinned to a schedule.
internal fun JSONObject.use24Hour(context: Context, zone: String = TimeZone.getDefault().id): Boolean =
    when (optString("clockFormat")) {
        "AM/PM" -> false
        "24-hour" -> true
        else -> runCatching {
            regionalClocks.getOrPut(zone) {
                val region = android.icu.util.TimeZone.getRegion(zone)
                require(region.length == 2)
                val locale = ULocale.addLikelySubtags(ULocale("und_$region"))
                DateTimePatternGenerator.getInstance(locale).getBestPattern("jm").any { it == 'H' || it == 'k' }
            }
        }.getOrElse { DateFormat.is24HourFormat(context) }
    }

internal fun JSONObject.clock(context: Context, zone: TimeZone = TimeZone.getDefault()) =
    SimpleDateFormat(if (use24Hour(context)) "HH:mm" else "h:mm a",Locale.US).apply { timeZone = zone }

internal val Design.hourFlag get() =
    if(options.use24Hour(context)) DateUtils.FORMAT_24HOUR else DateUtils.FORMAT_12HOUR

internal fun JSONObject.stamp(context:Context, millis:Long, zone:TimeZone = TimeZone.getDefault(),
                              now:Long=System.currentTimeMillis()): String {
    val day = Calendar.getInstance(zone).apply { timeInMillis = now }
    val target = Calendar.getInstance(zone).apply { timeInMillis = millis }
    val sameYear = day.get(Calendar.YEAR) == target.get(Calendar.YEAR)
    day.add(Calendar.DAY_OF_YEAR,-1)
    val label = listOf("Yesterday","Today","Tomorrow").firstOrNull {
        val match = day.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
            day.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)
        day.add(Calendar.DAY_OF_YEAR,1)
        match
    } ?: SimpleDateFormat(if(sameYear) "EEE d MMM" else "EEE d MMM yyyy",Locale.getDefault())
        .apply { timeZone=zone }.format(Date(millis))
    return label + " at " + clock(context,zone).format(Date(millis))
}

internal fun android.widget.TextView.refreshDates(render:()->String) {
    val update=object:Runnable {
        override fun run() {
            removeCallbacks(this)
            text=render()
            val midnight=Calendar.getInstance().apply {
                add(Calendar.DAY_OF_YEAR,1)
                set(Calendar.HOUR_OF_DAY,0)
                set(Calendar.MINUTE,0)
                set(Calendar.SECOND,0)
                set(Calendar.MILLISECOND,0)
            }
            postDelayed(this,(midnight.timeInMillis-System.currentTimeMillis()).coerceAtLeast(100))
        }
    }
    text=render()
    addOnAttachStateChangeListener(object:android.view.View.OnAttachStateChangeListener {
        private val listener=android.view.ViewTreeObserver.OnWindowFocusChangeListener { if(it)update.run() }
        override fun onViewAttachedToWindow(view:android.view.View) {
            viewTreeObserver.addOnWindowFocusChangeListener(listener)
            update.run()
        }
        override fun onViewDetachedFromWindow(view:android.view.View) {
            viewTreeObserver.removeOnWindowFocusChangeListener(listener)
            removeCallbacks(update)
        }
    })
}

internal fun Design.jobDetails(entries:List<Pair<String,Long>>) = text("",14).apply {
    var full=false
    fun label():String {
        val zone=TimeZone.getDefault()
        val date=SimpleDateFormat(if(options.use24Hour(context)) "EEE d MMM yyyy HH:mm:ss" else "EEE d MMM yyyy h:mm:ss a",Locale.US).apply { timeZone=zone }
        return entries.joinToString("\n") { (name,time) ->
            name+" "+when {
                time==0L -> "due now"
                full -> date.format(Date(time*1000))+" · "+zone.id
                else -> options.stamp(context,time*1000)
            }
        }
    }
    refreshDates(::label)
    setTextColor(accent)
    isFocusable=true
    setOnClickListener { full=!full;text=label() }
}
