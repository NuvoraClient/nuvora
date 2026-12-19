package dev.nuvora.player

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.core.view.doOnDetach
import kotlinx.coroutines.*

internal fun Design.episodePicker(anchor:View, state:Screen.Playing, model:LibraryModel, save:()->Unit) {
    val scope=MainScope()
    val content=column().apply { setPadding(dp(18),dp(10),dp(18),dp(14)) }
    val dialog=AlertDialog.Builder(context).setTitle("Seasons and episodes")
        .setView(content).setNegativeButton(android.R.string.cancel,null).show()
    dialog.setOnDismissListener { scope.cancel() }
    anchor.doOnDetach { dialog.dismiss() }
    fun display(items:List<Episode>) {
        content.removeAllViews()
        if(items.isEmpty()) { content.stack(text("No other episodes available")); return }
        val bySeason=items.groupBy { it.season }.toSortedMap()
        val tabs=row()
        val episodes=column()
        val visible=scroll(episodes).apply { isFillViewport=false }
        content.stack(HorizontalScrollView(context).apply { addView(tabs,WRAP,WRAP) },0)
        content.stack(visible)
        fun select(season:Int) {
            for(i in 0 until tabs.childCount) {
                val tab=tabs.getChildAt(i)
                tab.isSelected=tab.tag==season
                tab.background=control(if(tab.isSelected) context.getColor(R.color.violet) else surface)
            }
            episodes.removeAllViews()
            visible.scrollTo(0,0)
            val rows=bySeason.getValue(season)
            fun append(offset:Int) {
                for(ep in rows.drop(offset).take(30)) {
                    val playing=state.catalogPlay?.episode?.let { it.season==season && it.number==ep.episode }
                        ?: (ep.id==state.title?.id)
                    val title=if(ep.id==0) ep.title else cleanEpisodeName(ep.title).substringAfterLast(" · ")
                    val button=button("${ep.episode}    $title",playing) {
                        dialog.dismiss()
                        if(!playing) { save(); model.pickEpisode(state,ep) }
                    }.apply { gravity=Gravity.START or Gravity.CENTER_VERTICAL }
                    episodes.stack(button,4)
                }
                if(offset+30<rows.size) episodes.loadAtEnd { append(offset+30) }
            }
            append(0)
        }
        val current=state.catalogPlay?.episode?.season?.takeIf { it in bySeason } ?: items.firstOrNull { it.id==state.title?.id }?.season
            ?: bySeason.firstKey()
        for(season in bySeason.keys) {
            val tab=button("Season $season") { select(season) }.apply { tag=season }
            tabs.addView(tab,LinearLayout.LayoutParams(WRAP,WRAP).apply { marginEnd=dp(6) })
            if(tv && current==season) tab.post { tab.requestFocus() }
        }
        select(current)
    }
    fun load() {
        content.removeAllViews()
        content.stack(skeleton(lines=true))
        scope.launch {
            try {
                val episodes=state.catalogPlay?.film?.episodes?.filter { it.season>0 }?.map {
                    Episode(0,0,it.title,it.season,it.number)
                }
                display(episodes?.takeIf { it.isNotEmpty() } ?: model.availableEpisodes(state))
            } catch(e:Exception) {
                ensureActive()
                content.removeAllViews()
                content.stack(button("Couldn’t load episodes · Retry") { load() })
            }
        }
    }
    load()
}
