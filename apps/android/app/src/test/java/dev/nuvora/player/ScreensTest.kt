package dev.nuvora.player

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.widget.ImageView
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import android.os.Looper
import java.io.File
import org.robolectric.annotation.GraphicsMode
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneDiscover() = checkDiscover("phone")
    @Test @Config(qualifiers="w320dp-h640dp-port") fun largeDiscover() = checkDiscover("large")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun tabletDiscover() = checkDiscover("tablet")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvDiscover() = checkDiscover("tv")

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneProfiles() = checkProfiles("phone")
    @Test @Config(qualifiers="w320dp-h640dp-port") fun largeTextProfiles() = checkProfiles("large")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun tabletProfiles() = checkProfiles("tablet")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvProfiles() = checkProfiles("tv")
    @Test @Config(qualifiers="w640dp-h320dp-land") fun compactProfiles() = checkProfiles("compact")

    private fun checkProfiles(device:String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity,options=org.json.JSONObject().put("motion",0)
                .put("fontScale",if (device=="large")125 else 100))
            val viewers = listOf("violet","mint","amber","rose","sky","blue").mapIndexed { i, avatar ->
                Viewer(i.toString(), listOf("Alex","Morgan","Jamie","Riley","Sky","A long name for a family profile")[i], avatar, i==0)
            }
            var chosen:Viewer?=null
            var action=""
            fun render(list:List<Viewer>, offline:Boolean=false):ViewGroup {
                val tree=profileChooser(design,Screen.Profiles(list,offline),{action="refresh"},
                    {action="leave"},{action="add"}) { chosen=it } as ViewGroup
                activity.setContentView(tree)
                shadowOf(Looper.getMainLooper()).idle()
                for (portrait in tree.descendants.filterIsInstance<ProfileArtwork>()) {
                    val bounds=android.graphics.Rect()
                    portrait.getDrawingRect(bounds)
                    tree.offsetDescendantRectToMyCoords(portrait,bounds)
                    assertTrue(bounds.left>=0 && bounds.right<=tree.width)
                    assertEquals(portrait.width,portrait.height)
                }
                return tree
            }
            val single=render(viewers.take(1))
            val locked=single.descendants.single { it.contentDescription=="Alex, PIN required" }
            if(design.tv)assertTrue(locked.hasFocus())
            capture(single,"profiles-single-$device")
            val family=render(viewers.take(4))
            capture(family,"profiles-$device")
            val second=family.descendants.single { it.contentDescription=="Morgan" }
            if(design.tv) {
                val start=family.findFocus()
                assertSame(second,start.focusSearch(android.view.View.FOCUS_RIGHT))
                second.requestFocus()
                val refresh=family.descendants.single { it.contentDescription=="Refresh profiles" }
                assertSame(refresh,second.focusSearch(android.view.View.FOCUS_UP))
                assertEquals(second.id,refresh.nextFocusDownId)
                assertFalse((start as ViewGroup).getChildAt(0).isSelected)
            }
            second.performClick()
            assertEquals(viewers[1],chosen)
            val offline=render(viewers,true)
            capture(offline,"profiles-offline-$device")
            if (design.tv) {
                val last=offline.descendants.single { it.contentDescription=="Add profile" }
                val bounds=android.graphics.Rect()
                last.getDrawingRect(bounds)
                offline.offsetDescendantRectToMyCoords(last,bounds)
                assertTrue("Add profile must be visible",bounds.bottom<=offline.height)
            }
            assertFalse(offline.descendants.any { it.contentDescription=="Refresh profiles" })
            offline.descendants.first { it.contentDescription=="Add profile" }.performClick()
            assertEquals("add",action)
            offline.descendants.first { it.contentDescription=="Exit Offline mode" }.performClick()
            assertEquals("leave",action)
            val empty=render(emptyList())
            empty.descendants.first { it.contentDescription=="Refresh profiles" }.performClick()
            assertEquals("refresh",action)
            assertTrue(empty.descendants.filterIsInstance<TextView>().any { it.text.contains("administrator") })
        }
    }

    private fun checkDiscover(name: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val context = if (name == "large") {
                val config = android.content.res.Configuration(activity.resources.configuration).apply { fontScale = 1.8f }
                android.view.ContextThemeWrapper(activity,android.R.style.Theme_Material).apply { applyOverrideConfiguration(config) }
            } else activity
            val design = Design(context)
            val model = LibraryModel(activity.application)
            val browser = UnifiedBrowser(member,"local",configured=setOf("tmdb"))
            fun render(view: UnifiedBrowser, file: String): ViewGroup {
                val tree = unifiedView(design,Screen.Unified(view),model) as ViewGroup
                activity.setContentView(tree)
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(tree.descendants.filterIsInstance<android.widget.ScrollView>().single().height > design.dp(128))
                for (button in tree.descendants.filterIsInstance<Button>()) {
                    assertTrue("$file-$name, ${button.text} has height ${button.height}",button.height >= design.dp(48))
                    assertTrue(button.width <= tree.width)
                }
                capture(tree,"$file-$name")
                return tree
            }
            val row = playlistVersion(1,"Harbour (2024) 1080p","Cinema","vod","tmdb:34",null,null)
            val show = Card(VideoKind.SHOW,"tmdb:43","The northern lights",2022)
            val season = show.copy(kind=VideoKind.SEASON,season=2)
            val page = DiscoveryPage(items=listOf(row.card(),show))
            val main = render(browser.copy(discovery=page),"discover")
            if (design.tv) assertTrue(main.button("Advanced search").hasFocus())
            val search = render(browser.copy(discovery=DiscoveryPage(Section.SEARCH)),"filters")
            assertTrue(search.button("Type · Any").performClick())
            assertTrue(search.button("Type · Movie").isEnabled)
            val details = DiscoveryPage(Section.DETAILS,title=show,items=listOf(season.copy(season=1),season),focus=season.id)
            val tree = render(browser.copy(discovery=details),"show")
            if (design.tv) assertTrue(tree.button("Season 2").hasFocus())
            val missing = render(browser.copy(discovery=details.copy(title=row.card(),items=emptyList())),"missing")
            assertTrue(missing.descendants.filterIsInstance<TextView>().any { it.text.startsWith("No version") })
            assertFalse(missing.descendants.filterIsInstance<Button>().any { it.text.startsWith("Play") })
            val data = org.json.JSONObject("""{"cast":"Leo, Rosa","crew":"Isabel (Director)","genres":"Drama · Mystery",
                "runtime":122,"date":"2024-01-03","rating":8.4,"trailer":"abcd-ef_123"}""")
            val film = render(browser.copy(discovery=DiscoveryPage(Section.DETAILS,title=row.card()),versions=listOf(row),
                details=CachedDetails("Harbour","A fishing village prepares for winter.","TMDB",null,data)),"film")
            assertTrue(film.descendants.filterIsInstance<TextView>().any { it.text=="Leo, Rosa" })
            assertTrue(film.button("Watch trailer on YouTube").performClick())
            assertEquals("https://www.youtube.com/watch?v=abcd-ef_123",shadowOf(activity).nextStartedActivity.dataString)
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneUnified() = checkUnified("phone")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun tabletUnified() = checkUnified("tablet")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvUnified() = checkUnified("tv")

    private fun checkUnified(name: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val ui = Design(activity)
            val model = LibraryModel(activity.application)
            fun render(browser: UnifiedBrowser): ViewGroup {
                val tree = unifiedView(ui, Screen.Unified(browser),model) as ViewGroup
                activity.setContentView(tree)
                shadowOf(Looper.getMainLooper()).idle()
                return tree
            }
            val a = playlistVersion(1,"Harbour (2024) 1080p","Cinema","vod","tmdb:34",null,null)
            val b = playlistVersion(2,"Harbour (2024) 720p","Archive","vod","tmdb:34",null,null)
            val c = playlistVersion(3,"Harbour (1961)","Archive","vod","tmdb:45",null,null)
            val browser = UnifiedBrowser(member,"local",listOf(Edition(a,2),Edition(c,1)),focus = c.group)
            val list = render(browser)
            if (ui.tv) assertTrue(list.button("Harbour (1961)\n1 version").hasFocus())
            capture(list,"unified-$name")
            val details = render(browser.copy(versions = listOf(a,b),
                details = CachedDetails("Harbour","A fishing village prepares for winter.","TMDB",null)))
            if (ui.tv) assertTrue(details.button("Play automatically").hasFocus())
            capture(details,"versions-$name")
            val form = render(browser.copy(settings = true))
            val field = form.descendants.filterIsInstance<EditText>().first()
            assertFalse(field.isSaveEnabled)
            assertTrue(field.transformationMethod is android.text.method.PasswordTransformationMethod)
            capture(form,"metadata-$name")
        }
    }


    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneFolders() = checkFolders("phone")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun tabletFolders() = checkFolders("tablet")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvFolders() = checkFolders("tv")

    private fun checkFolders(name: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val ui = Design(activity)
            val screens = Screens(activity, LibraryModel(activity.application)) {}
            fun render(browser: FolderBrowser): ViewGroup {
                val tree = screens.folders(Screen.Folders(browser), ui) {} as ViewGroup
                activity.setContentView(tree)
                shadowOf(Looper.getMainLooper()).idle()
                return tree
            }
            val roots = FolderKind.entries.mapIndexed { i, kind ->
                MediaFolder("$i", kind, listOf("Travel", "studio / Films", "archive.example / Music")[i], 35)
            }
            val browser = FolderBrowser(member, "local", roots)
            capture(render(browser), "folders-$name")
            val form = render(browser.copy(form = FolderKind.SMB))
            val field = form.descendants.filterIsInstance<EditText>().last()
            assertFalse(field.isSaveEnabled)
            assertTrue(field.transformationMethod is android.text.method.PasswordTransformationMethod)
            capture(form, "folder-login-$name")
            val items = List(FOLDER_PAGE) { FolderItem("$it", "Film $it.mp4", false) }
            val listing = render(browser.copy(root = roots.first(), page = FolderPage(items, true), focus = 20))
            listing.assertNoPaging()
            if (ui.tv) assertTrue(listing.button("Film 20.mp4").hasFocus())
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneDebrid() = checkDebrid("phone")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun tabletDebrid() = checkDebrid("tablet")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvDebrid() = checkDebrid("tv")

    private fun checkDebrid(name: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val ui = Design(activity)
            val screens = Screens(activity, LibraryModel(activity.application)) {}
            fun render(browser: DebridBrowser): ViewGroup {
                val tree = screens.debrid(Screen.Debrid(browser), ui) as ViewGroup
                activity.setContentView(tree)
                shadowOf(Looper.getMainLooper()).idle()
                return tree
            }
            val rows = DebridService.entries.map { CloudProfile(it, "1234", "Premium", 1893456000L) }
            val browser = DebridBrowser(member, "local", rows)
            val field = render(browser.copy(linking = DebridService.ALL)).descendants.filterIsInstance<EditText>().single()
            assertFalse(field.isSaveEnabled)
            assertTrue(field.transformationMethod is android.text.method.PasswordTransformationMethod)
            capture(render(browser), "cloud-$name")
            val manage = render(browser.copy(account = rows[1]))
            capture(manage, "cloud-settings-$name")
            if (ui.tv) assertTrue(manage.button("Browse cloud").hasFocus())
            val items = List(20) { CloudItem("$it", "Film $it") }
            val folder = CloudDirectory(rows.first(), null, CloudPage(items, true), 0, browser)
            val list = render(browser.copy(directory = folder, focus = 15))
            list.assertNoPaging()
            if (ui.tv) assertTrue(list.button("Film 15").hasFocus())
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneAddons() = checkAddons("phone")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun tabletAddons() = checkAddons("tablet")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvAddons() = checkAddons("tv")

    private fun checkAddons(name: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val ui = Design(activity)
            val screens = Screens(activity, model) {}
            fun render(browser: AddonBrowser): ViewGroup {
                val tree = screens.addons(Screen.Addons(browser), ui) as ViewGroup
                activity.setContentView(tree)
                shadowOf(Looper.getMainLooper()).idle()
                return tree
            }
            val source = sampleAddon()
            val browser = AddonBrowser(member, "local", rows = listOf(Installation(source),
                Installation(sampleAddon("Festival", "https://festival.invalid/manifest.json"), false)))
            val form = render(browser.copy(form = true))
            val field = form.descendants.filterIsInstance<EditText>().single()
            assertFalse(field.isSaveEnabled)
            assertTrue(field.transformationMethod is android.text.method.PasswordTransformationMethod)
            val menu = render(browser)
            capture(menu, "addons-$name")
            val manage = render(browser.copy(source = source))
            capture(manage, "addon-settings-$name")
            val rows = List(63) { AddonItem("tt$it", "movie", "Film $it", null, null, emptyList()) }
            val catalog = render(browser.copy(source = source, catalog = source.catalogs.single(),
                page = AddonPage(rows, rows.size), focus = 25))
            catalog.assertNoPaging()
            if (ui.tv) assertTrue(catalog.button("Film 25").hasFocus())
            catalog.scrollToEnd()
            assertNotNull(catalog.button("Film 40"))
        }
    }


    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneServers() = checkServers("phone")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun tabletServers() = checkServers("tablet")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvServers() = checkServers("tv")

    private fun checkServers(name: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val ui = Design(activity)
            val screens = Screens(activity, model) {}
            fun render(browser: ServerBrowser): ViewGroup {
                val tree = screens.servers(Screen.Servers(browser), ui) as ViewGroup
                activity.setContentView(tree)
                shadowOf(Looper.getMainLooper()).idle()
                return tree
            }
            val account = ServerAccount(MediaSystem.JELLYFIN, "https://movies.invalid", "Viewer", "id", "fixture")
            val browser = ServerBrowser(member, "local", accounts = listOf(account))
            val form = render(browser.copy(system = MediaSystem.EMBY))
            val fields = form.descendants.filterIsInstance<EditText>().toList()
            assertEquals(3, fields.size)
            assertFalse(fields.any { it.isSaveEnabled })
            assertTrue(fields.last().transformationMethod is android.text.method.PasswordTransformationMethod)
            form.button("Sign in").performClick()
            assertNotNull(fields.first().error)
            val menu = render(browser)
            capture(menu, "servers-$name")
            val library = ServerLibrary("7", "Movies")
            val videos = List(40) { ServerVideo("m$it", "Film ${it+1}", false, it*12000L, 400000, false) }
            val titles = render(browser.copy(account = account, library = library,
                rows = ServerPage(videos, true), selected = "m3"))
            val list = titles.descendants.filterIsInstance<ListView>().single()
            assertEquals(40, list.count)
            if (ui.tv) {
                assertTrue(list.hasFocus())
                assertEquals(3, list.selectedItemPosition)
            }
            capture(titles, "server-titles-$name")
            list.performItemClick(list.getChildAt(0), 3, 3)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(4, dialog.listView.count)
            assertEquals("Transcode on server", dialog.listView.adapter.getItem(1))
            dialog.cancel()
        }
    }

    private fun capture(root: ViewGroup, name: String) {
        val dir = System.getenv("NUVORA_SCREENSHOTS") ?: return
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Design(root.context).background)
        root.draw(canvas)
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneManagedProviders() = checkManagedProviders("phone")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvManagedProviders() = checkManagedProviders("tv")

    private fun checkManagedProviders(name: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val design = Design(activity)
            val editor = ManagedEditor(activity, design, model, { it.show() }) {}
            val main = shadowOf(Looper.getMainLooper())
            fun latest(): android.app.AlertDialog {
                main.idle()
                return ShadowAlertDialog.getLatestAlertDialog()
            }
            fun choose(label: String) {
                val list = latest().listView
                val index = (0 until list.count).first { list.adapter.getItem(it) == label }
                list.performItemClick(list.adapter.getView(index, null, list), index, list.adapter.getItemId(index))
            }
            fun fields(): Map<String,EditText> {
                val root = latest().window!!.decorView as ViewGroup
                return root.descendants.filterIsInstance<TextView>().filter { it.labelFor > 0 }
                    .associate { it.text.toString() to root.findViewById<EditText>(it.labelFor) }
            }
            editor.choose(false)
            choose("Media servers and folders")
            choose("Jellyfin")
            choose("Username and password")
            val panel = latest().window!!.decorView as ViewGroup
            val inputs = fields()
            assertTrue(inputs.containsKey("Username"))
            assertTrue(inputs.getValue("Password").transformationMethod is android.text.method.PasswordTransformationMethod)
            assertFalse(inputs.containsKey("Jellyfin access token"))
            capture(panel, "managed-login-$name")
            latest().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            assertNotNull(inputs.getValue("Jellyfin server URL").error)
            assertTrue(latest().isShowing)
            latest().dismiss()
            editor.choose(true)
            choose("TheTVDB")
            assertEquals(setOf("Connection name","TheTVDB v4 API key","Subscriber PIN (optional)"), fields().keys)
            latest().dismiss()
            editor.choose(false)
            choose("Debrid downloads")
            choose("TorBox")
            assertTrue(fields().containsKey("TorBox API key"))
            latest().dismiss()
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneRecordings() = checkRecordings("phone")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun tabletRecordings() = checkRecordings("tablet")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvRecordings() = checkRecordings("tv")

    private fun checkRecordings(name: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            val rows = listOf("Daily bulletin", "A night at the observatory", "Northern lights").mapIndexed { i, title ->
                val from = 1800000000L - i * 3600
                val status = listOf(RecordingStatus.PLANNED, RecordingStatus.COMPLETE, RecordingStatus.INTERRUPTED)[i]
                Recording("local", 1, title, from, from + 1800, id = i, status = status)
            }
            var choice: Recording? = null
            val panel = recordingPanel(design, "216 MB of 2.1 GB used · 8.6 GB free on device", rows,
                {}, {}, {}) { choice = it }
            val dialog = android.app.AlertDialog.Builder(activity).setView(panel).show()
            dialog.window!!.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            shadowOf(Looper.getMainLooper()).idle()
            val root = dialog.window!!.decorView as ViewGroup
            capture(root, "recordings-$name")
            val cards = panel.descendants.filterIsInstance<Button>().filter { it.contentDescription != null }.toList()
            assertEquals(3, cards.size)
            if (design.tv) {
                assertTrue(cards.first().hasFocus())
                assertSame(cards[1], cards.first().focusSearch(android.view.View.FOCUS_DOWN))
            }
            cards[1].performClick()
            assertEquals(rows[1], choice)
            dialog.dismiss()
        }
    }

    private val page = Page(List(50) { Title(it+1, "Movie $it", "Demo", "vod", 18.5, it == 0) }, 50)
    private val member = Member("viewer", "dark", true, true)
    private fun ViewGroup.assertNoPaging() {
        assertTrue(descendants.filterIsInstance<Button>().none { it.text in setOf("Previous","Next","First page") })
    }
    private fun ViewGroup.scrollToEnd() {
        val scroll = descendants.filterIsInstance<android.widget.ScrollView>().single()
        scroll.scrollTo(0,scroll.getChildAt(0).height)
        shadowOf(Looper.getMainLooper()).idleFor(100,java.util.concurrent.TimeUnit.MILLISECONDS)
    }
    private fun ViewGroup.button(text: String) = descendants.filterIsInstance<Button>().first { it.text == text }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun privateSignInWaitsForConsentAndCancelPreservesFields() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            val looper = shadowOf(Looper.getMainLooper())
            for (attempt in 1..100) {
                looper.idle()
                if (root.descendants.any { it is EditText }) break
                Thread.sleep(10)
            }
            root.button("Use a password").performClick()
            assertFalse(root.descendants.filterIsInstance<android.widget.CheckBox>().single().isChecked)
            val inputs = root.descendants.filterIsInstance<EditText>().toList()
            val values = listOf("http://nuvora.local:8787", "viewer", "fixture-password")
            inputs.zip(values).forEach { (field, value) -> field.setText(value) }
            root.button("Sign in").performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.isShowing)
            dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
            looper.idle()
            assertEquals(values, root.descendants.filterIsInstance<EditText>().map { it.text.toString() }.toList())
            assertTrue(root.button("Sign in").isEnabled)
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun navigatingFieldsDoesNotOpenKeyboardAndNextKeepsItOpenUntilDone() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val ime = shadowOf(activity.getSystemService(InputMethodManager::class.java))
            val design = Design(activity)
            val first = design.input(R.string.username)
            val last = design.input(R.string.password)
            var submitted = 0
            editorSequence(listOf(first,last)) { submitted++ }
            val leave = design.button("Back") {}
            val root = design.column().apply { addView(first); addView(last); addView(leave) }
            activity.setContentView(root)
            val main = shadowOf(Looper.getMainLooper())
            first.requestFocusFromTouch()
            main.idle()
            assertFalse(ime.isSoftInputVisible)
            controller.windowFocusChanged(false)
            first.beginEditing()
            main.idle()
            assertFalse(ime.isSoftInputVisible)
            controller.windowFocusChanged(true)
            main.idle()
            assertTrue(first.hasWindowFocus() && first.isFocused)
            assertTrue(ime.isSoftInputVisible)
            first.onEditorAction(EditorInfo.IME_ACTION_NEXT)
            main.idle()
            assertTrue(last.isFocused && ime.isSoftInputVisible)
            last.onEditorAction(EditorInfo.IME_ACTION_DONE)
            main.idle()
            assertFalse(ime.isSoftInputVisible)
            assertEquals(1,submitted)
            first.error = "Check your name"
            main.idle()
            assertTrue(first.isFocused && ime.isSoftInputVisible)
            leave.requestFocus()
            main.idle()
            assertFalse(ime.isSoftInputVisible)
            first.requestFocus()
            first.beginEditing()
            first.hideKeyboard()
            main.idle()
            assertFalse(ime.isSoftInputVisible)
            first.beginEditing()
            root.removeView(first)
            main.idle()
            assertFalse(ime.isSoftInputVisible)
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun tappingAnotherFieldDoesNotCloseTheKeyboardButTappingOutsideDoes() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val ime = shadowOf(activity.getSystemService(InputMethodManager::class.java))
            val design = Design(activity)
            val first = design.input(R.string.username)
            val last = design.input(R.string.password)
            val root = design.column().apply { addView(first); addView(last) }
            activity.setContentView(root)
            controller.windowFocusChanged(true)
            first.beginEditing()
            shadowOf(Looper.getMainLooper()).idle()
            fun touch(x:Int,y:Int) {
                val event=MotionEvent.obtain(0,0,MotionEvent.ACTION_DOWN,x.toFloat(),y.toFloat(),0)
                root.dismissOutsideEditor(event)
                event.recycle()
            }
            val rect=android.graphics.Rect()
            assertTrue(last.getGlobalVisibleRect(rect))
            touch(rect.centerX(),rect.centerY())
            assertTrue(ime.isSoftInputVisible)
            touch(rect.centerX(),rect.bottom+12)
            assertFalse(ime.isSoftInputVisible)
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun wrongPinKeepsPromptAndAllowsCorrection() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val app = activity.application
            val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            LocalProfiles(app).save("local", "Test viewer", "1234")
            val model = LibraryModel(app, SessionStore(app, key), localKey = { key })
            val looper = shadowOf(Looper.getMainLooper())
            fun waitFor(condition: () -> Boolean) {
                repeat(500) {
                    looper.idle()
                    if (condition()) return
                    Thread.sleep(10)
                }
                fail("Timed out waiting for form")
            }
            waitFor { model.screen.value is Screen.Welcome }
            model.openLocal()
            val state = model.screen.value as Screen.Profiles
            val root = Screens(activity,model) {}.profiles(state,Design(activity)) as ViewGroup
            activity.setContentView(root)
            looper.idle()
            val label = root.descendants.filterIsInstance<TextView>().first { it.text.toString() == "Test viewer" }
            (label.parent as ViewGroup).performClick()
            looper.idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val pin = (dialog.window!!.decorView as ViewGroup).descendants.filterIsInstance<EditText>().single()
            assertTrue(pin.isFocused)
            pin.setText("1235")
            pin.onEditorAction(EditorInfo.IME_ACTION_DONE)
            waitFor { pin.error != null }
            assertTrue(dialog.isShowing && pin.isEnabled)
            assertEquals("1235",pin.text.toString())
            assertTrue(pin.isFocused)
            pin.setText("1234")
            pin.onEditorAction(EditorInfo.IME_ACTION_DONE)
            waitFor { !dialog.isShowing && model.screen.value is Screen.Home }
        }
    }

    @Test @Config(qualifiers="w320dp-h640dp-port")
    fun aboutShowsOnlyNumericPlaybackDiagnosticsAndLocalLicenses() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            BetaDiagnostics.onPlayerError(androidx.media3.common.PlaybackException(
                "https://private.invalid/movie?token=fiction", Exception("credentials"), 2001
            ))
            val summary = BetaDiagnostics.summary(activity)
            assertTrue(summary.contains("Last code 2001"))
            assertFalse(summary.contains("private.invalid"))
            assertFalse(summary.contains("fiction"))
            assertFalse(summary.contains("credentials"))
            activity.showAbout()
            val about = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(about.isShowing)
            about.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val message = dialog.findViewById<TextView>(android.R.id.message).text.toString()
            assertTrue(message.contains("2026 NuvoraClient"))
            assertTrue(message.contains("Apache License"))
            dialog.dismiss()
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun welcomeTv() = checkWelcome("welcome-tv")

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun welcomeValidatesAddressesAndNeverSavesSensitiveFields() = checkWelcome("welcome")

    private fun checkWelcome(name: String) {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            val looper = shadowOf(Looper.getMainLooper())
            for (attempt in 1..100) {
                looper.idle()
                if (root.descendants.any { it is EditText }) break
                Thread.sleep(10)
            }
            capture(root, name)
            assertTrue(root.descendants.filterIsInstance<TextView>().any { it.text == activity.getString(R.string.offline_help) })
            val remember = root.descendants.filterIsInstance<android.widget.CheckBox>().single()
            assertFalse(remember.isChecked)
            assertFalse(remember.isSaveEnabled)
            remember.performClick()
            assertTrue(remember.isChecked)
            val server = root.descendants.filterIsInstance<EditText>().first()
            server.setText("ftp://server.invalid")
            root.button("Check code").performClick()
            assertNotNull(server.error)
            root.button("Use a password").performClick()
            val inputs = root.descendants.filterIsInstance<EditText>().toList()
            assertEquals(3, inputs.size)
            assertTrue(inputs.none { it.isSaveEnabled })
            assertTrue(root.descendants.filterIsInstance<Button>().none { it.text=="Play a direct link" })
            assertTrue(root.button("Offline mode").isEnabled)
            server.setText("https://server.invalid")
            root.button("Sign in").performClick()
            assertEquals(activity.getString(R.string.username_required), inputs[1].error.toString())
            inputs[1].setText("viewer")
            root.button("Sign in").performClick()
            assertEquals(activity.getString(R.string.password_required), inputs[2].error.toString())
            inputs[2].setText("temporary")
            root.button("Use a pairing code").performClick()
            assertEquals(2, root.descendants.filterIsInstance<EditText>().count())
            assertTrue(root.descendants.filterIsInstance<EditText>().last().text.isEmpty())
            root.button("Use a password").performClick()
            val restored = root.descendants.filterIsInstance<EditText>().toList()
            assertEquals(listOf("https://server.invalid", "viewer", ""), restored.map { it.text.toString() })
        }
    }

    private fun ViewGroup.mediaOptions(): ViewGroup {
        val more = descendants.filterIsInstance<IconAction>().single { it.contentDescription=="Media options" }
        assertTrue(more.performClick())
        shadowOf(Looper.getMainLooper()).idle()
        return ShadowAlertDialog.getLatestAlertDialog().window!!.decorView as ViewGroup
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneLibraryShowsResumeActionsAndLockedAppearance() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val state = Screen.Library(member, page, Filter(), 1, "https://server.invalid")
            var picks = 0
            val screens = Screens(activity, model) { picks++ }
            val root = screens.library(state, Design(activity)) as LinearLayout
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            capture(root, "phone")
            assertEquals(LinearLayout.VERTICAL, root.orientation)
            val list = root.descendants.filterIsInstance<ListView>().single()
            assertEquals(50, list.count)
            assertTrue(list.height > 0)
            assertTrue(list.childCount < 50)
            root.assertNoPaging()
            list.performItemClick(list.getChildAt(0), 0, 1)
            val actions = ShadowAlertDialog.getLatestAlertDialog()
            val panel = actions.window!!.decorView as ViewGroup
            assertTrue(panel.button("Resume at 00:18").isEnabled)
            assertTrue(panel.descendants.filterIsInstance<IconAction>().single { it.contentDescription=="Remove favorite" }.isEnabled)
            actions.dismiss()
            root.mediaOptions().button("viewer  ·  Dark").performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertNull(dialog.listView)
            assertTrue(dialog.isShowing)
            screens.dismissDialog()
            assertFalse(dialog.isShowing)
            root.mediaOptions().button("Import M3U").performClick()
            assertEquals(0, picks)
            ShadowAlertDialog.getLatestAlertDialog().getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, picks)
            val restricted = screens.library(state.copy(member = member.copy(canImport = false)), Design(activity)) as ViewGroup
            restricted.mediaOptions().button("Import M3U").performClick()
            ShadowAlertDialog.getLatestAlertDialog().getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, picks)
        }
    }

    @Test fun inheritedAppearanceSelectsServerDefault() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val screens = Screens(activity, LibraryModel(activity.application)) {}
            val user = member.copy(managed = false, defaultTheme = "dark", preferredTheme = null)
            val state = Screen.Library(user, page, Filter(), 1, "https://server.invalid")
            val root = screens.library(state, Design(activity)) as ViewGroup
            activity.setContentView(root)
            root.mediaOptions().button("viewer  ·  Dark").performClick()
            val list = ShadowAlertDialog.getLatestAlertDialog().listView
            assertEquals("Server default · Dark", list.adapter.getItem(3))
            assertEquals(3, list.checkedItemPosition)
            screens.dismissDialog()
        }
    }

    @Test fun groupAndDeviceAppearanceHaveIndependentChoices() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val screens = Screens(activity, LibraryModel(activity.application)) {}
            val user = member.copy(managed = false, defaultTheme = "oled", preferredTheme = null,
                groupTheme = "light", supportsDeviceTheme = true, deviceLimit = 3, playbackLimit = 2)
            val state = Screen.Library(user, page, Filter(), 1, "https://server.invalid")
            val root = screens.library(state, Design(activity)) as ViewGroup
            activity.setContentView(root)
            val options = root.mediaOptions()
            val limit = options.descendants.filterIsInstance<TextView>().single { it.text == "Device limit set by administrator · 3" }
            assertNotNull(limit.compoundDrawables[0])
            val playback = options.descendants.filterIsInstance<TextView>().single { it.text == "Playback limit set by administrator · 2" }
            assertNotNull(playback.compoundDrawables[0])
            options.button("viewer  ·  Dark").performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals("Group default · Light", dialog.listView.adapter.getItem(3))
            dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val device = ShadowAlertDialog.getLatestAlertDialog().listView
            assertEquals("Use account theme · Light", device.adapter.getItem(3))
            assertEquals(3, device.checkedItemPosition)
            screens.dismissDialog()
        }
    }

    @Test @Config(qualifiers="w1024dp-h768dp-land")
    fun tabletLibraryOnlyLoadsSettledVisibleArtworkAndIgnoresLateResponses() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            val list = ListView(activity)
            val main = shadowOf(Looper.getMainLooper())
            val requested = mutableListOf<List<Int>>()
            val pending = kotlinx.coroutines.CompletableDeferred<Unit>()
            var cancelled = 0
            val old = Bitmap.createBitmap(64,96,Bitmap.Config.ARGB_8888)
            val fresh = Bitmap.createBitmap(64,96,Bitmap.Config.ARGB_8888)
            val items = (1..50).map { Title(it,"Film $it","Library","vod",0.0,false) }
            val adapter = TitleAdapter(design,items,null) { id,_ ->
                if (id.toInt()<20) {
                    try { pending.await() } catch (e: kotlinx.coroutines.CancellationException) {
                        cancelled++
                        throw e
                    }
                    old
                } else fresh
            }
            var rebuilds = 0
            adapter.registerDataSetObserver(object: android.database.DataSetObserver() {
                override fun onChanged() { rebuilds++ }
            })
            list.adapter = adapter
            activity.setContentView(list)
            val visible = adapter.attach(list) { titles ->
                requested.add(titles.map { it.id })
                titles.associate { it.id to it.id.toString() }
            }
            list.loadOnScroll({ false },viewport=visible) { fail("No extra page") }
            fun settle() = main.idleFor(120,java.util.concurrent.TimeUnit.MILLISECONDS)
            settle()
            assertEquals((list.firstVisiblePosition..list.lastVisiblePosition).map { items[it].id },requested.single())
            val firstBatch = requested.first()
            list.setSelectionFromTop(1,0)
            settle()
            assertEquals(2,requested.size)
            assertEquals(1,cancelled)
            assertEquals(listOf(firstBatch.last()+1),requested.last())
            list.setSelectionFromTop(20,0)
            main.idle()
            list.setSelectionFromTop(30,0)
            main.idle()
            settle()
            assertEquals(3,requested.size)
            assertEquals(31,requested.last().first())
            assertEquals(firstBatch.size+1,cancelled)
            pending.complete(Unit)
            settle()
            val covers = list.descendants.filterIsInstance<ImageView>().mapNotNull { (it.drawable as? BitmapDrawable)?.bitmap }.toList()
            assertEquals(list.childCount,covers.size)
            assertTrue(covers.all { it === fresh })
            assertEquals(0,rebuilds)
            activity.setContentView(Screens(activity,LibraryModel(activity.application)) {}.library(
                Screen.Library(member,page,Filter(),1,"https://server.invalid"), design))
            settle()
            capture(activity.findViewById(android.R.id.content),"media-tablet")
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvStartsAtPreviousSelectionAndMovesWithDpad() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            model.selection = 4
            val design = Design(activity)
            assertTrue(design.tv)
            val root = Screens(activity, model) {}.library(
                Screen.Library(member, page, Filter(), 1, "https://server.invalid"), design
            ) as LinearLayout
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            capture(root, "tv")
            assertEquals(LinearLayout.HORIZONTAL, root.orientation)
            val list = root.descendants.filterIsInstance<ListView>().single()
            assertTrue(list.hasFocus())
            assertEquals(4, list.selectedItemPosition)
            list.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
            assertEquals(5, list.selectedItemPosition)
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun pairingConfirmationShowsTheServerAndAccountWithoutDisplayingTheSecret() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val screens = Screens(activity, LibraryModel(activity.application)) {}
            val review = Screen.ConfirmPair("https://server.invalid", "viewer", "123456789ABC")
            val root = screens.confirmPair(review)
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            val labels = root.descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()
            assertTrue(labels.contains(review.origin) && labels.contains(review.username))
            assertTrue(labels.none { it.contains(review.code) })
            assertFalse(review.toString().contains(review.code))
            assertTrue(root.button("Confirm sign-in").isEnabled)
            assertTrue(root.button("Back").isEnabled)
            capture(root, "pair-review")
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvPairingReviewFocusesConfirmationAfterLoading() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val screens = Screens(activity, LibraryModel(activity.application)) {}
            val root = screens.confirmPair(Screen.ConfirmPair("https://server.invalid", "viewer", "123456789ABC"))
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(root.button("Confirm sign-in").hasFocus())
            assertSame(root.button("Back"), root.button("Confirm sign-in").focusSearch(android.view.View.FOCUS_DOWN))
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phoneRecentChannels() = checkRecentChannels(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvRecentChannels() = checkRecentChannels(true)

    private fun checkRecentChannels(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val screens = Screens(activity, LibraryModel(activity.application)) {}
            val channels = listOf("42 · North Coast", "Studio News", "Nature").mapIndexed { i, title ->
                Title(i + 1, title, "Local", "live", 0.0, i == 0)
            }
            val state = Screen.Library(member, Page(channels, null), Filter("liveHistory"), 1,
                if (tv) "https://server.invalid" else null)
            val root = screens.library(state, Design(activity)) as ViewGroup
            activity.setContentView(root)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            assertTrue(root.button("Recent channels").isEnabled)
            main.idleFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            capture(root, if (tv) "recent-channels-tv" else "recent-channels-phone")
            if (tv) assertTrue("Focus was ${activity.currentFocus}", root.descendants.filterIsInstance<ListView>().single().hasFocus())
            root.button("Clear live history").performClick()
            main.idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val message = dialog.findViewById<TextView>(android.R.id.message).text.toString()
            assertTrue(message.contains(if (tv) "across devices" else "this device"))
            dialog.cancel()
            assertTrue(root.button("Recent channels").isShown)
        }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television")
    fun tvChannelPrivacyAndConsent() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val home = Screen.Home(member, Shelves(emptyList(),emptyList(),emptyList()), null)
            Design(activity).tvSettings(home,model,{ _,_,_ -> fail("Unexpected system request") }) { it.show() }
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val panel = requireNotNull(dialog.window).decorView as ViewGroup
            val controls = panel.descendants.filter { it.contentDescription?.contains(" · Off · ") == true }.toList()
            assertEquals(TvRow.entries.map { it.label },controls.map { it.contentDescription.toString().substringBefore(" ·") })
            assertTrue(panel.descendants.filterIsInstance<TextView>().any { it.text == activity.getString(R.string.tv_row_privacy) })
            capture(panel,"tv-channels")
            for (control in controls) {
                assertTrue(control.performClick())
                val consent = ShadowAlertDialog.getLatestAlertDialog()
                assertNotSame(dialog,consent)
                assertEquals(activity.getString(R.string.tv_row_privacy),
                    consent.findViewById<TextView>(android.R.id.message).text)
                consent.cancel()
                main.idle()
                assertTrue(model.tvChannels.selected("local").isEmpty())
            }
            dialog.dismiss()
        }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television")
    fun settingsLeftReturnsToEveryActiveCategoryAndRemembersLastAction() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val main = shadowOf(Looper.getMainLooper())
            val home = Screen.Home(member, Shelves(emptyList(),emptyList(),emptyList()), null, settingsPage = "")
            val ui = Design(activity, options = org.json.JSONObject().put("motion", 0))
            fun display(): ViewGroup {
                val root = settingsPage(ui, home, model) {} as ViewGroup
                activity.setContentView(root)
                main.idle()
                return root
            }
            val root = display()
            assertEquals(0L, ui.duration(Motion.BACKDROP))
            val cards = root.descendants.filter { it is LinearLayout && it.isFocusable && it.contentDescription != null }.toList()
            assertEquals(10, cards.size)
            for (card in cards) {
                assertTrue(card.requestFocusFromTouch())
                main.idle()
                val current = requireNotNull(card.focusSearch(View.FOCUS_RIGHT))
                assertTrue(current is Button)
                assertTrue(current.requestFocus())
                val actions = root.descendants.filterIsInstance<Button>().filter { it.isEnabled }.toList()
                for (button in actions) {
                    assertTrue(button.requestFocus())
                    main.idle()
                    assertSame(card, button.focusSearch(View.FOCUS_LEFT))
                    assertTrue(card.requestFocus())
                    assertSame(button, card.focusSearch(View.FOCUS_RIGHT))
                }
                assertTrue(actions.last().requestFocus())
            }
            val previous = (root.findFocus() as Button).text
            val restored = display()
            val focused = restored.findFocus() as Button
            assertEquals(previous, focused.text)
            assertEquals("System", focused.focusSearch(View.FOCUS_LEFT).contentDescription)
        }
    }

    private fun checkHome(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            var picked: Title? = null
            val screens = Screens(activity, model, chooseSubtitle = { picked = it }) {}
            val items = listOf("Beyond the Horizon", "The Silent City", "Northern Lights",
                "The Deep", "A very long title ".repeat(20)).mapIndexed { i, name ->
                Title(i + 1, name, "Cinema", "vod", if (i < 2) 672.0 else 0.0, i == 1, duration = 5400, revision = 1)
            }
            val shelves = Shelves(items.take(2), listOf(items[1]), items.reversed())
            val state = Screen.Home(member, shelves, "https://server.invalid")
            val root = screens.home(state, Design(activity)) as ViewGroup
            activity.setContentView(root)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            // This fixture builds a static page without live catalog callbacks.
            main.idleFor(2300,java.util.concurrent.TimeUnit.MILLISECONDS)
            capture(root, if (tv) "home-tv" else "home-phone")
            val nav = root.button("Home")
            if (!tv) {
                assertEquals(LinearLayout.HORIZONTAL,(nav.parent as LinearLayout).orientation)
                assertEquals(LinearLayout.VERTICAL,(nav.parent.parent as LinearLayout).orientation)
                val location = IntArray(2)
                nav.getLocationOnScreen(location)
                assertTrue(location[1] > root.height / 2)
            }
            assertTrue(nav.isShown)
            assertTrue(root.descendants.filterIsInstance<Button>().none { it.text=="Library" })
            if (tv) assertTrue(nav.hasFocus())
            val card = root.descendants.first { it.contentDescription?.startsWith("The Silent City,") == true }
            if(tv) {
                val area=root.getChildAt(0)
                val width=area.width
                val left=area.left
                assertTrue(card.requestFocus())
                main.idle()
                assertEquals(width,area.width)
                assertEquals(left,area.left)
            }
            card.performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            main.idle()
            val details = dialog.window!!.decorView as ViewGroup
            assertTrue(details.descendants.filterIsInstance<IconAction>().single { it.contentDescription=="Remove favorite" }.isEnabled)
            assertTrue(details.button("Play from beginning").isEnabled)
            assertTrue(details.button("Resume at 11:12").isLongClickable)
            assertTrue(details.descendants.filterIsInstance<TextView>().any { it.text == "11:12 of 1:30:00" })
            if (tv) assertTrue(details.button("Resume at 11:12").hasFocus())
            capture(details, if (tv) "details-tv" else "details-phone")
            details.button("Resume with subtitle file").performClick()
            assertEquals(items[1], picked)
            assertFalse(dialog.isShowing)
            val empty = state.copy(member = member.copy(canImport = false),
                shelves = Shelves(emptyList(),emptyList(),emptyList()))
            val restricted = screens.home(empty, Design(activity, "light")) as ViewGroup
            activity.setContentView(restricted)
            main.idle()
            assertTrue(restricted.button("Movies").isEnabled)
            assertTrue(restricted.descendants.filterIsInstance<Button>().none { it.text == "Import M3U" })
            val available = screens.home(empty.copy(member = member), Design(activity)) as ViewGroup
            activity.setContentView(available)
            main.idle()
            capture(available, if (tv) "empty-tv" else "empty-phone")
            assertTrue(available.button("Series").isEnabled)
            val settings=screens.home(empty.copy(settingsPage=""),Design(activity)) as ViewGroup
            activity.setContentView(settings)
            main.idle()
            assertTrue(settings.descendants.any { it.contentDescription=="Profiles" })
            assertTrue(settings.descendants.any { it.contentDescription=="Playback" })
            capture(settings,if(tv)"settings-tv" else "settings-phone")
            val system=screens.home(empty.copy(settingsPage="System"),Design(activity)) as ViewGroup
            activity.setContentView(system)
            main.idle()
            assertTrue(system.button("About Nuvora").isEnabled)
            assertTrue(system.descendants.filterIsInstance<Button>().any { it.text.startsWith("Performance profile") })
            val report=BetaDiagnostics.summary(activity)
            assertFalse(report.contains("://"))
            assertTrue(report.contains("Android API"))
            assertFalse(report.contains("The Silent City"))
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phoneHomeUsesBottomNavigationAndRespectsImportPolicy() = checkHome(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvHomeStartsOnNavigationBeforeCatalogLoads() = checkHome(true)

    @Test @Config(qualifiers="w1024dp-h768dp-land")
    fun tabletOffersSubtitleFilesForEpisodesAndMoviesOnly() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            for (kind in listOf("episode", "vod", "radio", "live", "replay")) {
                var picked: Title? = null
                val item = Title(1, "The Crossing", "Season 2", kind, 0.0, false)
                val details = titleDetails(Design(activity), item, model, {}, chooseSubtitle = { picked = it })
                activity.setContentView(details)
                shadowOf(Looper.getMainLooper()).idle()
                if (kind == "episode" || kind == "vod") {
                    if (kind == "episode") capture(details, "details-tablet")
                    details.button("Play with subtitle file").performClick()
                    assertEquals(item, picked)
                } else assertFalse(details.descendants.filterIsInstance<Button>().any { "subtitle file" in it.text })
            }
        }
    }

    private fun checkPortal(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val screens = Screens(activity, LibraryModel(activity.application)) {}
            val lists = Screen.Playlists(member, null, emptyList())
            fun idle() = shadowOf(Looper.getMainLooper()).idle()
            val root = screens.playlists(lists, Design(activity)) as ViewGroup
            activity.setContentView(root)
            idle()
            root.button("Stalker / MAG").performClick()
            idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val panel = dialog.window!!.decorView as ViewGroup
            val inputs = panel.descendants.filterIsInstance<EditText>().toList()
            assertEquals(2, inputs.size)
            assertFalse(inputs.any { it.isSaveEnabled })
            assertTrue(inputs.last().transformationMethod is android.text.method.PasswordTransformationMethod)
            assertTrue(dialog.window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
            capture(panel, if (tv) "portal-tv" else "portal-phone")
            inputs.first().setText("https://example.invalid/portal.php?mac=invalid")
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            assertNotNull(inputs.first().error)
            inputs.first().setText("https://example.invalid/portal.php")
            inputs.last().setText("bad")
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            assertNotNull(inputs.last().error)
            screens.dismissDialog()
            val categories = Choices(listOf(Choice(Catalog.LIVE, "News", "1")))
            val screen = Screen.Provider(lists, Choice(Catalog.LIVE, "Stalker / MAG"), categories, portal = true)
            val view = screens.provider(screen, Design(activity)) as ViewGroup
            activity.setContentView(view)
            idle()
            view.button("Browse individual categories").performClick()
            idle()
            val list = view.descendants.filterIsInstance<ListView>().single()
            list.performItemClick(list.getChildAt(0), 0, 0)
            idle()
            val confirmation = ShadowAlertDialog.getLatestAlertDialog().window!!.decorView as ViewGroup
            val text = confirmation.descendants.filterIsInstance<TextView>().joinToString(" ") { it.text }
            assertTrue(text.contains("encrypted credentials stay on this device"))
            assertFalse(text.contains("password"))
            screens.dismissDialog()
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phonePortalLoginAndReview() = checkPortal(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvPortalLoginAndReview() = checkPortal(true)

    private fun checkProvider(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val screens = Screens(activity, model) {}
            val lists = Screen.Playlists(member, null, emptyList())
            fun idle() = shadowOf(Looper.getMainLooper()).idle()
            val root = screens.playlists(lists, Design(activity)) as ViewGroup
            activity.setContentView(root)
            idle()
            root.button("Xtream Codes").performClick()
            idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val panel = dialog.window!!.decorView as ViewGroup
            val inputs = panel.descendants.filterIsInstance<EditText>().toList()
            assertEquals(3, inputs.size)
            assertFalse(inputs.any { it.isSaveEnabled })
            assertTrue(inputs.last().transformationMethod is android.text.method.PasswordTransformationMethod)
            assertTrue(dialog.window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
            capture(panel, if (tv) "provider-login-tv" else "provider-login-phone")
            inputs.first().setText("ftp://invalid.example")
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            assertNotNull(inputs.first().error)
            screens.dismissDialog()
            val show = Choice(Catalog.SHOW, "On the coast", "18")
            val options = Choices(listOf(1,2,10).map { Choice(Catalog.SEASON, show.name, show.id, it) })
            val screen = Screen.Provider(lists, show, options)
            val view = screens.provider(screen, Design(activity)) as ViewGroup
            activity.setContentView(view)
            idle()
            capture(view, if (tv) "seasons-tv" else "seasons-phone")
            val list = view.descendants.filterIsInstance<ListView>().single()
            list.performItemClick(list.getChildAt(1), 1, 1)
            idle()
            val confirm = ShadowAlertDialog.getLatestAlertDialog().window!!.decorView as ViewGroup
            val text = confirm.descendants.filterIsInstance<TextView>().joinToString(" ") { it.text }
            assertTrue(text.contains("On the coast Season 2"))
            assertTrue(text.contains("encrypted credentials stay on this device") && !text.contains("password"))
            screens.dismissDialog()
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneProviderLoginAndSeasonReview() = checkProvider(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvProviderLoginAndSeasonReview() = checkProvider(true)

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneArtwork() = checkArtwork(false)
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvArtwork() = checkArtwork(true)

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneCatchup() = checkCatchup(false)
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvCatchup() = checkCatchup(true)

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneRadio() = checkRadio(false)
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvRadio() = checkRadio(true)

    private fun checkRadio(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val design = Design(activity)
            val station = Title(1, "Night FM", "Music", "radio", 0.0, false)
            val details = titleDetails(design, station, model, {})
            activity.setContentView(details)
            val looper = shadowOf(Looper.getMainLooper())
            looper.idle()
            assertTrue(details.button("Listen").isEnabled)
            assertFalse(details.descendants.filterIsInstance<Button>().any { it.text == "Watch live" })
            val player = androidx.media3.exoplayer.ExoPlayer.Builder(activity).build()
            try {
                val view = RadioView(design, station, player) { fail("Unexpected retry") }
                activity.setContentView(view)
                looper.idle()
                val action = view.button("Listen")
                if (tv) assertTrue(action.hasFocus())
                action.performClick()
                looper.idle()
                assertTrue(player.playWhenReady)
                assertEquals("Pause", action.text)
                action.performClick()
                looper.idle()
                assertFalse(player.playWhenReady)
                assertEquals("Listen", action.text)
                capture(view, if (tv) "radio-tv" else "radio-phone")
            } finally {
                player.release()
            }
        }
    }

    private fun checkCatchup(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val now = System.currentTimeMillis() / 1000
            val show = Programme(now - 3600, now - 1800, "Evening news", "World headlines.", archiveDays = 1)
            val item = Title(1, "World News", "News", "live", 0.0, false)
            fun details(listing: Programme): ViewGroup {
                val view = titleDetails(Design(activity), item.copy(guide = listOf(listing)), model, {}, listing.start)
                activity.setContentView(view)
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(view.button(activity.getString(R.string.watch_live)).isEnabled)
                return view
            }
            val replay = activity.getString(R.string.replay)
            val view = details(show)
            assertTrue(view.button(replay).isEnabled)
            if (tv) assertTrue(view.button(activity.getString(R.string.watch_live)).hasFocus())
            capture(view, if (tv) "catchup-tv" else "catchup-phone")
            for (other in listOf(show.copy(archiveDays = 0), show.copy(stop = now + 60),
                show.copy(start = now - 90000, stop = now - 87000))) {
                assertFalse(details(other).descendants.filterIsInstance<Button>().any { it.text == replay })
            }
        }
    }

    private fun checkArtwork(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val now = System.currentTimeMillis() / 1000
            val show = Programme(now - 300, now + 900, "Evening news", "Headlines from around the world.", true)
            val item = Title(1, "World News", "News", "live", 0.0, false, guide = listOf(show))
            val image = readImage(logoDocument(1600, 900).inputStream(), 768)
            assertTrue(image.width <= 768 && image.height <= 768)
            val looper = shadowOf(Looper.getMainLooper())
            fun open(load: suspend () -> Bitmap?): android.widget.ScrollView {
                val view = titleDetails(Design(activity), item, model, {}, now, loadArtwork = { _, selected ->
                    assertEquals(show, selected)
                    load()
                })
                activity.setContentView(view)
                looper.idle()
                assertTrue(view.descendants.filterIsInstance<TextView>().any { it.text == show.description })
                if (tv) assertTrue(view.button(activity.getString(R.string.watch_live)).hasFocus())
                return view
            }
            val pending = kotlinx.coroutines.CompletableDeferred<Bitmap?>()
            val view = open { pending.await() }
            val art = view.descendants.filterIsInstance<ProgrammeArtwork>().single()
            val picture = art.descendants.filterIsInstance<ImageView>().single()
            assertTrue(art.isShown && picture.drawable == null)
            pending.complete(image)
            looper.idle()
            assertSame(image, (picture.drawable as BitmapDrawable).bitmap)
            capture(view, if (tv) "artwork-tv" else "artwork-phone")
            var cancelled = false
            open { try { kotlinx.coroutines.awaitCancellation() } finally { cancelled = true } }
            val failed = open { null }
            assertTrue(cancelled)
            val fallback = failed.descendants.filterIsInstance<ProgrammeArtwork>().single()
            assertTrue(fallback.isShown)
            val station = fallback.descendants.filterIsInstance<ImageView>().single().drawable as BitmapDrawable
            assertEquals(144, station.bitmap.width)
            assertNotSame(image, station.bitmap)
            assertTrue(failed.button(activity.getString(R.string.watch_live)).isEnabled)
        }
    }

    private fun checkGuide(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val screens = Screens(activity, model) {}
            val now = System.currentTimeMillis() / 1000
            val live = Title(1, "World News", "News", "live", 0.0, true, guide = listOf(
                Programme(now - 600, now + 600, "Evening news", "Headlines from around the world."),
                Programme(now + 600, now + 1200, "Weather", "")))
            val other = live.copy(id = 2, title = "Sports", guide = emptyList(), favorite = false)
            val screen = Screen.Library(member, Page(listOf(live, other), null), Filter("live"), 1, null)
            val root = screens.library(screen, Design(activity)) as ViewGroup
            activity.setContentView(root)
            fun idle() = shadowOf(Looper.getMainLooper()).idle()
            idle()
            val list = root.descendants.filterIsInstance<ListView>().single()
            val labels = list.descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()
            assertTrue(labels.any { it.startsWith("Now") && it.endsWith("Evening news") })
            assertTrue(labels.any { it.startsWith("Next") && it.endsWith("Weather") })
            capture(root, if (tv) "guide-tv" else "guide-phone")
            list.performItemClick(list.getChildAt(0), 0, 1)
            idle()
            val panel = ShadowAlertDialog.getLatestAlertDialog().window!!.decorView as ViewGroup
            assertTrue(panel.descendants.filterIsInstance<TextView>().any { it.text == "Headlines from around the world." })
            capture(panel, if (tv) "guide-detail-tv" else "guide-detail-phone")
            screens.dismissDialog()
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneGuide() = checkGuide(false)
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun televisionGuide() = checkGuide(true)

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneTimeline() = checkTimeline(false)
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun televisionTimeline() = checkTimeline(true)

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun gridSwipesAndRemoteLoadOnlyAtTheEdges() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val pos = GuidePosition(playlist = 42, time = 1800000000)
            val items = List(12) { Title(it + 1, "Channel $it", "", "live", 0.0, false) }
            val state = Screen.Timeline(member, Page(items, 12), pos)
            val reads = mutableListOf<GuidePosition>()
            val grid = GuideGrid(Design(activity), state, { reads.add(it) }, { _, _ -> }, { _, _ -> })
            grid.layout(0, 0, 350, 345)
            fun swipe(x: Float, y: Float) {
                val start = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, 200f, 160f, 0)
                val up = MotionEvent.obtain(start, start + 100, MotionEvent.ACTION_UP, x, y, 0)
                grid.dispatchTouchEvent(down)
                grid.dispatchTouchEvent(up)
                down.recycle()
                up.recycle()
            }
            val left = pos.left
            swipe(60f, 160f)
            assertEquals(left + TICK, pos.left)
            swipe(200f, 50f)
            assertTrue(pos.first > 0)
            assertTrue(reads.isEmpty())
            fun key(code: Int) = grid.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            repeat(items.lastIndex - pos.row) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            val next = reads.single()
            assertEquals(GuideRequest(pos.start, 12, playlist = 42), next.request)
            assertEquals(0, next.row)
            assertEquals(13, next.page(0, 13).before)
            assertTrue(next.filter().favorites)
            assertEquals(0, next.filter().request.after)
            repeat(4) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
            assertEquals(2, reads.size)
            assertEquals(pos.start + GUIDE_WINDOW, reads.last().time)
            assertEquals(pos.channel, reads.last().channel)
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneProgrammeSearch() = checkLookup(false)
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun televisionProgrammeSearch() = checkLookup(true)

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneGuideEditor() = checkEditor(false)
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun televisionGuideEditor() = checkEditor(true)

    private fun checkEditor(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val item = Title(11, "World News", "News", "live", 0.0, false)
            val timeline = Screen.Timeline(member, Page(listOf(item), null), GuidePosition(playlist = 7))
            val ids = GuidePage(listOf("news.local", "news.north", "news.south", "news.world"), true)
            val editor = Screen.GuideEditor(timeline, item, GuideSettings(8, "news", "news.north", -60, ids))
            val root = guideEditorView(Design(activity), editor, model) as ViewGroup
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            val fields = root.descendants.filterIsInstance<EditText>().toList()
            if (tv) assertTrue(fields.first().hasFocus())
            capture(root, if (tv) "editor-tv" else "editor-phone")
            val list = root.descendants.filterIsInstance<ListView>().single()
            list.performItemClick(list.getChildAt(0), 0, 0)
            assertEquals("news.local", editor.draft.channel)
            fields.last().setText("-1500")
            root.button("Save").performClick()
            assertNotNull(fields.last().error)
            root.button("Reset").performClick()
            assertEquals("", editor.draft.channel)
            assertEquals("0", editor.draft.minutes)
            assertEquals(-60, editor.settings.minutes)
        }
    }

    private fun checkLookup(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val pos = GuidePosition(group = "Travel", favorites = true)
            val guide = Screen.Timeline(member, Page(emptyList(), null), pos)
            val search = Screen.GuideLookup(guide, query = "")
            val design = Design(activity)
            fun show(state: Screen.GuideLookup): ViewGroup {
                val root = guideLookupView(design, state, model) as ViewGroup
                activity.setContentView(root)
                shadowOf(Looper.getMainLooper()).idle()
                return root
            }
            val form = show(search)
            val field = form.descendants.filterIsInstance<EditText>().single()
            assertTrue(field.hasFocus())
            field.setText("***")
            form.button("Search").performClick()
            assertNotNull(field.error)
            val results = List(7) { i ->
                val from = pos.start + TICK * i
                ProgrammeHit(i + 1, "Discovery", Programme(from, from + TICK, "Across Europe · Part ${i+1}", ""))
            }
            val found = show(search.copy(query = "Across", hits = GuidePage(results, true),
                channels=GuidePage(listOf(ChannelHit(44,"Across TV")))))
            val list = found.descendants.filterIsInstance<ListView>().single()
            assertEquals(8, list.count)
            assertEquals("Across TV",list.getItemAtPosition(0))
            assertEquals(results.first().show.title,list.getItemAtPosition(1))
            if (tv) assertTrue(list.hasFocus())
            found.assertNoPaging()
            capture(found, if (tv) "search-tv" else "search-phone")
            val groups = show(Screen.GuideLookup(guide, groups = GuidePage(listOf("", "News", "Travel"))))
            assertTrue(groups.button("All groups").isEnabled)
            assertTrue(groups.button("My groups").isEnabled)
            capture(groups, if (tv) "groups-tv" else "groups-phone")
            assertTrue(groups.descendants.filterIsInstance<TextView>().any { it.text == "Ungrouped" })
            if (tv) assertEquals(2, groups.descendants.filterIsInstance<ListView>().single().selectedItemPosition)
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneChannelGroupManagement() = checkChannelGroups(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvChannelGroupManagement() = checkChannelGroups(true)

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneEditChannelNameAndNumber() = checkChannelEditor(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvEditChannelNameAndNumber() = checkChannelEditor(true)

    private fun checkChannelEditor(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val item = Title(42, "World News HD", "News", "live", 0.0, false)
            val guide = Screen.Timeline(member, Page(listOf(item), null), GuidePosition())
            val editor = Screen.ChannelEditor(guide, item, ChannelLabel(item.title, null, null, 0))
            fun render(): ViewGroup {
                val root = channelEditorView(Design(activity), editor, model) as ViewGroup
                activity.setContentView(root)
                shadowOf(Looper.getMainLooper()).idle()
                return root
            }
            val form = render()
            val (name, number) = form.descendants.filterIsInstance<EditText>().toList()
            if (tv) assertTrue(name.hasFocus())
            assertEquals(item.title, name.hint)
            name.setText("Evening news")
            number.setText("0")
            form.button("Save").performClick()
            assertNotNull(number.error)
            number.setText("718")
            assertEquals("718", editor.draft.number)
            val restored = render()
            val inputs = restored.descendants.filterIsInstance<EditText>().toList()
            assertEquals(listOf("Evening news", "718"), inputs.map { it.text.toString() })
            assertTrue(restored.button("Save").bottom <= restored.height)
            capture(restored, if (tv) "channel-editor-tv" else "channel-editor-phone")
            restored.button("Reset").performClick()
            assertTrue(inputs.all { it.text.isEmpty() })
            assertNull(editor.draft.error())
            assertEquals("World News HD", editor.label.original)
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneChannelLogo() = checkLogo(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvChannelLogo() = checkLogo(true)

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneLiveControls() = checkLiveControls(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvLiveControls() = checkLiveControls(true)

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneMiniGuide() = checkMiniGuide(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvMiniGuide() = checkMiniGuide(true)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun miniGuideRefreshPreservesFocusAndCloseCancelsPendingSelection() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val main = shadowOf(Looper.getMainLooper())
            fun layout() = main.idleFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            val one = Title(1, "News", "", "live", 0.0, false)
            val two = Title(2, "Sport", "", "live", 0.0, false)
            var page = Page(listOf(one, two), null)
            var choosing = false
            var started = false
            val guide = MiniGuide(Design(activity), kotlinx.coroutines.MainScope(), one.id, { page }, {
                choosing = true
                kotlinx.coroutines.delay(500)
                started = true
                true
            }) {}
            activity.setContentView(guide)
            guide.show()
            layout()
            fun rows() = guide.descendants.filterIsInstance<MiniChannelRow>().toList()
            rows().first().performClick()
            assertFalse(guide.isShown)
            assertFalse(choosing)
            guide.show()
            layout()
            val focused = rows()[1]
            focused.requestFocus()
            val now = System.currentTimeMillis() / 1000
            val live = Programme(now - 300, now + 3600, "Match", "")
            page = Page(listOf(two.copy(guide = listOf(live)), one), null)
            main.idleFor(61, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(focused.hasFocus())
            assertTrue(focused.contentDescription.contains("Match"))
            assertFalse(rows()[0].contentDescription.contains("Match"))
            focused.performClick()
            layout()
            assertTrue(choosing)
            guide.hide()
            main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
            assertFalse(started)
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phoneLiveInfo() = checkLiveInfo(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvLiveInfo() = checkLiveInfo(true)

    private fun checkLiveInfo(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val main = shadowOf(Looper.getMainLooper())
            fun advance(ms: Long = 100) = main.idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
            val start = System.currentTimeMillis() / 1000
            var now = start
            val show = Programme(start - 1200, start + 600, "The morning report", "")
            val next = Programme(show.stop, show.stop + 900, "Around the world", "")
            val station = Title(42, "42 · World News HD", "News", "live", 0.0, false)
            var reply: Title? = station.copy(guide = listOf(show, next))
            var reads = 0
            var slow = false
            val toggles = mutableListOf<Boolean>()
            val overlay = ChannelInfo(Design(activity), kotlinx.coroutines.MainScope(), station, {
                reads++
                if (slow) kotlinx.coroutines.delay(1000)
                reply
            }, { now }) { toggles.add(it) }
            val root = android.widget.FrameLayout(activity).apply {
                setBackgroundColor(activity.getColor(R.color.sky_dusk))
                addView(overlay)
            }
            activity.setContentView(root)
            fun shows(value: String) = overlay.descendants.filterIsInstance<TextView>()
                .any { it.isShown && value in it.text }
            val bar = overlay.descendants.filterIsInstance<android.widget.ProgressBar>().single()
            overlay.show()
            advance()
            assertTrue(shows(station.title) && shows(show.title) && shows(next.title))
            assertTrue(shows("10 min left"))
            assertTrue(bar.isShown)
            assertEquals(1200, bar.progress)
            assertEquals(1800, bar.max)
            if (tv) assertTrue(overlay.button("Close").hasFocus())
            capture(root, if (tv) "channel-info-tv" else "channel-info-phone")
            now += 1
            advance(1000)
            assertEquals(1201, bar.progress)
            assertEquals(1, reads)
            now = show.stop
            reply = station.copy(guide = listOf(next))
            advance(1000)
            assertEquals(2, reads)
            assertFalse(shows(show.title))
            assertTrue(shows(next.title))
            assertEquals(0, bar.progress)
            if (tv) assertTrue(overlay.button("Close").hasFocus())
            now += 60
            reply = station.copy(guide = listOf(next.copy(start = now + 5)))
            advance(1000)
            assertTrue(shows("No guide information") && shows(next.title))
            assertFalse(bar.isShown)
            now += 5
            reply = station.copy(id = 43, title = "Adjacent channel")
            advance(5000)
            assertTrue(shows("Channel information unavailable"))
            assertFalse(shows("Adjacent channel"))
            reply = station
            overlay.button("Reload guide").performClick()
            advance()
            assertTrue(shows("No guide information"))
            assertFalse(shows(next.title))
            overlay.button("Close").performClick()
            assertFalse(overlay.isShown)
            slow = true
            overlay.show()
            advance()
            assertTrue(shows("Loading guide"))
            val downTime = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val tap = MotionEvent.obtain(downTime, downTime + action * 30L, action, root.width / 2f, 20f, 0)
                assertTrue(root.dispatchTouchEvent(tap))
                tap.recycle()
            }
            advance()
            assertFalse(overlay.isShown)
            val stopped = reads
            advance(61000)
            assertEquals(stopped, reads)
            assertFalse(overlay.isShown)
            assertFalse(shows(station.title))
            assertEquals(listOf(true, false, true, false), toggles)
        }
    }

    private fun checkMiniGuide(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val now = System.currentTimeMillis() / 1000
            val news = Title(12, "World News HD", "News", "live", 0.0, true, guide = listOf(
                Programme(now - 360, now + 60, "The morning report", ""),
                Programme(now + 60, now + 3600, "In conversation", "")))
            val music = news.copy(id = 14, channelPosition = 14, title = "Live music", guide = emptyList())
            val sport = news.copy(id = 18, channelPosition = 18, title = "Sport", guide = listOf(
                Programme(now + 7200, now + 9000, "Quarter-finals", "")))
            val main = shadowOf(Looper.getMainLooper())
            fun layout() = main.idleFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            val requested = mutableListOf<Int?>()
            val selected = mutableListOf<Int>()
            var response: Page? = Page(listOf(news, music, sport), 18)
            var slow = false
            val panel = MiniGuide(Design(activity), kotlinx.coroutines.MainScope(), news.id, {
                requested.add(it)
                if (it==18) return@MiniGuide Page(listOf(sport.copy(id=19,title="Arts")),null,0)
                if (slow) kotlinx.coroutines.delay(500)
                response
            }, { selected.add(it); it == music.id }) {}
            activity.setContentView(panel, ViewGroup.LayoutParams(if (tv) 400 else 360, if (tv) 540 else 430))
            fun rows() = panel.descendants.filterIsInstance<MiniChannelRow>().toList()
            panel.show()
            layout()
            val first = rows().first()
            if (tv) assertTrue(first.hasFocus())
            assertTrue(first.contentDescription.contains("In conversation"))
            assertTrue(rows()[1].contentDescription.contains("No guide information"))
            assertTrue(rows()[2].contentDescription.contains("Quarter-finals"))
            capture(panel, if (tv) "mini-guide-tv" else "mini-guide-phone")
            first.update(news, now + 60)
            assertFalse(first.contentDescription.contains("morning report"))
            assertTrue(first.contentDescription.contains("In conversation"))
            panel.assertNoPaging()
            panel.scrollToEnd()
            assertEquals(18, requested.last())
            assertEquals(4,rows().size)
            assertSame(first,rows().first())
            assertTrue(selected.isEmpty())
            rows()[2].performClick()
            layout()
            response = null
            panel.button("Reload guide").performClick()
            layout()
            assertTrue(panel.descendants.filterIsInstance<TextView>().any { it.text.contains("load channels") })
            response = Page(emptyList(), null)
            panel.button("Reload guide").performClick()
            layout()
            assertTrue(panel.descendants.filterIsInstance<TextView>().any { it.text.contains("No channels") })
            response = Page(listOf(news, music), null)
            panel.button("Reload guide").performClick()
            layout()
            rows()[1].performClick()
            layout()
            assertEquals(listOf(18, 14), selected)
            assertFalse(panel.isShown)
            slow = true
            panel.show()
            layout()
            panel.button("Close").performClick()
            main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(rows().isEmpty())
            assertFalse(panel.isShown)
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneChannelPad() = checkChannelPad(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvChannelPad() = checkChannelPad(true)

    private fun checkChannelPad(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val main = shadowOf(Looper.getMainLooper())
            fun layout() = main.idleFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            val attempts = mutableListOf<Int>()
            val accepted = mutableListOf<Int>()
            val pad = ChannelPad(Design(activity), kotlinx.coroutines.MainScope(), { number ->
                attempts.add(number)
                kotlinx.coroutines.delay(500)
                if (number == 718) {
                    accepted.add(number)
                    null
                } else R.string.tune_missing
            }) {}
            activity.setContentView(pad, ViewGroup.LayoutParams(if (tv) 400 else 360, if (tv) 540 else 430))
            fun click(key: String) = pad.button(key).performClick()
            fun shows(text: String) = pad.descendants.filterIsInstance<TextView>().any { it !is Button && it.text == text }
            fun key(code: Int) {
                assertTrue(pad.handle(KeyEvent(KeyEvent.ACTION_DOWN, code)))
                assertTrue(pad.handle(KeyEvent(KeyEvent.ACTION_UP, code)))
            }
            assertFalse(pad.handle(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)))
            pad.show()
            layout()
            if (tv) assertTrue(pad.button("1").hasFocus())
            click("Tune")
            assertTrue(shows(activity.getString(R.string.tune_invalid)))
            click("0")
            click("Tune")
            assertTrue(attempts.isEmpty())
            click("Del")
            click("7")
            click("1")
            click("8")
            layout()
            assertTrue(shows("718"))
            capture(pad, if (tv) "channel-pad-tv" else "channel-pad-phone")
            main.idleFor(3, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(attempts.isEmpty())
            click("Tune")
            click("Tune")
            layout()
            assertTrue(shows(activity.getString(R.string.tune_loading)))
            key(KeyEvent.KEYCODE_DEL)
            main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(accepted.isEmpty())
            assertTrue(shows("71"))
            click("Tune")
            main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(shows(activity.getString(R.string.tune_missing)))
            key(KeyEvent.KEYCODE_NUMPAD_8)
            layout()
            assertTrue(pad.button("Tune").hasFocus())
            key(KeyEvent.KEYCODE_NUMPAD_ENTER)
            layout()
            click("Close")
            main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(accepted.isEmpty())
            assertFalse(pad.isShown)
            key(KeyEvent.KEYCODE_7)
            key(KeyEvent.KEYCODE_NUMPAD_1)
            key(KeyEvent.KEYCODE_8)
            assertTrue(pad.handle(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_8, 1)))
            assertTrue(shows("718"))
            click("Tune")
            main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
            assertFalse(pad.isShown)
            assertEquals(listOf(718, 71, 718, 718), attempts)
            assertEquals(listOf(718), accepted)
            repeat(7) { key(KeyEvent.KEYCODE_9) }
            key(KeyEvent.KEYCODE_NUMPAD_ENTER)
            layout()
            assertTrue(shows(activity.getString(R.string.tune_invalid)))
            assertEquals(4, attempts.size)
            pad.hide()
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phonePlaybackTracks() = checkTracks(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvPlaybackTracks() = checkTracks(true)

    @Test @Config(qualifiers="w320dp-h640dp-port") fun phoneCaptionGroups() = checkCaptionGroups("phone")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvCaptionGroups() = checkCaptionGroups("tv")

    private fun checkCaptionGroups(device: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            val source = sampleAddon("CinemaSubtitles")
            val addonRows = (0..182).map { index ->
                val lang = when (index) {
                    0 -> "eng"
                    1 -> "en-US"
                    in 2..21 -> "en"
                    else -> listOf("ger", "fre", "ita", "spa", "nor", "swe", "ara", "dan")[index % 8]
                }
                val name = if (index == 0) "Extended edition with descriptions of sound and music for English speaking viewers" else lang
                AddonLink(source, "https://cdn.invalid/$index", name, emptyList(), lang = lang)
            }
            val format = Format.Builder().setLanguage("en").setSampleMimeType(MimeTypes.TEXT_VTT).build()
            val tracks = Tracks(listOf(Tracks.Group(TrackGroup("en", format), false,
                intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(false))))
            val engine = androidx.media3.exoplayer.ExoPlayer.Builder(activity).build()
            val player = object : androidx.media3.common.ForwardingPlayer(engine) {
                override fun getCurrentTracks() = tracks
            }
            val scope = kotlinx.coroutines.MainScope()
            val state = Screen.Playing(Stream("https://cdn.invalid/movie", Position(0.0, 0)), null)
            val defaults = TrackDefaults(subtitles = TrackDefaults.OFF)
            val results = kotlinx.coroutines.flow.MutableStateFlow(addonRows)
            val captions = AddonCaptions(androidx.media3.ui.PlayerView(activity), player,
                defaults, VideoTiming(defaults.video), scope, state) { results }
            val dialog = TrackDialog(design, player, captions)
            fun idle() = shadowOf(Looper.getMainLooper()).idleFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            try {
                captions.start()
                dialog.show()
                idle()
                val root = dialog.window!!.decorView as ViewGroup
                val english = root.button("English · 23")
                assertTrue(root.descendants.filterIsInstance<Button>().count() < 15)
                capture(root, "caption-groups-$device")
                english.performClick()
                idle()
                val detail = ShadowAlertDialog.getLatestAlertDialog()
                val list = detail.listView
                assertEquals(23, list.count)
                if (device == "tv") {
                    assertTrue(list.hasFocus())
                    assertEquals(0, list.selectedItemPosition)
                    assertTrue(list.getChildAt(0).isSelected)
                }
                val label = list.getChildAt(1) as TextView
                assertTrue(label.text.contains(addonRows.first().name))
                assertTrue(label.lineCount >= 2 && label.height >= label.layout.height)
                assertTrue((0 until label.lineCount).all { label.layout.getEllipsisCount(it) == 0 })
                capture(detail.window!!.decorView as ViewGroup, "caption-list-$device")
                list.setSelection(1)
                val late = AddonLink(source, "https://cdn.invalid/late", "New release", emptyList(), lang = "en")
                results.value = listOf(late) + addonRows
                idle()
                assertEquals(24, list.count)
                if (device == "tv") assertEquals(2, list.selectedItemPosition)
                list.performItemClick(list.getChildAt(0), 0, 0)
                idle()
                assertFalse(dialog.isShowing)
                assertTrue(engine.trackSelectionParameters.overrides.containsKey(tracks.groups.single().mediaTrackGroup))
            } finally {
                dialog.dismiss()
                captions.release()
                scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
                engine.release()
            }
        }
    }

    private fun checkTracks(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            fun group(id: String, language: String, audio: Boolean, selected: Boolean = false,
                      support: Int = C.FORMAT_HANDLED): Tracks.Group {
                val format = Format.Builder().setLanguage(language)
                    .setSampleMimeType(if (audio) MimeTypes.AUDIO_AAC else MimeTypes.TEXT_VTT)
                    .setSelectionFlags(if (audio) 0 else C.SELECTION_FLAG_FORCED).build()
                return Tracks.Group(TrackGroup(id, format), false, intArrayOf(support), booleanArrayOf(selected))
            }
            val main = group("main", "en", true, true)
            val dub = group("dub", "de", true)
            val text = group("text", "en", false)
            val unsupported = group("bad", "es", true, support = C.FORMAT_UNSUPPORTED_SUBTYPE)
            val picture=Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265)
                .setWidth(3840).setHeight(2160).setFrameRate(23.976f).setAverageBitrate(16000000).build()
            val video=Tracks.Group(TrackGroup("video",picture),false,intArrayOf(C.FORMAT_HANDLED),booleanArrayOf(true))
            val tracks = Tracks(listOf(main, dub, unsupported, text,video))
            val audio = trackOptions(design, tracks, C.TRACK_TYPE_AUDIO)
            val subtitles = trackOptions(design, tracks, C.TRACK_TYPE_TEXT)
            assertEquals(2, audio.size)
            assertTrue(audio.first().selected)
            assertTrue(subtitles.first().selected)
            assertTrue(subtitles.last().label.endsWith("Forced"))
            val same = Tracks(listOf(main, group("commentary", "en", true)))
            assertEquals(2, trackOptions(design, same, C.TRACK_TYPE_AUDIO).map { it.label }.distinct().size)

            var parameters = TrackSelectionParameters.DEFAULT
            var closed = false
            fun show(data: Tracks, loading: Boolean = false, failed: Boolean = false): ViewGroup {
                val view = trackMenu(design, data, loading, failed, { closed = true }) { parameters = it.applyTo(parameters) }
                activity.setContentView(view)
                shadowOf(Looper.getMainLooper()).idleFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                return view
            }
            val root = show(tracks)
            if (tv) assertTrue(root.button(audio.first().label).hasFocus())
            val videoRow=root.button(trackOptions(design,tracks,C.TRACK_TYPE_VIDEO).single().label)
            assertTrue(videoRow.text.contains("23.98 fps"))
            assertTrue(videoRow.layout.lineCount>=2)
            assertTrue(videoRow.height>=videoRow.layout.height)
            if(tv)assertEquals(3,root.descendants.filterIsInstance<android.widget.ScrollView>().count())
            capture(root, if (tv) "tracks-tv" else "tracks-phone")
            root.button(audio.last().label).performClick()
            root.button(subtitles.last().label).performClick()
            assertEquals(setOf(dub.mediaTrackGroup, text.mediaTrackGroup), parameters.overrides.keys)
            root.button("Off").performClick()
            assertEquals(setOf(dub.mediaTrackGroup), parameters.overrides.keys)
            assertTrue(C.TRACK_TYPE_TEXT in parameters.disabledTrackTypes)
            root.button(subtitles.last().label).performClick()
            assertFalse(C.TRACK_TYPE_TEXT in parameters.disabledTrackTypes)
            fun ViewGroup.shows(id: Int) = descendants.filterIsInstance<TextView>().any { it.text == activity.getString(id) }
            assertTrue(show(Tracks.EMPTY, loading = true).shows(R.string.track_loading))
            assertTrue(show(Tracks.EMPTY, failed = true).shows(R.string.failed))
            assertTrue(show(Tracks(listOf(unsupported))).shows(R.string.track_unsupported))
            val empty = show(Tracks.EMPTY)
            assertTrue(empty.shows(R.string.track_none_audio) && empty.shows(R.string.track_none_subtitles))
            if (tv) assertTrue(empty.button("Close").hasFocus())
            empty.button("Close").performClick()
            assertTrue(closed)
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phonePlaybackSpeed() = checkSpeed("phone")

    @Test @Config(qualifiers="w1024dp-h768dp-land")
    fun tabletPlaybackSpeed() = checkSpeed("tablet")

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvPlaybackSpeed() = checkSpeed("tv")

    @Test @Config(qualifiers="w320dp-h520dp-port")
    fun largeTextPlaybackSpeed() = checkSpeed("large")

    @Test @Config(qualifiers="w375dp-h780dp-port") fun phoneVideoOptions() = checkVideoOptions("phone")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun tabletVideoOptions() = checkVideoOptions("tablet")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun tvVideoOptions() = checkVideoOptions("tv")
    @Test @Config(qualifiers="w320dp-h520dp-port") fun largeTextVideoOptions() = checkVideoOptions("large")

    private fun checkVideoOptions(layout: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val context = if (layout == "large") {
                val config = android.content.res.Configuration(activity.resources.configuration).apply { fontScale = 1.8f }
                android.view.ContextThemeWrapper(activity, android.R.style.Theme_Material).apply {
                    applyOverrideConfiguration(config)
                }
            } else activity
            val design = Design(context)
            val player = playbackEngine(activity, null, TrackDefaults())
            val video = VideoView(context, true)
            activity.setContentView(video)
            video.player = player
            val timing = VideoTiming(VideoSettings())
            var saved = VideoSettings()
            val dialog = PlaybackOptions(design, player, PlaybackInfo(), video, timing) { saved = it }
            val main = shadowOf(Looper.getMainLooper())
            fun root(): ViewGroup {
                main.idle()
                return dialog.window!!.decorView as ViewGroup
            }
            fun plus(name: String) = root().descendants.filterIsInstance<Button>().single {
                it.contentDescription?.startsWith("Increase, $name") == true
            }
            try {
                dialog.show()
                val menu = root()
                capture(menu, "options-$layout")
                if (design.tv) {
                    assertTrue(menu.button("Playback statistics").hasFocus())
                    val attributes = dialog.window!!.attributes
                    assertEquals(0, attributes.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    assertEquals(0, attributes.windowAnimations)
                }
                assertFalse(menu.button("Reading tracks…").isEnabled)
                plus("Audio delay").performClick()
                plus("Subtitle delay").performClick()
                menu.button("Aspect ratio · Automatic").performClick()
                root().button("4∶3").performClick()
                root().button("Crop to fill · Off").performClick()
                plus("Zoom").performClick()
                assertEquals(VideoSettings(50, 100, VideoRatio.STANDARD, true, 110), saved)
                assertEquals(saved, timing.settings)
                val increment = plus("Zoom")
                if (design.tv) increment.requestFocus()
                repeat(9) { increment.performClick() }
                assertEquals(200, saved.zoom)
                assertFalse(increment.isEnabled)
                if (design.tv) assertTrue(menu.findFocus().contentDescription.startsWith("Decrease, Zoom"))
                main.idle()
                val surface = video.videoSurfaceView!!
                assertEquals(4f / 3, surface.width.toFloat() / surface.height, .02f)
                assertTrue(surface.scaleX >= 1.1f)
                assertEquals(1f, video.subtitleView!!.scaleX)
                menu.button("Playback statistics").performClick()
                capture(root(), "stats-$layout")
                assertTrue(root().descendants.filterIsInstance<TextView>().any {
                    it.text.toString() == "Network estimate for quality selection\nUnavailable"
                })
                dialog.onBackPressedDispatcher.onBackPressed()
                if (design.tv) assertTrue(root().button("Playback statistics").hasFocus())
                root().button("Reset picture and delays").performClick()
                assertEquals(VideoSettings(), saved)
                assertEquals(1f, surface.scaleX)
                dialog.onBackPressedDispatcher.onBackPressed()
                assertFalse(dialog.isShowing)
                dialog.show()
                root().button("Close").performClick()
                assertFalse(dialog.isShowing)
            } finally {
                dialog.dismiss()
                video.player = null
                player.release()
            }
        }
    }

    private fun checkSpeed(layout: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val context = if (layout == "large") {
                val config = android.content.res.Configuration(activity.resources.configuration).apply { fontScale = 1.8f }
                android.view.ContextThemeWrapper(activity, android.R.style.Theme_Material).apply {
                    applyOverrideConfiguration(config)
                }
            } else activity
            val design = Design(context)
            val player = androidx.media3.exoplayer.ExoPlayer.Builder(activity).build()
            val stream = Stream("https://media.invalid/movie", Position(0.0, 0))
            val title = Title(42, "A long title ".repeat(10), "", "vod", 0.0, false)
            val state = Screen.Playing(stream, title)
            val speed = requireNotNull(PlaybackSpeed.forTitle(design, player, state))
            val main = shadowOf(Looper.getMainLooper())
            fun open(): ViewGroup {
                speed.button.performClick()
                main.idle()
                return ShadowAlertDialog.getLatestAlertDialog().window!!.decorView as ViewGroup
            }
            try {
                for (kind in listOf("radio", "live", "replay", null)) {
                    val other = Screen.Playing(stream, kind?.let { title.copy(kind = it) })
                    assertNull(PlaybackSpeed.forTitle(design, player, other))
                }
                val header = playerHeader(design, title, false, {}, {}, {}, {}, {}, speed, {})
                activity.setContentView(header)
                main.idle()
                assertEquals("Playback speed, 1×", header.button("1×").contentDescription)
                val first = open()
                if (design.tv) assertTrue(first.button("1× · Normal").hasFocus())
                capture(first, "speed-$layout")
                first.button("1.75×").performClick()
                main.idle()
                assertEquals(1.75f, state.speed)
                assertEquals(1.75f, player.playbackParameters.speed)
                assertFalse(player.playWhenReady)
                assertEquals("1.75×", speed.button.text)
                for (control in listOf(header.button("Back"), speed.button, header.button("Tracks"))) {
                    assertTrue(control.getGlobalVisibleRect(android.graphics.Rect()))
                    assertEquals(1, control.lineCount)
                    assertTrue(control.right <= header.width)
                }
                val heading = header.descendants.filterIsInstance<TextView>().single { it.text == title.title }
                assertTrue(heading.width >= design.dp(100))
                if (layout == "large") {
                    val top=IntArray(2)
                    val button=IntArray(2)
                    heading.getLocationOnScreen(top)
                    speed.button.getLocationOnScreen(button)
                    assertTrue(top[1] >= button[1]+speed.button.height)
                }
                capture(header, "speed-header-$layout")
                val second = open()
                assertEquals("1.75×, selected", second.button("1.75×").contentDescription)
                if (design.tv) assertTrue(second.button("1.75×").hasFocus())
                second.button("Close").performClick()
                assertEquals(1.75f, state.speed)
                player.setPlaybackSpeed(.75f)
                main.idle()
                assertEquals("0.75×", speed.button.text)
                assertEquals(.75f, state.speed)
                open().button("1× · Normal").performClick()
                assertEquals(1f, state.speed)
                player.setPlaybackSpeed(2f)
                val selected = open().button("2×")
                val bounds = android.graphics.Rect()
                assertTrue(selected.getGlobalVisibleRect(bounds))
                assertEquals(selected.height, bounds.height())
            } finally {
                speed.release()
                player.release()
            }
            assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing)
        }
    }

    @Test fun unsupportedPlaybackSpeedLeavesThePlayerAtNormalSpeed() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val engine = androidx.media3.exoplayer.ExoPlayer.Builder(activity).build()
            val player = object : androidx.media3.common.ForwardingPlayer(engine) {
                override fun isCommandAvailable(command: Int) =
                    command != androidx.media3.common.Player.COMMAND_SET_SPEED_AND_PITCH && super.isCommandAvailable(command)
            }
            val stream = Stream("https://media.invalid/series/1", Position(0.0, 0))
            val state = Screen.Playing(stream, Title(1, "Episode", "", "episode", 0.0, false))
            state.speed = 1.5f
            val speed = requireNotNull(PlaybackSpeed.forTitle(Design(activity), player, state))
            try {
                assertFalse(speed.button.isEnabled)
                assertEquals("1×", speed.button.text)
                assertEquals(1f, engine.playbackParameters.speed)
            } finally {
                speed.release()
                engine.release()
            }
        }
    }

    private fun checkLiveControls(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val live = Title(8, "World News HD", "News", "live", 0.0, false)
            val actions = mutableListOf<ChannelAction>()
            fun header(item: Title, last: Boolean) =
                playerHeader(Design(activity), item, last, {}, { actions.add(it) }, {}, {}, {}, options = {})
            assertFalse(header(live, false).button("Last").isEnabled)
            assertEquals(3, header(live.copy(kind = "replay"), true).descendants.filterIsInstance<Button>().count())
            val root = header(live, true)
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(root.descendants.filterIsInstance<Button>().any { it.text in setOf("Info","Back") })
            assertEquals("Tune by channel number", root.button("123").contentDescription)
            for (name in listOf("Tracks", "Guide", "123", "Last")) {
                val control = root.button(name)
                assertTrue(control.width > 0 && control.lineCount == 1)
                assertTrue(control.performClick())
            }
            assertEquals(listOf(ChannelAction.LAST), actions)
            assertFalse(root.descendants.filterIsInstance<Button>().any { it.text.startsWith("CH ") })
            for(label in listOf(live.title,live.group)) assertTrue(root.descendants.filterIsInstance<TextView>().any { it.text==label })
            if (tv) root.button("Guide").requestFocus()
            capture(root, if (tv) "live-tv" else "live-phone")
        }
    }

    private fun checkLogo(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val item = Title(8, "World News HD", "News", "live", 0.0, false)
            val guide = Screen.Timeline(member, Page(listOf(item), null), GuidePosition())
            val editor = Screen.LogoEditor(guide, item, ChannelLogo(0, null, "https://icons.invalid/logo?token=private"))
            var picked = false
            fun show(state: Screen.LogoEditor): ViewGroup {
                val root = logoEditorView(Design(activity), state, model) { picked = true } as ViewGroup
                activity.setContentView(root)
                shadowOf(Looper.getMainLooper()).idle()
                return root
            }
            val start = show(editor)
            assertFalse(start.button("Save").isEnabled)
            assertFalse(start.descendants.filterIsInstance<TextView>().any { "private" in it.text })
            if (tv) assertTrue(start.button("Use provider logo").hasFocus())
            start.button("Choose image").performClick()
            assertTrue(picked)
            start.button("Image URL").performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertFalse(dialog.findViewById<ViewGroup>(android.R.id.content).descendants.filterIsInstance<EditText>().single().isSaveEnabled)
            dialog.dismiss()
            val image = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
            Canvas(image).apply {
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = activity.getColor(R.color.tile_cobalt) }
                drawCircle(48f,32f,32f,paint)
                paint.color = activity.getColor(R.color.text)
                paint.textSize = 26f
                paint.isFakeBoldText = true
                drawText("W",34f,42f,paint)
            }
            val preview = show(editor.copy(preview = image))
            assertTrue(preview.button("Save").isEnabled)
            if (tv) assertTrue(preview.button("Save").hasFocus())
            capture(preview, if (tv) "channel-logo-tv" else "channel-logo-phone")
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phoneAutoplay() = checkAutoplay("phone")

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvAutoplay() = checkAutoplay("tv")

    @Test @Config(qualifiers="w1024dp-h768dp-land")
    fun tabletAutoplay() = checkAutoplay("tablet")

    private fun checkAutoplay(layout: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            val loop = shadowOf(Looper.getMainLooper())
            val next = Episode(3, 5, "The Crossing", 2, 1)
            var starts = 0
            fun show(): EpisodeCountdown {
                val dialog = EpisodeCountdown(design, next, 10) { starts++ }
                dialog.show()
                loop.idle()
                return dialog
            }
            val dialog = show()
            val panel = dialog.window!!.decorView as ViewGroup
            if (design.tv) assertTrue(panel.button("Cancel").hasFocus())
            capture(panel, "autoplay-$layout")
            loop.idleFor(java.time.Duration.ofMillis(2100))
            assertTrue(panel.descendants.filterIsInstance<TextView>().any { it.text == "Next episode in 8 s" })
            panel.button("Cancel").performClick()
            loop.idleFor(java.time.Duration.ofSeconds(12))
            assertEquals(0, starts)
            val now = show()
            (now.window!!.decorView as ViewGroup).button("Play now").performClick()
            loop.idleFor(java.time.Duration.ofSeconds(12))
            assertEquals(1, starts)
            val back = show()
            back.onBackPressedDispatcher.onBackPressed()
            loop.idleFor(java.time.Duration.ofSeconds(12))
            assertFalse(back.isShowing)
            assertEquals(1, starts)

            val model = LibraryModel(activity.application)
            for (kind in listOf("vod", "episode", "live", "radio")) {
                val title = Title(12, "Shore", "", kind, 0.0, false, revision = 1, watched = true)
                val details = titleDetails(design, title, model, {})
                activity.setContentView(details)
                loop.idle()
                assertEquals(title.canResume, details.descendants.filterIsInstance<Button>().any { it.isLongClickable })
                assertEquals(title.canResume, design.category(title).endsWith("Watched"))
            }
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phonePlaybackDefaults() = checkDefaults(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvPlaybackDefaults() = checkDefaults(true)

    @Test @Config(qualifiers="w1024dp-h768dp-land")
    fun tabletPlaybackDefaults() = checkDefaults(false, "defaults-tablet")

    private fun checkDefaults(tv: Boolean, shot: String = if (tv) "defaults-tv" else "defaults-phone") {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val screens = Screens(activity, model) {}
            val home = Screen.Home(member.copy(canImport = false), Shelves(emptyList(), emptyList(), emptyList()),
                "https://server.invalid")
            val scope = libraryScope(home.origin, home.member)
            val root = screens.home(home, Design(activity)) as ViewGroup
            activity.setContentView(root)
            val main = shadowOf(Looper.getMainLooper())
            fun latest(): android.app.AlertDialog {
                main.idle()
                return ShadowAlertDialog.getLatestAlertDialog()
            }
            fun panel() = latest().window!!.decorView as ViewGroup
            fun choose(label: String) {
                val list = latest().listView
                val index = (0 until list.count).first { list.adapter.getItem(it) == label }
                list.performItemClick(list.adapter.getView(index, null, list), index, list.adapter.getItemId(index))
                main.idle()
            }
            fun open() {
                val page=screens.home(home.copy(settingsPage="Playback"),Design(activity)) as ViewGroup
                activity.setContentView(page)
                page.button("Playback defaults").performClick()
            }
            open()
            val audio = panel().button("Audio · Automatic")
            if (tv) assertTrue(audio.hasFocus())
            audio.performClick()
            choose("German")
            panel().button("Subtitles · Automatic").performClick()
            choose("English")
            if (tv) assertTrue(panel().button("Subtitles · English").hasFocus())
            panel().button("Subtitle size · Automatic").performClick()
            choose("150%")
            if (tv) assertTrue(panel().button("Subtitle size · 150%").hasFocus())
            panel().button("Subtitle style · Automatic").performClick()
            choose("Yellow on black")
            if (tv) assertTrue(panel().button("Subtitle style · Yellow on black").hasFocus())
            val appearance = SubtitleAppearance(SubtitleSize.LARGER, SubtitleStyle.YELLOW_ON_BLACK)
            panel().button("Rewind · 5 seconds").performClick()
            choose("10 seconds")
            if (tv) assertTrue(panel().button("Rewind · 10 seconds").hasFocus())
            panel().button("Fast forward · 15 seconds").performClick()
            choose("30 seconds")
            if (tv) assertTrue(panel().button("Fast forward · 30 seconds").hasFocus())
            panel().button("Autoplay next episode · 10 seconds").performClick()
            choose("Off")
            if (tv) assertTrue(panel().button("Autoplay next episode · Off").hasFocus())
            panel().button("Display matching · Seamless only").performClick()
            choose("Refresh rate and resolution")
            if (tv) assertTrue(panel().button("Display matching · Refresh rate and resolution").hasFocus())
            panel().button("Video decoder · Automatic").performClick()
            choose("Prefer hardware")
            if (tv) assertTrue(panel().button("Video decoder · Prefer hardware").hasFocus())
            panel().button("Audio passthrough · Automatic").performClick()
            choose("Off")
            if (tv) assertTrue(panel().button("Audio passthrough · Off").hasFocus())
            val expected = TrackDefaults("de", "en", appearance, rewindSeconds = 10, forwardSeconds = 30,
                autoplay = 0, output = OutputSettings(DisplayMatch.SOURCE, Decoder.HARDWARE, false))
            val preview = panel().descendants.filterIsInstance<androidx.media3.ui.SubtitleView>().single()
            assertTrue(preview.isShown)
            assertTrue(preview.contentDescription.contains(activity.getString(R.string.caption_sample)))
            val scroll = panel().descendants.filterIsInstance<android.widget.ScrollView>().single { it.isShown }
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            main.idle()
            capture(panel(), "$shot-output")
            scroll.scrollTo(0, 0)
            main.idle()
            capture(panel(), shot)
            panel().button("Save").performClick()
            main.idle()
            val stored = TrackPreferences(activity)
            assertEquals(expected, stored.read(scope))
            assertEquals(TrackDefaults(), stored.read("local"))
            assertEquals(TrackDefaults(), stored.read(libraryScope(home.origin, member.copy(name = "other"))))
            assertEquals(TrackDefaults(), stored.read(libraryScope("https://other.invalid", member)))
            open()
            panel().button("Rewind · 10 seconds").performClick()
            choose("60 seconds")
            panel().button("Fast forward · 30 seconds").performClick()
            latest().cancel()
            assertTrue(panel().button("Rewind · 60 seconds").isShown)
            assertTrue(panel().button("Fast forward · 30 seconds").isShown)
            panel().button("Subtitle size · 150%").performClick()
            choose("75%")
            panel().button("Subtitles · English").performClick()
            choose("Forced only")
            panel().button("Subtitles · Forced only").performClick()
            latest().cancel()
            assertTrue(panel().button("Subtitles · Forced only").isShown)
            latest().cancel()
            main.idle()
            assertEquals(expected, stored.read(scope))
            open()
            panel().button("Reset").performClick()
            assertTrue(panel().button("Audio · Automatic").isShown)
            assertTrue(panel().button("Subtitle size · Automatic").isShown)
            assertTrue(panel().button("Subtitle style · Automatic").isShown)
            assertTrue(panel().button("Rewind · 5 seconds").isShown)
            assertTrue(panel().button("Fast forward · 15 seconds").isShown)
            assertTrue(panel().button("Autoplay next episode · 10 seconds").isShown)
            assertEquals(expected, stored.read(scope))
            panel().button("Save").performClick()
            main.idle()
            assertEquals(TrackDefaults(), stored.read(scope))
        }
    }

    @Test @Config(qualifiers="w320dp-h540dp-port")
    fun narrowPlaybackDefaultsScrollWithLargeText() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val config = android.content.res.Configuration(activity.resources.configuration).apply { fontScale = 1.8f }
            val large = android.view.ContextThemeWrapper(activity, android.R.style.Theme_Material_Light).apply {
                applyOverrideConfiguration(config)
            }
            val draft = TrackDefaults("en", TrackDefaults.FORCED,
                SubtitleAppearance(SubtitleSize.LARGEST, SubtitleStyle.OUTLINE))
            var saved: TrackDefaults? = null
            var dialog: android.app.AlertDialog? = null
            trackDefaultsDialog(Design(large, "light"), draft, {
                dialog?.dismiss()
                it.show().also { shown -> dialog = shown }
            }) { saved = it }
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val root = ShadowAlertDialog.getLatestAlertDialog().window!!.decorView as ViewGroup
            val scroll = root.descendants.filterIsInstance<android.widget.ScrollView>().single { it.isShown }
            assertTrue(scroll.canScrollVertically(1))
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            main.idle()
            root.button("Fast forward · 15 seconds").performClick()
            main.idle()
            requireNotNull(dialog).cancel()
            main.idle()
            val returned = requireNotNull(dialog).window!!.decorView as ViewGroup
            capture(returned, "defaults-large")
            val save = returned.button("Save")
            assertTrue(save.getGlobalVisibleRect(android.graphics.Rect()))
            assertEquals(1, save.lineCount)
            save.performClick()
            assertEquals(draft, saved)
        }
    }

    @Test fun explicitTrackDefaultsRespectAutomaticAndCanBeOverridden() {
        val system = TrackSelectionParameters.DEFAULT.buildUpon().setPreferredAudioLanguage("it")
            .setPreferredTextLanguage("es").setPreferredTextRoleFlags(C.ROLE_FLAG_CAPTION)
            .setSelectUndeterminedTextLanguage(true).setSelectTextByDefault(true).build()
        assertEquals(system, TrackDefaults().applyTo(system))
        val forced = TrackDefaults("de", TrackDefaults.FORCED).applyTo(system)
        assertEquals(listOf("de"), forced.preferredAudioLanguages)
        assertTrue(forced.preferredTextLanguages.isEmpty())
        assertEquals(0, forced.preferredTextRoleFlags)
        assertFalse(forced.selectUndeterminedTextLanguage)
        assertFalse(forced.selectTextByDefault)
        assertEquals(C.SELECTION_FLAG_DEFAULT, forced.ignoredTextSelectionFlags)
        val preferred = TrackDefaults(subtitles = "fr").applyTo(system)
        assertEquals(listOf("it"), preferred.preferredAudioLanguages)
        assertEquals(listOf("fr"), preferred.preferredTextLanguages)
        val off = TrackDefaults(subtitles = TrackDefaults.OFF).applyTo(system)
        assertTrue(C.TRACK_TYPE_TEXT in off.disabledTrackTypes)
        val group = TrackGroup("caption", Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build())
        val choice = TrackOption("French", false, androidx.media3.common.TrackSelectionOverride(group, 0))
        val manual = choice.applyTo(off)
        assertFalse(C.TRACK_TYPE_TEXT in manual.disabledTrackTypes)
        assertTrue(group in manual.overrides)
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneChannelMove() = checkChannelMove(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvChannelMove() = checkChannelMove(true)

    private fun checkChannelMove(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val names = listOf("Daily News", "Documentaries", "World Sports", "Travel HD", "Studio 15", "Music")
            val items = names.mapIndexed { i, name -> Title(i + 1, name, "TV", "live", 0.0, false) }
            val guide = Screen.Timeline(member, Page(items, 32, 8), GuidePosition(after = 20))
            val move = Screen.ChannelMove(guide, items[1], focus = 1)
            fun show(state: Screen.ChannelMove): ViewGroup {
                val root = channelMoveView(Design(activity), state, model) as ViewGroup
                activity.setContentView(root)
                shadowOf(Looper.getMainLooper()).idle()
                return root
            }
            val start = show(move)
            assertFalse(start.button("Save order").isEnabled)
            start.assertNoPaging()
            if (tv) assertTrue(start.descendants.filterIsInstance<ListView>().single().hasFocus())
            val preview = show(move.copy(target = items[3], focus = 3))
            val save = preview.button("Save order")
            assertTrue(save.isEnabled)
            if (tv) assertTrue(save.hasFocus())
            assertTrue(preview.descendants.filterIsInstance<TextView>().any { it.text == "Place Documentaries after Travel HD" })
            capture(preview, if (tv) "channel-move-tv" else "channel-move-phone")
        }
    }

    @Test fun previousGuidePageSelectsThePriorSlotAfterReordering() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val items = listOf(55, 1, 2).mapIndexed { i, id ->
                Title(id, "Station $id", "", "live", 0.0, false, channelPosition = i + 1)
            }
            val position = GuidePosition(before = 2)
            val guide = Screen.Timeline(member, Page(items, null), position)
            GuideGrid(Design(controller.get()), guide, {}, { _, _ -> }, { _, _ -> })
            assertEquals(55, position.channel)
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneHiddenEntries() = checkHiddenEntries(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvHiddenEntries() = checkHiddenEntries(true)

    private fun checkHiddenEntries(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val guide = Screen.Timeline(member, Page(emptyList(), null), GuidePosition())
            val entries = listOf(HiddenEntry(6, 42, "718 · Evening News"), HiddenEntry(5, null, "Regional"),
                HiddenEntry(4, null, ""), HiddenEntry(3, 21, "Travel HD"), HiddenEntry(2, 15, "Studio 15"))
            val state = Screen.Hidden(guide, true, GuidePage(entries, true), focus = 1)
            fun show(page: Screen.Hidden): ViewGroup {
                val root = hiddenView(Design(activity), page, model) as ViewGroup
                activity.setContentView(root)
                shadowOf(Looper.getMainLooper()).idle()
                return root
            }
            val view = show(state)
            val list = view.descendants.filterIsInstance<ListView>().single()
            assertEquals(5, list.count)
            view.assertNoPaging()
            assertTrue(view.descendants.filterIsInstance<TextView>().any { it.text == "Ungrouped" })
            if (tv) assertTrue(list.hasFocus())
            capture(view, if (tv) "hidden-tv" else "hidden-phone")
            val empty = show(state.copy(page = GuidePage()))
            assertTrue(empty.descendants.none { it is ListView })
            if (tv) assertTrue(empty.button("Back").hasFocus())
        }
    }

    private fun checkChannelGroups(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val screens = Screens(activity, LibraryModel(activity.application)) {}
            val design = Design(activity)
            val item = Title(7, "World News", "News", "live", 0.0, false)
            val rows = listOf("Morning", "Weekend", "Local news", "Documentaries", "Travel").mapIndexed { i, name ->
                ChannelGroup(i + 1, name, 1, i == 1 || i == 2)
            }
            val guide = Screen.Timeline(member, Page(listOf(item), null), GuidePosition(custom = rows[1]))
            val state = Screen.ChannelGroups(guide, item, null, rows, focusId = 2)
            fun show(editor: Screen.ChannelGroups): ViewGroup {
                val root = screens.channelGroups(editor, design) as ViewGroup
                activity.setContentView(root)
                shadowOf(Looper.getMainLooper()).idle()
                return root
            }
            val root = show(state)
            val list = root.descendants.filterIsInstance<ListView>().single()
            assertEquals(2, root.descendants.filterIsInstance<TextView>().count { it.text == "Added" })
            if (tv) assertEquals(2L, list.selectedItemId)
            capture(root, if (tv) "membership-tv" else "membership-phone")
            root.button("New group").performClick()
            val form = ShadowAlertDialog.getLatestAlertDialog()
            val field = (form.window!!.decorView as ViewGroup).descendants.filterIsInstance<EditText>().single()
            val save = form.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            for (name in listOf("  ", "!!!", " Weekend ")) {
                field.setText(name)
                save.performClick()
                assertNotNull(field.error)
                assertTrue(form.isShowing)
            }
            screens.dismissDialog()
            val manager = show(state.copy(item = null, picker = Screen.GuideLookup(guide)))
            val groups = manager.descendants.filterIsInstance<ListView>().single()
            groups.performItemClick(groups.getChildAt(0), 0, 1)
            val actions = ShadowAlertDialog.getLatestAlertDialog().listView
            assertEquals("Show in guide", actions.adapter.getItem(0))
            actions.performItemClick(actions.getChildAt(2), 2, 0)
            shadowOf(Looper.getMainLooper()).idle()
            val prompt = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals("Remove", prompt.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text)
            prompt.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
            val empty = show(state.copy(rows = emptyList()))
            if (tv) assertTrue(empty.button("New group").hasFocus())
            val filtered = screens.timeline(guide.copy(page = Page(emptyList(), null)), design) as ViewGroup
            activity.setContentView(filtered)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(filtered.button("My · Weekend").isEnabled)
            if (tv) assertTrue(filtered.button("My · Weekend").hasFocus())
        }
    }

    private fun checkTimeline(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val screens = Screens(activity, model) {}
            val pos = GuidePosition()
            val titles = listOf("Headlines", "Across Europe", "The forecast", "Night edition", "Top stories", "World news")
            val groups = listOf("News", "Sport", "Travel", "Movies")
            val names = listOf("World News", "Arena", "Discovery", "Cinema")
            val items = List(12) { row ->
                val shows = List(6) { i ->
                    val start = pos.start + TICK * i
                    Programme(start, start + TICK, titles[(i + row) % titles.size], "A journey through the Alps by train.",
                        archiveDays = if (row % 2 == 0) 3 else 0)
                }
                Title(row + 1, names[row % 4], groups[row % 4], "live", 0.0, row == 0,
                    guide = if (row == 2) emptyList() else shows)
            }
            val state = Screen.Timeline(member, Page(items, 12), pos)
            val root = screens.timeline(state, Design(activity)) as ViewGroup
            activity.setContentView(root)
            fun idle() = shadowOf(Looper.getMainLooper()).idle()
            idle()
            val grid = root.descendants.filterIsInstance<GuideGrid>().single()
            fun key(code: Int) = grid.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            if (tv) assertTrue(grid.hasFocus())
            capture(root, if (tv) "timeline-tv" else "timeline-phone")
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            assertTrue(grid.contentDescription.contains("Replay · Headlines"))
            idle()
            capture(root, if (tv) "replay-grid-tv" else "replay-grid-phone")
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(grid.contentDescription.contains("Across Europe"))
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(grid.contentDescription.contains("The forecast"))
            val time = pos.time
            repeat(2) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            assertTrue(grid.contentDescription.contains("No guide information"))
            assertEquals(time, pos.time)
            repeat(9) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            assertEquals(11, pos.row)
            assertTrue(pos.first > 0)
            repeat(11) { key(KeyEvent.KEYCODE_DPAD_UP) }
            grid.performClick()
            idle()
            val details = ShadowAlertDialog.getLatestAlertDialog().window!!.decorView as ViewGroup
            assertTrue(details.descendants.filterIsInstance<TextView>().any { it.text == "The forecast" })
            assertTrue(details.button("Watch live").isEnabled)
            assertTrue(details.button("My groups").isEnabled)
            assertTrue(details.button("Edit channel").isEnabled)
            if (tv) assertTrue(details.button("Watch live").hasFocus())
            shadowOf(activity.application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
            capture(details, if (tv) "reminder-tv" else "reminder-phone")
            details.button("Remind me 5 min before").performClick()
            idle()
            val bell = root.descendants.filterIsInstance<Button>().single { it.contentDescription == "Programme reminders" }
            bell.performClick()
            idle()
            val menu = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(1, menu.listView.count)
            assertTrue(menu.listView.adapter.getItem(0).toString().contains("The forecast"))
            screens.dismissDialog()
            grid.performClick()
            idle()
            val again = ShadowAlertDialog.getLatestAlertDialog().window!!.decorView as ViewGroup
            again.button("Cancel reminder").performClick()
            assertTrue(Reminders.list(activity, "local").isEmpty())
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            assertTrue(grid.contentDescription.contains("Across Europe"))
            root.descendants.filterIsInstance<Button>().first { it.text.contains(" ") && it.text != "Favorites" }.performClick()
            assertEquals(15, ShadowAlertDialog.getLatestAlertDialog().listView.count)
            screens.dismissDialog()
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneWeeklySchedule()=weeklySchedule("phone")

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvWeeklySchedule()=weeklySchedule("tv")

    private fun weeklySchedule(device:String) {
        fun idle() = shadowOf(Looper.getMainLooper()).idle()
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val design=Design(controller.get(),options=org.json.JSONObject().put("clockFormat","AM/PM"))
            val rule=ClockSchedule("15 16 * * 1,2,3,4,5","Europe/Oslo")
            val editor=ScheduleEditor(design,"Library",24,rule)
            editor.edit()
            idle()
            val dialog=ShadowAlertDialog.getLatestAlertDialog()
            val body=dialog.window!!.decorView as ViewGroup
            fun pick(i:Int) {
                idle()
                val list=ShadowAlertDialog.getLatestAlertDialog().listView
                list.performItemClick(list.getChildAt(i),i,i.toLong())
                idle()
            }
            fun apply() {
                shadowOf(Looper.getMainLooper()).idle()
                ShadowAlertDialog.getLatestAlertDialog().getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
                idle()
            }
            assertNotNull(body.button("Hours · 4 PM"))
            body.button("Add rule").performClick()
            idle()
            body.button("Weekday · Any").performClick()
            pick(5)
            body.button("Minutes · 00").performClick()
            pick(3)
            val range=ShadowAlertDialog.getLatestAlertDialog()
            (range.window!!.decorView as ViewGroup).button("Step · Every value").performClick()
            pick(14)
            range.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            idle()
            assertNotNull(body.button("Minutes · Every 15"))
            capture(body,"schedule-times-$device")
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            idle()
            val saved=requireNotNull(editor.schedule)
            assertEquals(listOf(rule.cron,"*/15 18 * * 0,6"),saved.rules)
            assertEquals("Europe/Oslo",saved.zone)
            editor.edit()
            idle()
            val second=ShadowAlertDialog.getLatestAlertDialog()
            (second.window!!.decorView as ViewGroup).button("Remove rule 1").performClick()
            second.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
            idle()
            assertEquals(saved,editor.schedule)
            val interval=ScheduleEditor(design,"Guide",1,ClockSchedule(intervalMinutes=35))
            interval.edit()
            idle()
            apply()
            assertEquals(35,interval.schedule?.intervalMinutes)
            interval.edit()
            idle()
            val kept=ShadowAlertDialog.getLatestAlertDialog()
            (kept.window!!.decorView as ViewGroup).button("Build a calendar schedule").performClick()
            idle()
            apply()
            assertEquals("0 3 * * *",interval.schedule?.cron)

            val cron=ScheduleEditor(design,"Library",1,ClockSchedule("*/20 7-18 * * MON-FRI","UTC"))
            cron.edit()
            idle()
            val panel=ShadowAlertDialog.getLatestAlertDialog()
            val content=panel.window!!.decorView as ViewGroup
            content.button("Day of month · Any").performClick()
            pick(1)
            pick(30)
            content.button("Weekday · Weekdays").performClick()
            pick(0)
            content.button("Month · Any").performClick()
            pick(1)
            pick(1)
            val positive=panel.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            assertFalse(positive.isEnabled)
            content.button("Day of month · 31").performClick()
            pick(0)
            assertTrue(positive.isEnabled)
            content.button("Minutes · Every 20").performClick()
            pick(2)
            val list=ShadowAlertDialog.getLatestAlertDialog().listView
            for(i in listOf(0,20,40,5,35))list.performItemClick(list.getChildAt(i),i,i.toLong())
            apply()
            assertEquals("Cron · 5,35 7-18 * 2 *",content.descendants.filterIsInstance<Button>().first { it.text.startsWith("Cron ·") }.text)
            capture(content,"cron-$device")
            positive.performClick()
            idle()
            assertEquals("5,35 7-18 * 2 *",cron.schedule?.cron)
        }
    }

    private fun checkPlaylists(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            var pending: PlaylistTarget? = null
            val screens = Screens(activity, model) { pending = it }
            val rows = listOf(Playlist(7, "World News", true, 2, "private-handle", 138, true),
                Playlist(9, "Local sports", false, 1, "other", 12))
            val managed = listOf("jellyfin", "emby", "plex", "smb", "webdav", "debrid", "xtream", "m3u", "stalker")
                .mapIndexed { i, kind -> Playlist(20+i, kind, true, 1, "service-$i", 12, connection = i+1, connectionKind = kind) }
            val mixed = Screen.Playlists(member, "https://server.invalid", listOf(rows.first()) + managed + rows.last(), 9)
            val connected = screens.playlists(mixed, Design(activity)) as ViewGroup
            val adapter = connected.descendants.filterIsInstance<ListView>().single().adapter
            assertEquals(listOf(7, 26, 27, 28, 9), List(adapter.count) { (adapter.getItem(it) as Playlist).id })
            assertEquals(listOf(9,20,21,22,23,24,25,28,27,26,7), mixed.orderedIds(mixed.visibleRows.reversed()))
            assertFalse(connected.descendants.filterIsInstance<TextView>().any { it.text in setOf("Add M3U URL","Xtream","Stalker Portal") })
            val screen = Screen.Playlists(member, null, rows, 9)
            val root = screens.playlists(screen, Design(activity)) as ViewGroup
            activity.setContentView(root)
            fun idle() = shadowOf(Looper.getMainLooper()).idle()
            idle()
            val list = root.descendants.filterIsInstance<ListView>().single()
            assertEquals(2, list.count)
            assertFalse(root.descendants.filterIsInstance<TextView>().any { "private-handle" in it.text })
            capture(root, if (tv) "playlists-tv" else "playlists-phone")
            root.button("Add M3U URL").performClick()
            idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val form = dialog.window!!.decorView as ViewGroup
            val inputs = form.descendants.filterIsInstance<EditText>().toList()
            assertEquals(2, inputs.size)
            assertFalse(inputs.last().isSaveEnabled)
            inputs.first().setText("Test")
            inputs.last().setText("http://insecure.invalid")
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            idle()
            val warning = ShadowAlertDialog.getLatestAlertDialog()
            assertNotSame(dialog,warning)
            assertEquals("Use HTTP",warning.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
            warning.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
            idle()
            assertEquals("http://insecure.invalid",inputs.last().text.toString())
            assertTrue(dialog.isShowing)
            screens.dismissDialog()
            root.button("Add file").performClick()
            idle()
            val file = ShadowAlertDialog.getLatestAlertDialog()
            (file.window!!.decorView as ViewGroup).descendants.filterIsInstance<EditText>().single().setText("Sports")
            file.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            assertEquals(PlaylistTarget("Sports"), pending)
            list.performItemClick(list.getChildAt(0), 0, 7)
            idle()
            val menu = ShadowAlertDialog.getLatestAlertDialog().listView
            val index = (0 until menu.count).first { menu.adapter.getItem(it) == "Import TV guide" }
            menu.performItemClick(menu.getChildAt(index), index, 0)
            idle()
            val guide = ShadowAlertDialog.getLatestAlertDialog()
            val panel = guide.window!!.decorView as ViewGroup
            val link = panel.descendants.filterIsInstance<EditText>().single()
            assertFalse(link.isSaveEnabled)
            link.setText("ftp://invalid.example")
            guide.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            assertNotNull(link.error)
            panel.button("Choose file").performClick()
            assertEquals(PlaylistTarget(rows.first().name, rows.first(), guide = true), pending)
            list.performItemClick(list.getChildAt(0), 0, 7)
            idle()
            val actions = ShadowAlertDialog.getLatestAlertDialog().listView
            assertEquals("Refresh", actions.adapter.getItem(0))
            assertTrue((0 until actions.count).any { actions.adapter.getItem(it) == "Move playlist" })
            val auto = (0 until actions.count).single { actions.adapter.getItem(it) == "Automatic playlist refresh" }
            actions.performItemClick(actions.getChildAt(auto), auto, 0)
            idle()
            val schedule = ShadowAlertDialog.getLatestAlertDialog()
            val body = schedule.window!!.decorView as ViewGroup
            body.button("Automatic refresh · Off").performClick()
            idle()
            body.button("Minutes · 00").performClick()
            idle()
            val menuType=ShadowAlertDialog.getLatestAlertDialog().listView
            menuType.performItemClick(menuType.getChildAt(1),1,1L)
            idle()
            val minutes=ShadowAlertDialog.getLatestAlertDialog().listView
            minutes.performItemClick(minutes.getChildAt(5),5,5L)
            idle()
            assertNotNull(body.button("Minutes · 05"))
            assertTrue(body.descendants.filterIsInstance<TextView>().any { it.text.startsWith("Next run") })
            capture(body, if (tv) "schedule-tv" else "schedule-phone")
            screens.dismissDialog()
            list.performItemClick(list.getChildAt(0), 0, 7)
            idle()
            val freshMenu = ShadowAlertDialog.getLatestAlertDialog().listView
            freshMenu.performItemClick(freshMenu.getChildAt(freshMenu.count - 1), freshMenu.count - 1, 0)
            idle()
            val confirmation = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals("Remove", confirmation.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text)
            confirmation.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
            idle()
            assertEquals(2, list.count)
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phoneMovePlaylistByTappingAnEarlierPosition() = checkOrder(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvMovePlaylistWithRemoteAndSave() = checkOrder(true)

    private fun checkOrder(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val names = listOf("World News", "Live sports", "Documentaries", "Cinema", "Imported files")
            val original = List(25) { Playlist(it + 1, names[it % 5], it != 2, 1, "private-$it", it * 4) }
            val draft = OrderDraft(original, 0, false)
            var saved: List<Playlist>? = null
            var cancelled = false
            val root = playlistOrderView(Design(activity), draft,
                { saved = draft.rows.toList() }, { cancelled = true }) as ViewGroup
            activity.setContentView(root)
            val looper = shadowOf(Looper.getMainLooper())
            looper.idle()
            val list = root.descendants.filterIsInstance<ListView>().single()
            val save = root.button("Save order")
            assertFalse(save.isEnabled)
            fun select(index: Int) {
                val child = list.getChildAt(index - list.firstVisiblePosition)
                if (tv) list.performItemClick(child, index, list.adapter.getItemId(index))
                else {
                    val time = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val tap = MotionEvent.obtain(time, time + 20L * action, action, list.width / 2f,
                            child.top + child.height / 2f, 0)
                        list.dispatchTouchEvent(tap)
                        tap.recycle()
                    }
                }
                looper.idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            if (tv) {
                assertTrue(list.hasFocus())
                select(0)
                fun down() {
                    list.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
                    looper.idle()
                }
                down()
                assertEquals(1, draft.position)
                assertFalse(save.isEnabled)
                capture(root, "order-tv")
                repeat(30) { down() }
                assertEquals(24, list.selectedItemPosition)
                assertEquals(1, draft.rows.last().id)
                select(24)
                assertTrue(save.hasFocus())
            } else {
                select(3)
                assertTrue(draft.moving)
                assertEquals(0, list.firstVisiblePosition)
                capture(root, "order-phone")
                select(1)
                assertEquals(listOf(1, 4, 2, 3), draft.rows.take(4).map { it.id })
                select(1)
                list.setSelectionFromTop(15, 0)
                looper.idle()
                select(17)
                assertEquals(4, draft.rows[17].id)
                assertTrue(list.firstVisiblePosition > 0)
            }
            assertFalse(draft.moving)
            assertTrue(save.isEnabled)
            assertNull(saved)
            save.performClick()
            assertEquals(draft.rows, saved)
            assertFalse(cancelled)
            assertEquals(1, original.first().id)
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun phonePlaylistsMaskLinksAndConfirmRemoval() = checkPlaylists(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvPlaylistsMaskLinksAndConfirmRemoval() = checkPlaylists(true)

    private fun checkPairing(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val model = LibraryModel(activity.application)
            val state = Screen.Pairing(Screen.Devices(member, emptyList()), "https://server.invalid",
                "ABC012345678", SystemClock.elapsedRealtime() + 120000)
            val root = pairingView(Design(activity), state, model) as ViewGroup
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            capture(root, if (tv) "pair-tv" else "pair-phone")
            val image = root.descendants.filterIsInstance<ImageView>().single()
            assertTrue(image.width > 0 && image.height > 0)
            assertFalse(image.isSaveEnabled)
            val manual = root.descendants.filterIsInstance<TextView>().single { it.text == state.code }
            assertFalse(manual.isSaveEnabled)
            assertFalse(state.toString().contains(state.code))
            val bitmap = (image.drawable as BitmapDrawable).bitmap
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            assertEquals("https://server.invalid/#pair=ABC012345678",
                QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text)
            assertTrue(root.button("Cancel code").isEnabled)
            assertTrue(root.button("New code").isEnabled)
            activity.setContentView(LinearLayout(activity))
            assertNull(image.drawable)
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phonePairingRendersPrivateCode() = checkPairing(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvPairingRendersPrivateCode() = checkPairing(true)

    private fun checkDevices(tv: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val screens = Screens(activity, LibraryModel(activity.application)) {}
            val rows = List(25) { index ->
                Device(index + 1, "Nuvora Android", index == 0, "2026-12-16T12:15:00.000Z",
                    if (index == 1) 1 else 0, if (index == 1) 9 else null,
                    if (index == 0) "Living room TV" else if (index == 1) "Kitchen" else null,
                    if (index == 0) "a".repeat(64) else null)
            }
            val state = Screen.Devices(member, rows)
            val root = screens.devices(state, Design(activity)) as ViewGroup
            activity.setContentView(root)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            capture(root, if (tv) "devices-tv" else "devices-phone")
            assertTrue(root.button("Sign out other devices").isShown)
            assertNull(state.copy(rows = rows.take(1)).review)
            assertNull(state.copy(rows = rows.map { it.copy(signOutReview = null) }).review)
            val list = root.descendants.filterIsInstance<ListView>().single()
            assertTrue(list.childCount in 2 until rows.size)
            if (tv) {
                assertTrue(list.hasFocus())
                list.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
                assertEquals(1, list.selectedItemPosition)
            }
            val positive = android.content.DialogInterface.BUTTON_POSITIVE
            val neutral = android.content.DialogInterface.BUTTON_NEUTRAL
            list.performItemClick(list.getChildAt(0), 0, 1)
            val self = ShadowAlertDialog.getLatestAlertDialog()
            assertFalse(self.getButton(neutral).isShown)
            assertFalse(self.getButton(positive).isShown)
            assertTrue(root.descendants.filterIsInstance<TextView>().any {
                it.text == "Device #1 · This device · Living room TV"
            })
            (self.window!!.decorView as ViewGroup).button("Rename device").performClick()
            main.idle()
            val editor = ShadowAlertDialog.getLatestAlertDialog()
            val content = editor.window!!.decorView as ViewGroup
            val field = content.descendants.filterIsInstance<EditText>().single()
            assertEquals("Living room TV", field.text.toString())
            assertFalse(field.isSaveEnabled)
            field.setText("!Invalid")
            editor.getButton(positive).performClick()
            assertTrue(editor.isShowing)
            assertNotNull(field.error)
            field.text.clear()
            editor.getButton(positive).performClick()
            main.idle()
            // This isolated view has no active server session to save the name.
            assertTrue(editor.isShowing)
            assertTrue(field.isEnabled)
            assertEquals(activity.getString(R.string.form_failed), field.error.toString())
            screens.dismissDialog()
            for ((action, label) in listOf(positive to "Stop playback", neutral to "Sign out")) {
                list.performItemClick(list.getChildAt(1), 1, 2)
                ShadowAlertDialog.getLatestAlertDialog().getButton(action).performClick()
                main.idle()
                val confirm = ShadowAlertDialog.getLatestAlertDialog()
                assertTrue(confirm.isShowing)
                assertEquals(label, confirm.getButton(positive).text.toString())
                screens.dismissDialog()
                assertFalse(confirm.isShowing)
            }
            if (tv) {
                val refreshed = screens.devices(state.copy(focusId = rows[10].id), Design(activity)) as ViewGroup
                activity.setContentView(refreshed)
                main.idle()
                assertEquals(10, refreshed.descendants.filterIsInstance<ListView>().single().selectedItemPosition)
            }
            val review = screens.devices(state.copy(reviewing = true), Design(activity)) as ViewGroup
            activity.setContentView(review)
            main.idle()
            capture(review, if (tv) "sign-out-tv" else "sign-out-phone")
            val others = review.descendants.filterIsInstance<ListView>().single()
            assertTrue(review.descendants.filterIsInstance<TextView>().any { it.text == "Sign out 24 other devices?" })
            assertEquals(24, others.count)
            assertEquals(rows[1], others.getItemAtPosition(0))
            assertNull(others.onItemClickListener)
            assertTrue(review.descendants.filterIsInstance<TextView>().any { it.text.contains("Kitchen") })
            assertFalse(review.descendants.filterIsInstance<TextView>().any { it.text.contains("Living room TV") })
            assertTrue(review.button("Sign out").isShown)
            if (tv) assertTrue(review.button("Cancel").hasFocus())
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phoneDeviceActionsRequireConfirmation() = checkDevices(false)

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvDeviceListSupportsDpadAndConfirmation() = checkDevices(true)

    @Test fun unavailableScreenOffersRetryAndExplicitSignOutOnly() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val root = Screens(activity, LibraryModel(activity.application)) {}.problem(R.string.unavailable)
            assertEquals(listOf("Reload", "Sign out"),
                root.descendants.filterIsInstance<Button>().map { it.text.toString() }.toList())
        }
    }
    @Test @Config(qualifiers="w375dp-h780dp-port") fun quickPhone() = checkQuick("phone")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun quickTablet() = checkQuick("tablet")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun quickTv() = checkQuick("tv")

    private fun checkQuick(layout: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            val manager = shadowOf(activity.packageManager)
            manager.setSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE, false)
            assertFalse(design.supportsLivePip())
            manager.setSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
            assertEquals(!design.tv, design.supportsLivePip())
            val main = shadowOf(Looper.getMainLooper())
            val stations = listOf("Community TV", "Public affairs", "Classical music", "Weather", "Sports")
                .mapIndexed { i, name -> Title(i+1, name, "News", "live", 0.0, false) }
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main)
            var selected = 0
            val list = QuickChannels(design, scope, R.string.multiview, 1, null,
                { if (it == 0) Page(stations.take(4), 4) else Page(stations.drop(4), null, 0) },
                { selected = it.id; true })
            list.show()
            main.idle()
            val root = list.window!!.decorView as ViewGroup
            capture(root, "multiview-$layout")
            if (design.tv) assertTrue((root.findFocus() as Button).text.startsWith("Public affairs"))
            root.assertNoPaging()
            root.scrollToEnd()
            main.idle()
            root.button("Sports").performClick()
            main.idle()
            assertFalse(list.isShowing)
            assertEquals(5, selected)
        }
    }

    @Test fun liveBuffersResetAndRemainScopedAcrossReopen() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val context = controller.get()
            val prefs = TrackPreferences(context)
            prefs.save("local", TrackDefaults(buffer = LiveBuffer.QUICK))
            prefs.save("account", TrackDefaults(buffer = LiveBuffer.STEADY))
            assertEquals(LiveBuffer.QUICK, TrackPreferences(context).read("local").buffer)
            assertNotNull(LiveBuffer.QUICK.loadControl())
            assertNotNull(LiveBuffer.STEADY.loadControl())
            prefs.save("local", TrackDefaults())
            assertEquals(LiveBuffer.AUTO, prefs.read("local").buffer)
            assertEquals(LiveBuffer.STEADY, prefs.read("account").buffer)
        }
    }

}
