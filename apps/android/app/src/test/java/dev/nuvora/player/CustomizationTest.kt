package dev.nuvora.player

import android.app.Activity
import android.graphics.Color
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import java.time.Duration
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class CustomizationTest {
    @Test fun independentLayoutAndResetNeverAlterAnotherAccountOrOffline(){
        Robolectric.buildActivity(Activity::class.java).setup().use {
            val context=it.get()
            val store=Customization(context)
            store.toggle("connected",true)
            assertFalse(store.independent("connected"))
            val sent=mutableListOf<String>()
            fun set(key:String,value:Any?)=store.save("local-00000000-0000-0000-0000-000000000001",JSONObject().put(key,value),listOf(key)) { name,_->sent.add(name) }
            set("hero",false)
            store.toggle("local-00000000-0000-0000-0000-000000000001",true,org.json.JSONArray().put(JSONObject().put("id","series")))
            assertEquals("series",store.effective("local-00000000-0000-0000-0000-000000000001").itemsFor("shelves").single().getString("id"))
            set("hero",true)
            set("side","Right")
            set("accent","#8080FF")
            val reopened=Customization(context)
            assertTrue(reopened.effective("local-00000000-0000-0000-0000-000000000001").getBoolean("hero"))
            assertEquals(listOf("hero","accent"),sent)
            reopened.toggle("local-00000000-0000-0000-0000-000000000001",false)
            assertFalse(store.effective("local-00000000-0000-0000-0000-000000000001").getBoolean("hero"))
            assertFalse(store.effective("local-00000000-0000-0000-0000-000000000001").has("side"))
            assertFalse(store.effective("local-00000000-0000-0000-0000-000000000001").has("shelves"))
            set("hero",null)
            assertFalse(store.account("local-00000000-0000-0000-0000-000000000001").has("hero"))
            reopened.toggle("local-00000000-0000-0000-0000-000000000001",true)
            assertEquals("Right",store.effective("local-00000000-0000-0000-0000-000000000001").getString("side"))
            assertEquals(0,store.effective("bob").length())
            assertEquals(0,store.effective("local").length())
        }
    }

    @Test fun locksOverrideDeviceAndUnlockRestoresSavedChoice(){
        Robolectric.buildActivity(Activity::class.java).setup().use {
            val context=it.get()
            val store=Customization(context)
            store.toggle("local-00000000-0000-0000-0000-000000000002",true)
            store.save("local-00000000-0000-0000-0000-000000000002",JSONObject().put("side","Right"),listOf("side")){_,_->fail()}
            val prefs=context.getSharedPreferences("customization",0)
            prefs.edit().putString("local-00000000-0000-0000-0000-000000000002.locks",JSONObject().put("side","Left").put("hero",JSONObject.NULL).toString())
                .putString("local-00000000-0000-0000-0000-000000000002.defaults",JSONObject().put("hero",false).toString()).apply()
            assertFalse(store.effective("local-00000000-0000-0000-0000-000000000002").getBoolean("hero"))
            assertEquals("Left",store.effective("local-00000000-0000-0000-0000-000000000002").getString("side"))
            store.save("local-00000000-0000-0000-0000-000000000002",JSONObject().put("side","Left"),listOf("side")){_,_->fail()}
            prefs.edit().remove("local-00000000-0000-0000-0000-000000000002.locks").apply()
            assertEquals("Right",store.effective("local-00000000-0000-0000-0000-000000000002").getString("side"))
        }
    }

    @Test fun mappingPreservesMenuNavigationAndRecoversFromLongBack(){
        Robolectric.buildActivity(Activity::class.java).setup().use {
            val activity=it.get()
            val view=View(activity)
            activity.setContentView(view)
            val model=LibraryModel(activity.application)
            val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            while(model.screen.value !is Screen.Welcome && System.nanoTime()<deadline){
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertTrue(model.screen.value is Screen.Welcome)
            val button=KeyEvent.KEYCODE_DPAD_UP
            model.custom.saveDevice(model.uiScope,JSONObject().put("remote",JSONObject().put("Live player",
                JSONObject().put(button.toString(),"Channel down").put("$button+","Tracks"))))
            val control=RemoteControl(view,model)
            val actions=mutableListOf<String>()
            fun press(code:Int,down:Boolean,screen:String?="Live player")=control.handle(
                KeyEvent(if(down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,code),screen,{a->actions.add(a)}){actions.add("fallback")}
            assertFalse(press(button,true,null))
            assertFalse(press(button,true,"TV guide"))
            assertTrue(press(button,true))
            press(button,false)
            press(button,true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            press(button,false)
            press(KeyEvent.KEYCODE_BACK,true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
            press(KeyEvent.KEYCODE_BACK,false)
            assertEquals(listOf("Channel down","Tracks"),actions)
            assertFalse(press(button,true))
            assertFalse(mappable("Live player",KeyEvent.KEYCODE_HOME))
        }
    }

    @Test fun malformedRestoredRowsCannotRemoveHomeOrCrashTheEditor(){
        validateCustomization(JSONObject())
        for(value in listOf("""{"navigation":[]}""","""{"shelves":[{"id":"movies","title":"Movies"}]}""",
            """{"customThemes":[{"name":"Sample","values":[] }]}""")){
            assertTrue(runCatching { validateCustomization(JSONObject(value)) }.isFailure)
        }
    }

    @Test fun guideScopeAndReadableThemeSurviveRoundTrip(){
        Robolectric.buildActivity(Activity::class.java).setup().use {
            val station=Title(22,"72 · News","World","live",0.0,false)
            val position=GuidePosition(playlist=2,group="World")
            val data=position.encodeScope(station)
            assertEquals(22,data.guidePosition().anchor)
            assertEquals("World",data.guidePosition().group)
            val d=Design(it.get(),"dark",JSONObject().put("ink","#000000").put("canvas","#000000")
                .put("channelNumbers",false).put("progressBars",false))
            assertEquals(Color.WHITE,d.textColor)
            assertEquals("News",d.channelLabel(station))
            assertEquals(View.GONE,d.watchMeter(.6f).visibility)
        }
    }
}
