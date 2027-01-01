package dev.nuvora.player

import android.os.Looper
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.last
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.robolectric.Robolectric
import javax.crypto.KeyGenerator
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ServerContractTest {
    @Test fun directMovieUsesDeviceCatalogWithRemoteGrantAndProfileProgress(){
        val origin=System.getenv("NUVORA_FIXTURE_ORIGIN").orEmpty()
        assumeTrue(origin.isNotEmpty())
        withFixtureCertificate {
            val context=RuntimeEnvironment.getApplication()
            val key=KeyGenerator.getInstance("AES").apply {init(256)}.generateKey()
            val cache=DirectCatalog(context,{key},DebridTransport())
            fun client(name:String)=Connect(Session(origin,System.getenv().getValue(name))).also {it.me()}
            val api=client("NUVORA_DIRECT_A")
            val other=client("NUVORA_DIRECT_B")
            try {
                val row=api.services().single()
                assertFalse(row.has("url"))
                val device=kotlinx.coroutines.runBlocking {cache.open(api,api.me(),row)}
                assertTrue(api.library(Filter()).items.isEmpty())
                val title=device.library(Filter("vod")).items.single()
                assertEquals("Named movie",title.title)
                val list=device.local.playlists().single()
                device.layout.change(list,list.revision,"vod",null to false,null)
                assertTrue(device.library(Filter("vod")).items.isEmpty())
                val hidden=other.directService(row.getInt("id")).getJSONObject("layout").getJSONObject("selected")
                assertEquals(0,hidden.getJSONArray("vod").length())
                val current=device.local.playlists().single()
                device.layout.change(current,current.revision,"vod",null to true,null)
                assertEquals(1,device.library(Filter("vod")).items.size)
                val play=device.stream(title.id)
                assertEquals("https://media.invalid/demo.mp4",play.url)
                val slot=requireNotNull(play.playbackId)
                api.renewPlayback(slot)
                device.favorite(title.id,true)
                fixture("offline-activity")
                device.save(title.id,play.position.copy(seconds=14.0))
                assertEquals(0.0,other.directActivity(device.service,org.json.JSONObject(),false)
                    .getJSONArray("items").getJSONObject(0).getDouble("seconds"),0.01)
                api.releasePlayback(slot)
                val reopened=kotlinx.coroutines.runBlocking {cache.open(api,api.me(),row)}
                assertEquals(14.0,reopened.library(Filter("vod")).items.single().seconds,0.01)
                val snapshot=other.directActivity(device.service,org.json.JSONObject(),false).getJSONArray("items").getJSONObject(0)
                assertTrue(snapshot.getBoolean("favorite"))
                assertEquals(14.0,snapshot.getDouble("seconds"),0.01)
                val channel = reopened.library(Filter("live")).items.single()
                val shift = reopened.capture(channel.id)
                assertTrue(shift.recordable)
                assertEquals("$origin/live/news.m3u8",shift.url)
                api.releasePlayback(requireNotNull(shift.playbackId))

                val store = Recordings(context)
                val now = epochSeconds()
                val plan = Recording(requireNotNull(api.recordingScope),channel.id,channel.title,now,now+90,
                    direct = reopened.recordingSource(channel.id))
                assertFalse(plan.encode().contains("https:"))
                val job = store.schedule(plan)
                val worker = RecordingWorker(context, {other}, key = {key})
                kotlinx.coroutines.runBlocking { worker.run(job.id) }
                val recording = requireNotNull(store.get(job.id))
                assertEquals(RecordingStatus.COMPLETE,recording.status)
                val file = File(store.folder(recording),"index.m3u8")
                assertTrue(file.isFile)
                val playback = recording.openStream(context,api,file.toURI().toString()){key}
                assertTrue(playback.url.startsWith("file:"))
                api.releasePlayback(requireNotNull(playback.playbackId))
                val next = store.schedule(plan)
                api.service(row.getInt("id"),"enabled",org.json.JSONObject().put("enabled",false))
                kotlinx.coroutines.runBlocking { worker.run(next.id) }
                assertEquals(RecordingStatus.DENIED,store.get(next.id)?.status)
                try{device.stream(title.id);fail("Disabled Direct source played")}catch(e:ServerError){assertEquals(404,e.status)}
            }finally{cache.close()}
        }
    }

    @Test fun twoInstallationsQueueOfflineEditsAndResumeAfterProcessDeath() {
        val origin=System.getenv("NUVORA_FIXTURE_ORIGIN").orEmpty()
        assumeTrue(origin.isNotEmpty())
        withFixtureCertificate {
            val app=RuntimeEnvironment.getApplication()
            fun client()=Connect.login(origin,"syncuser",System.getenv().getValue("NUVORA_SYNC_PASSWORD")).also { it.me() }
            val a=client()
            val b=client()
            checkManagedConnections(a,b)
            val key=KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val scope=requireNotNull(a.recordingScope)
            fun database(id:String)=UnifiedStore(app,id){key}
            val second=database("two.db")
            val right=second.library(scope)
            database("one.db").use {
                val left=it.library(scope)
                left.journal.exchange(a,left)
                right.journal.edit("audio","en")
                // A pre-upgrade outbox keeps UUID-based deduplication until drained.
                right.journal.exchange(b,right)
                assertEquals(1,requireNotNull(right.journal.row("_writer")).getInt("sequence"))
                left.journal.edit("audio","en")
                left.journal.edit("autoplay",5)
                left.journal.edit("hero",false)
                left.journal.edit("shelves",org.json.JSONArray().put(org.json.JSONObject()
                    .put("id","movies").put("source","movies").put("title","Films")))
                right.journal.edit("hero",true)
                right.journal.edit("audio","fr")
                right.journal.edit("forward",30)
                left.discover.set(Card(VideoKind.MOVIE,"tt1234567","Test"),WATCHLIST,true)
                // Lose a successful response and edit the same setting before reopening.
                val pending=requireNotNull(left.journal.prepare(1))
                assertEquals(1,pending.getInt("sequence"))
                a.sync("push",pending)
                left.journal.edit("audio","en")
            }
            right.journal.exchange(b,right)
            database("one.db").use {
                val left=it.library(scope)
                assertEquals(5,left.journal.count())
                assertEquals(1,requireNotNull(left.journal.prepare(1)).getInt("sequence"))
                left.journal.exchange(a,left)
                assertEquals(3,requireNotNull(left.journal.row("_writer")).getInt("sequence"))
                right.journal.exchange(b,right)
                assertEquals("en",right.journal.get("audio"))
                assertEquals(30,left.journal.get("forward"))
                assertEquals(5,right.journal.get("autoplay"))
                assertEquals(false,right.journal.get("hero"))
                assertEquals("Films",(right.journal.get("shelves") as org.json.JSONArray).getJSONObject(0).getString("title"))
                assertEquals("Test",right.discover.picks(WATCHLIST,0).single().title)
                assertEquals(0,left.journal.count())
                assertTrue(right.journal.state().optInt("settingsVersion")>=3)
                val preferences=SourcePreferences(app,"before-upgrade")
                preferences.metadata="cinemeta"
                preferences.save(listOf(WatchTab(Origin.ADDON,"server-9"),WatchTab(Origin.SERVER)))
                preferences.change("sourceMode","Best match")
                preferences.change("sourceWait",1)
                preferences.change("sourceMaxGB",4.75)
                preferences.device=true
                preferences.change("sourceWait",0)
                preferences.seed(left.journal)
                preferences.seedRules(left.journal)
                left.journal.edit("clockFormat","AM/PM")
                left.journal.edit("skipPreview","OFF")
                left.journal.exchange(a,left)
                right.journal.exchange(b,right)
                val customization=Customization(app)
                customization.sync("clock-receiver",right.journal,setOf("clockFormat"))
                assertEquals("AM/PM",customization.effective("clock-receiver").getString("clockFormat"))
                assertFalse(customization.effective("other-profile").has("clockFormat"))
                assertEquals("cinemeta",right.journal.get("metadataProvider"))
                val receiver=SourcePreferences(app,"after-upgrade")
                receiver.sync(right.journal.state().getJSONObject("locks"),null,right.journal::get)
                assertEquals(SourceRules(mode="Best match", waitSeconds=1, maxGB=4.75), receiver.rules())
                assertEquals(0, preferences.rules().waitSeconds)
                assertEquals("ADDON:server-9",(right.journal.get("sourceOrder") as org.json.JSONArray).getString(0))
                assertEquals(SkipMode.OFF,TrackDefaults().overlay(right.journal::get).skips[Segment.PREVIEW])
                left.journal.edit("unsupported","invalid")
                left.journal.edit("rewind",15)
                assertTrue("rejected" in left.journal.exchange(a,left))
                right.journal.exchange(b,right)
                assertEquals(15,right.journal.get("rewind"))
                val list=left.discover.name("Series",first=Card(VideoKind.SHOW,"tt1234567","Fixture"))
                left.journal.exchange(a,left)
                left.discover.name("Weekend",list)
                left.journal.exchange(a,left)
                right.journal.exchange(b,right)
                assertEquals("Weekend",right.discover.collections().single().name)
                assertEquals("Fixture",right.discover.picks(list,0).single().title)
                left.discover.deleteList(list)
                left.journal.exchange(a,left)
                right.journal.exchange(b,right)
                assertTrue(right.discover.picks(list,0).isEmpty())
                val pass="provider vault fixture"
                val payload=org.json.JSONObject().put("version",1).put("address","https://example.invalid/fixture")
                val sealed=PortableArchive.derive(pass,purpose=PortableArchive.VAULT).encrypt(payload)
                left.journal.edit("vault",sealed)
                left.journal.exchange(a,left)
                right.journal.exchange(b,right)
                val fetched=right.journal.get("vault") as String
                assertFalse(fetched.contains("example.invalid"))
                assertEquals(payload.toString(),PortableArchive.derive(pass,fetched,PortableArchive.VAULT).decrypt(fetched).toString())
                right.journal.edit("vault",null)
                right.journal.exchange(b,right)
                left.journal.exchange(a,left)
                assertNull(left.journal.get("vault"))
                val film=Film("tt1234567","Fixture",true)
                fun item(number:Int)=ContinueItem(CatalogPlay(film,Installment("tt1234567:1:$number",1,number,
                    "Episode $number","","","",null)),20,0,100)
                left.progress(item(1))
                left.progress(item(2))
                left.journal.exchange(a,left)
                right.journal.exchange(b,right)
                assertEquals(2,right.episodeProgress(film).size)
                assertEquals(2,right.continuing().single().play.episode?.number)
                right.progress(item(2).copy(seconds=0),true)
                left.progress(item(2).copy(seconds=40))
                right.journal.exchange(b,right)
                left.journal.exchange(a,left)
                assertEquals(1,left.continuing().single().play.episode?.number)
                assertTrue(left.position(item(2).play)!!.watched)
                left.mark(listOf(item(1).play,item(2).play),true)
                left.journal.exchange(a,left)
                right.journal.exchange(b,right)
                assertTrue(right.continuing().isEmpty())
                assertEquals(1f,right.episodeProgress(film)["tt1234567:1:1"])
                assertEquals(1f,left.episodeProgress(film)["tt1234567:1:2"])
                val movie=Film("tt7654321","Fixture movie",false)
                val point=ContinueItem(CatalogPlay(movie,null),25,duration=100)
                left.progress(point)
                left.journal.exchange(a,left)
                right.journal.exchange(b,right)
                assertEquals(.25f,right.movieProgress(listOf(movie.id))[movie.id])
                assertTrue(right.journal.state().getInt("syncVersion") >= 5)
                right.dismiss(ResumeKey.of(point))
                right.journal.exchange(b,right)
                left.journal.exchange(a,left)
                assertTrue(left.activityRows(emptyList()).visible.isEmpty())
                database("before-upgrade.db").use { db ->
                    val third=db.library(scope)
                    val local=ResumeKey.of(Title(22,"Test","","vod",15.0,false,revision=2))
                    third.dismiss(local)
                    third.dismiss(ResumeKey.of(point.copy(seconds=3)))
                    assertEquals(0,third.journal.count())
                    third.journal.exchange(a,third)
                    right.journal.exchange(b,right)
                    assertTrue(right.dismissed(local))
                    assertTrue(third.dismissed(ResumeKey.of(point)))
                }
                assertEquals(25.0,left.position(point.play)!!.seconds,0.0)
                left.progress(point.copy(seconds=30))
                left.journal.exchange(a,left)
                right.journal.exchange(b,right)
                assertEquals(30L,right.activityRows(emptyList()).visible.single().seconds)
                assertFalse(right.dismissed(ResumeKey.of(point)))
                right.progress(point.copy(seconds=0),watched=true)
                right.journal.exchange(b,right)
                left.journal.exchange(a,left)
                assertTrue(left.continuing().isEmpty())
                assertEquals(1f,left.movieProgress(listOf(movie.id))[movie.id])
                val release=playlistVersion(1,"Test","Movies","vod","",null,null)
                left.save(release)
                left.correct(release,"tt7654321")
                left.journal.exchange(a,left)
                right.journal.exchange(b,right)
                right.save(release)
                assertEquals("tt7654321",right.saved(release).match)
            }
            second.close()
        }
    }

    private fun checkManagedPicker(model: LibraryModel, home: Screen.Home, origin: String) {
        fixture("picker")
        kotlinx.coroutines.runBlocking {
            val cinema = model.cinema(home)
            suspend fun check(film: Film, episode: Installment?, expected: List<String>) {
                val states = java.util.concurrent.ConcurrentHashMap<WatchStep, String>()
                val result = cinema.watch(film, episode, status = { step, state -> states[step] = state })
                assertFalse(result.partial)
                assertTrue(states.isNotEmpty() && states.values.all { it == "Done" })
                assertEquals(expected, result.choices.map { it.label })
                assertTrue(result.choices.all { it.playable && it.tab.name == "Picker fixture" })
            }
            val film = Film("tt1396484", "It", false, 2017)
            check(film, null, listOf("It (2017)"))
            check(film.copy(year = 1990), null, emptyList())
            val series = Film("tt1234567", "Bay", true, 2024)
            val episode = Installment("tt1234567:1:2", 1, 2, "West", "", "", "", null)
            repeat(2) { check(series, episode, listOf("Bay (2024) S01E02")) }
        }
        assertEquals("match,match,match,match,match,match",
            URL("$origin/fixture/picker-finish").readText())
    }

    private fun checkAssignedStreamTabs(model: LibraryModel, home: Screen.Home, api: Connect) {
        api.me()
        for (name in listOf("captions", "episodes")) {
            val endpoint = org.json.JSONObject().put("url", "https://$name.example/manifest.json")
            api.service(null, "save", org.json.JSONObject().put("kind", "addon").put("label", name)
                .put("hours", 0).put("endpoint", endpoint))
        }
        val assignments = api.services().filter { it.optString("kind") == "addon" }
        assertEquals(2, assignments.size)
        try {
            kotlinx.coroutines.runBlocking {
                val cinema = model.cinema(home)
                val episode = Installment("tt1234567:1:2", 1, 2, "West", "", "", "", null)
                suspend fun checkPicker(id: String, ep: Installment?, expected: List<String>) {
                    val tabs = java.util.concurrent.ConcurrentHashMap.newKeySet<WatchTab>()
                    val steps = java.util.concurrent.ConcurrentHashMap<String, String>()
                    val result = cinema.watch(Film(id, "West", ep != null), ep, status = { step, status ->
                        steps[step.label] = status
                        step.tab?.takeIf { it.origin == Origin.ADDON }?.let(tabs::add)
                    })
                    assertFalse("$id $steps", result.partial)
                    assertEquals(expected, tabs.map { it.name })
                    assertEquals(expected, result.choices.map { it.tab.name })
                }
                checkPicker("tt1234567", episode, listOf("episodes"))
                checkPicker("tt1234567", null, emptyList())
                checkPicker("custom", episode.copy(id = "custom:1:2"), emptyList())
                val row = assignments.single { it.getString("label") == "episodes" }
                api.hideAddon(row.getInt("id") to row.getInt("revision"), setOf("series"))
                checkPicker("tt1234567", episode, emptyList())
                assertEquals("eng", model.addonDirectory().captions("series", episode.id, null).last().single().lang)
            }
        } finally {
            for (row in assignments) api.service(row.getInt("id"), "remove", row)
        }
    }

    private fun checkManagedConnections(first: Connect, other: Connect) {
        val code = first.linkPlex(null)
        assertEquals("C7VF",code.getString("code"))
        val hosts = first.linkPlex(code.getString("ticket")).getJSONArray("servers")
        val input = org.json.JSONObject().put("kind","plex").put("label","Films").put("hours",0)
            .put("plexSelection", hosts.getJSONObject(0).getString("selection"))
        first.service(null,"save",input)
        for (kind in listOf("jellyfin","omdb","torbox")) {
            val provider = managedProviders.single { it.kind == kind }
            val endpoint = provider.setups.first().endpoint(mapOf("key" to "fixture-key","username" to "demo",
                "password" to "fixture-password","url" to "https://media.example"))
            first.service(null,"save",org.json.JSONObject().put("kind",kind).put("label",kind)
                .put("hours",0).put("endpoint",endpoint))
        }
        val rows = other.services()
        assertEquals(setOf("jellyfin","plex","omdb","torbox"),rows.map { it.getString("kind") }.toSet())
        assertFalse(rows.toString().contains("fixture-"))
        assertTrue(rows.all { it.getBoolean("personal") && it.getString("mode") == "full" })
        val film = Film("tt1234567","Sample",false)
        assertEquals("Mountain",other.enrich(film).title)
        val omdb = rows.single { it.getString("kind") == "omdb" }
        other.service(omdb.getInt("id"),"enabled",org.json.JSONObject().put("enabled",false))
        assertEquals(film,first.enrich(film))
        for (row in rows) other.service(row.getInt("id"),"remove",row)
        assertTrue(first.services().isEmpty())
    }

    @Test fun licensedMetadataAndArtworkUseSeparateHttpsAuthorities() {
        val origin = System.getenv("NUVORA_FIXTURE_ORIGIN").orEmpty()
        assumeTrue(origin.isNotEmpty())
        withFixtureCertificate {
            val settings = org.json.JSONObject("""{"tmdb":"movie-test","tvdb":"tv-test","fanart":"fan-test",
                "imdbOrigin":"$origin","imdb":"imdb-test"}""")
            val providers = MetadataProviders(settings) { request ->
                val path = when (request.origin) {
                    "https://api.themoviedb.org","https://api4.thetvdb.com","https://webservice.fanart.tv" ->
                        "/metadata" + request.path
                    origin -> request.path
                    else -> error("Invalid metadata authority")
                }
                providerJson(ServerTransport(origin,request.headers).request(path,request.body)) as org.json.JSONObject
            }
            for (chart in Chart.entries) {
                val title = providers.chart(chart).single()
                assertEquals(if (chart.shows) "Snowfall" else "Winter", title.title)
                assertEquals("tmdb:77",title.match)
            }
            for (item in listOf(providers.series("tmdb:77",null),providers.series("tmdb:77",1),
                providers.lookup("tmdb:77:1:3",true))) {
                assertEquals("abcd-123_45",item.fields.getString("trailer"))
                assertEquals("Leo (Director)",item.fields.getString("crew"))
            }
            val film = providers.lookup("tmdb:77",false)
            assertEquals("Winter",film.title)
            assertEquals("https://image.tmdb.org/t/p/w500/snow.jpg",film.images.single())
            val episode = providers.lookup("tvdb:42",true)
            assertEquals("Spring",episode.title)
            assertEquals("https://assets.fanart.tv/spring.jpg",episode.images.single())
            assertEquals("Sunlight",providers.lookup("tt1234567",false).title)
            settings.remove("fanart")
            assertThrows(MediaUnavailable::class.java) { providers.lookup("tmdb:78",false) }
        }
    }


    @Test fun cloudProvidersVerifyIdentityRotateAndResolveOnlyAvailableFiles() {
        val origin = System.getenv("NUVORA_FIXTURE_ORIGIN").orEmpty()
        assumeTrue(origin.isNotEmpty())
        withFixtureCertificate {
            val app = RuntimeEnvironment.getApplication()
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val model = LibraryModel(app, SessionStore(app, key), localKey = { key },
                cloudKey = { key }, metadataKey = { key }, cloudEndpoint = { origin })
            await<Screen.Welcome>(model)
            model.openLocal()
            await<Screen.Home>(model)
            model.openDebrid()
            fun browser() = await<Screen.Debrid>(model) { !it.loading }.browser
            assertTrue(browser().accounts.isEmpty())
            for (service in DebridService.entries) {
                val actions = model.debrid
                actions.begin(service)
                assertEquals(service, browser().linking)
                if (service == DebridService.REAL) {
                    assertEquals("NUVORA", browser().code!!.display)
                    actions.link()
                    assertEquals(R.string.cloud_pending, browser().notice)
                    shadowOf(Looper.getMainLooper()).idleFor(6, java.util.concurrent.TimeUnit.SECONDS)
                } else {
                    actions.link("expired")
                    assertEquals(R.string.cloud_denied, browser().notice)
                    actions.link("redirect")
                    assertEquals(R.string.cloud_unavailable, browser().notice)
                }
                actions.link("fixture+key")
                val profile = requireNotNull(browser().account)
                assertEquals(1893456000L, profile.until)
                actions.browse(profile)
                val folder = browser().directory!!.page.items.single()
                actions.browse(profile, folder)
                val file = browser().directory!!.page.items.single()
                assertTrue(file.name.endsWith("Aurora.mp4"))
                model.selectCloud(profile, file, 0)
                assertEquals(0L, browser().progress)
                model.playCloud()
                assertEquals("$origin/movie.mp4", await<Screen.Playing>(model).stream.url)
                model.checkpoint(12345)
                model.reload()
                assertEquals(12345L, browser().progress)
                model.playCloud()
                assertEquals(12.345, await<Screen.Playing>(model).stream.position.seconds, 0.001)
                model.reload()
                browser()
                repeat(4) { model.debridBack() }
                assertNull(browser().account)
            }
            model.debrid.begin(DebridService.ALL)
            model.debrid.link("missing")
            val missing = requireNotNull(browser().account)
            model.debrid.edit(CloudEdit.UP)
            assertEquals(missing, browser().accounts[3])
            model.debridBack()
            model.debrid.combined()
            val sections = requireNotNull(browser().sections)
            assertEquals(R.string.cloud_unavailable, sections[3].error)
            assertEquals("Aurora", sections.last().items.single().name)
            model.debridBack()
            model.debridBack()
            await<Screen.Home>(model)
            model.exitLocal()
            await<Screen.Welcome>(model)
            kotlinx.coroutines.runBlocking {
                for (service in DebridService.entries) {
                    val transport = DebridTransport { origin }
                    fun api(key: String) = DebridApi(service, CloudToken(key), transport)
                    if (service == DebridService.PREMIUMIZE) {
                        val item = api("unsafe").page("north", 0).items.single()
                        assertTrue(runCatching { api("unsafe").resolve(item) }.isFailure)
                    }
                    if (service == DebridService.ALL || service == DebridService.PREMIUMIZE)
                        assertEquals(R.string.cloud_denied, (runCatching { api("bad").profile() }.exceptionOrNull() as CloudFailure).notice)
                    if (service == DebridService.TORBOX) for (category in listOf("webdl", "usenet")) {
                        val provider = api(category)
                        val directory = provider.page(null, 0).items.single()
                        val selected = provider.page(directory.id, 0).items.single()
                        assertEquals("$origin/movie.mp4", provider.resolve(selected))
                    }
                    val token = if (service == DebridService.PREMIUMIZE) "busy" else "limited"
                    repeat(2) {
                        val failure = runCatching { api(token).profile() }.exceptionOrNull()
                        assertEquals(R.string.cloud_limited, (failure as CloudFailure).notice)
                    }
                    val expired = runCatching { api("expired").profile() }.exceptionOrNull()
                    assertEquals(R.string.cloud_denied, (expired as CloudFailure).notice)
                    val other = api(if (service == DebridService.REAL) "rotated" else "fixture+key")
                    assertEquals(service, other.profile().service)
                    val folder = other.page(null, 0).items.single()
                    val file = other.page(folder.id, 0).items.single()
                    assertTrue(runCatching { other.resolve(file.copy(id = "gone")) }.isFailure)
                    assertTrue(runCatching { other.resolve(file.copy(name = "changed.mp4")) }.isFailure)
                }
            }
        }
    }

    @Test fun addonFailureLeavesOtherCatalogsAndPlaybackAvailable() {
        val origin = System.getenv("NUVORA_FIXTURE_ORIGIN").orEmpty()
        assumeTrue(origin.isNotEmpty())
        withFixtureCertificate {
            val app = RuntimeEnvironment.getApplication()
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val model = LibraryModel(app, SessionStore(app, key), localKey = { key }, addonKey = { key }, metadataKey = { key })
            await<Screen.Welcome>(model)
            model.openLocal()
            await<Screen.Home>(model)
            model.openAddons()
            fun browser() = await<Screen.Addons>(model) { !it.loading }.browser
            fun address(name: String) = "$origin/addon/$name/manifest.json"
            assertTrue(browser().rows.isEmpty())
            model.addons.form()
            for ((name, message) in listOf("malformed" to R.string.addon_invalid,
                "oversize" to R.string.addon_invalid, "redirect" to R.string.addon_redirect)) {
                model.addons.review(address(name))
                assertEquals(message, browser().notice)
                assertTrue(browser().rows.isEmpty())
            }
            kotlinx.coroutines.runBlocking {
                val timeout = runCatching { AddonTransport(200).manifest(address("slow")) }.exceptionOrNull()
                assertEquals(R.string.addon_timeout, (timeout as AddonFailure).messageId)
                val transport = AddonTransport()
                if (System.getenv("NUVORA_ADDON_SDK") == "1") {
                    val sdk = transport.manifest("$origin/sdk/manifest.json")
                    val rows = transport.catalog(sdk, sdk.catalogs.single(), mapOf("search" to "light & sky"), 20)
                    val meta = transport.details(sdk, rows.rows.single())
                    assertEquals("SDK response", meta.description)
                    assertEquals("https://cdn.invalid/movie.mp4",
                        transport.links(sdk, meta.type, meta.id, "stream").single().url)
                    assertEquals("eng", transport.links(sdk, meta.type, meta.id, "subtitles").single().name)
                    println("Official SDK resources passed")
                }
                val tv=transport.manifest(address("television")).configured(emptySet(),"$origin/addon/television/channels.m3u")
                LocalLibrary(app,"direct-tv-fixture"){key}.use { db->
                    val live=AddonLive.open(db,db,db.me(),"test",tv)
                    val start=1797984000L
                    live.schedule(start)
                    val channels=live.timeline(GuideRequest(start)).items
                    assertEquals(setOf("News","Sports"),channels.map { it.title }.toSet())
                    val channel=channels.single { it.title=="News" }
                    assertEquals("Morning news",channel.guide.single().title)
                    val first=live.stream(channel.id){_,_->error("Unexpected")}
                    assertEquals("$origin/live.m3u8",first.url)
                    assertEquals(1,first.liveAlternatives.size)
                    val alternate=live.tune(first.liveAlternatives)
                    assertEquals("$origin/alternate.m3u8",alternate.url)
                    assertTrue(alternate.liveAlternatives.isEmpty())
                    assertEquals("$origin/sport.m3u8",live.stream(channels.single { it.title=="Sports" }.id){_,_->error("Unexpected")}.url)
                }
                val addon = transport.manifest(address("cinema"))
                val catalog = addon.catalogs.last()
                assertTrue(runCatching { transport.catalog(addon, catalog, emptyMap(), 0) }.isFailure)
                val page = transport.catalog(addon, catalog, mapOf("search" to "light & sky"), 0)
                assertEquals("Aurora", page.rows.single().name)
                val show = transport.details(addon, AddonItem("test:8", "series", "Mountains", null, null, emptyList()))
                assertEquals("S2 E1 · Summit", show.videos.single().name)
                val links = transport.links(addon, show.type, show.videos.single().id, "stream")
                assertEquals("$origin/movie.mp4", links.single().url)
            }
            for (name in listOf("offline", "cinema")) {
                model.addons.review(address(name))
                assertEquals("test.$name", browser().preview?.id)
                model.addons.install()
                assertEquals("test.$name", browser().source?.id)
                model.addonBack()
            }
            model.addons.manage(browser().rows.last().addon)
            model.addons.form()
            model.addons.review(address("changed"))
            assertEquals(R.string.addon_invalid, browser().notice)
            model.addons.review(address("configured"))
            assertEquals("test.cinema", browser().preview?.id)
            model.addons.install()
            assertEquals(address("configured"), browser().rows.last().addon.address)
            model.addons.edit(AddonActions.Edit.UPDATE)
            assertEquals(R.string.addon_updated, browser().notice)
            model.addons.choose(browser().source!!.catalogs.first())
            assertEquals(4, browser().page!!.count)
            model.addons.browse(browser(), step = 1)
            assertTrue(browser().page!!.rows.isEmpty())
            model.addons.browse(browser(), step = -1)
            model.addons.details(browser().page!!.rows.single())
            assertEquals("A winter night.", browser().item!!.description)
            assertEquals(listOf("Unavailable"), browser().issues)
            model.addons.resolve(AddonVideo("test:7", "Aurora"))
            assertEquals(listOf("Unavailable"), browser().issues)
            val stream = browser().streams.single()
            kotlinx.coroutines.runBlocking {
                val rows = model.addonDirectory().captions("movie", "test:7", stream).last()
                val english = rows.single { captionLanguage(it.lang) == "en" }
                assertTrue(english.readCaption().cues.isNotEmpty())
            }
            model.addons.select(browser().captions.single())
            model.playAddon(browser().streams.single())
            val playing = await<Screen.Playing>(model)
            assertNotNull(playing.subtitle)
            model.checkpoint(12345)
            model.reload()
            assertEquals(12345L, browser().progress)
            assertEquals("English", browser().caption!!.name)
            model.playAddon(browser().streams.single())
            assertEquals(12.345, await<Screen.Playing>(model).stream.position.seconds, 0.001)
            model.reload()
            browser()
            model.addVersion()
            val unified = await<Screen.Unified>(model) { !it.loading }
            assertEquals(Origin.ADDON, unified.browser.versions.single().source)
            model.playVersion()
            assertEquals(12.345, await<Screen.Playing>(model).stream.position.seconds, 0.001)
            model.reload()
            await<Screen.Unified>(model)
            model.exitLocal()
            await<Screen.Welcome>(model)
        }
    }


    @Test fun personalServersKeepProviderSessionsSeparate() {
        val origin = System.getenv("NUVORA_FIXTURE_ORIGIN").orEmpty()
        assumeTrue(origin.isNotEmpty())
        withFixtureCertificate {
            fixture("media-reset")
            val context = RuntimeEnvironment.getApplication()
            val key = KeyGenerator.getInstance("AES").generateKey()
            val accounts = ServerAccounts(context) { key }
            val folders = FolderStore(context) { key }
            val sources = UnifiedSources(folders, accounts, DebridStore(context) { key }, AddonStore(context))
            val local = LocalLibrary(context) { key }
            val store = UnifiedStore(context) { key }
            val index = store.library("local")
            val browser = UnifiedBrowser(local.me(),"local")
            val pin = PlexPin.create(origin)
            assertEquals("LINK", pin.code)
            assertTrue(pin.servers().isEmpty())
            val secure = pin.servers().single()
            assertEquals("PLEX-test", secure.token)
            assertEquals("Cinema", secure.api.libraries().single().name)
            for (type in MediaSystem.entries) {
                val bad = runCatching { authenticateServer(type, origin, "viewer", "wrong").api.libraries() }
                assertTrue(bad.exceptionOrNull() is MediaDenied)
                val token = if (type == MediaSystem.PLEX) "PLEX-test" else "test"
                val account = authenticateServer(type, origin, "viewer", token)
                val provider = account.api
                val library = provider.libraries().single()
                assertEquals("Cinema", library.name)
                val video = provider.page(library, 0).videos.single()
                assertEquals(0L, video.ms)
                assertEquals("tt1234567",video.match)
                accounts.save("local",listOf(account))
                kotlinx.coroutines.runBlocking {
                    assertTrue(sources.refresh(index,local) {})
                    val group = index.page(0).single()
                    assertEquals(2,group.count)
                    val version = index.versions(group.version.group,0,false).first()
                    assertEquals(1080,version.quality)
                    assertEquals("1080p · HEVC (H.265)", version.extra.getString("videoLine"))
                    assertEquals("E-AC-3 5.1 ENG", version.extra.getString("audioLine"))
                    assertTrue(version.label.contains("3000 kb/s · CC eng"))
                    val choice = sources.resolve(browser,version,local) as ChoiceOfVersion.Server
                    assertEquals(video.id,choice.video.id)
                    assertEquals("alternative",choice.video.selectedCut)
                    val selected = provider.resolve(library,video.id,false,choice.video.selectedCut)
                    assertTrue(selected.url.contains(if (type == MediaSystem.PLEX) "/parts/8/" else "MediaSourceId=alternative"))
                    selected.close()
                    assertThrows(MediaUnavailable::class.java) { provider.resolve(library,video.id,false,"missing") }
                }
                assertThrows(MediaDenied::class.java) {
                    provider.resolve(library.copy(id = "another"), video.id, false)
                }
                val direct = provider.resolve(library, video.id, false)
                assertFalse(direct.url.contains(account.token))
                direct.report(ServerEvent.START, 0, video.duration)
                direct.report(ServerEvent.PROGRESS, 8700L, video.duration)
                direct.report(ServerEvent.PAUSE, 10500L, video.duration)
                direct.report(ServerEvent.STOP, 11000L, video.duration)
                assertEquals(11000L, provider.page(library, 0).videos.single().ms)
                val hls = account.api.resolve(library, video.id, true)
                assertEquals(11000L, hls.video.ms)
                assertFalse(hls.url.contains("api_key"))
                assertTrue(provider.transport.request(hls.url.removePrefix(origin)).startsWith("#EXTM3U"))
                hls.close()
                fixture("revoke-media/$type")
                kotlinx.coroutines.runBlocking {
                    assertFalse(sources.refresh(index,local) {})
                    assertTrue(index.page(0).isEmpty())
                }
                assertThrows(MediaDenied::class.java) { provider.libraries() }
                assertThrows(MediaDenied::class.java) { provider.resolve(library, video.id, true) }
                assertThrows(MediaDenied::class.java) { provider.checkAccess(library, video.id) }
            }
            store.close()
            folders.close()
            local.close()
        }
    }

    private inline fun <reified T : Screen> await(model: LibraryModel, ready: (T) -> Boolean = { true }): T {
        val main = shadowOf(Looper.getMainLooper())
        for (i in 0..1000) {
            main.idle()
            val screen = model.screen.value
            if (screen is T && ready(screen)) return screen
            Thread.sleep(10)
        }
        throw AssertionError("Expected ${T::class.simpleName}, saw ${model.screen.value.javaClass.simpleName}")
    }

    private fun checkPairingLifecycle(model: LibraryModel) {
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val activity = controller.get()
            val factory = viewModelFactory { initializer { model } }
            ViewModelProvider(activity, factory)[LibraryModel::class.java]
            controller.start().resume().visible()
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            fun shows(code: String) = root.descendants.filterIsInstance<TextView>().any { it.text == code }
            root.descendants.filterIsInstance<Button>().single { it.text == "Pair a device" }.performClick()
            val code = await<Screen.Pairing>(model).code
            main.idle()
            assertTrue(shows(code))
            assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            controller.pause()
            main.idle()
            assertFalse(shows(code))
            assertEquals(R.string.code_hidden, await<Screen.Devices>(model).notice)
            controller.resume()
            main.idle()
            assertFalse(shows(code))
            model.issueCode()
            val timed = await<Screen.Pairing>(model)
            main.idle()
            assertTrue(shows(timed.code))
            main.idleFor(121, java.util.concurrent.TimeUnit.SECONDS)
            assertFalse(shows(timed.code))
            assertEquals(R.string.code_expired, await<Screen.Devices>(model).notice)
        }
    }

    private fun fixture(path: String) {
        val address = System.getenv("NUVORA_FIXTURE_ORIGIN")
        val request = URL("$address/fixture/$path").openConnection() as HttpsURLConnection
        try {
            assertEquals(204, request.responseCode)
        } finally {
            request.disconnect()
        }
    }

    private fun checkPortal(model: LibraryModel, origin: String, store: SessionStore) {
        val endpoint = "$origin/fixture/portal.php"
        fun portal(suffix: String) = Portal(endpoint, "02:00:00:00:01:$suffix")
        for (suffix in listOf("03", "04", "05", "07")) {
            model.testProvider(portal(suffix))
            val expected = if (suffix == "05") R.string.provider_expired else R.string.provider_denied
            assertEquals(expected, await<Screen.Playlists>(model).notice)
            assertNotNull(store.restore())
        }
        model.testProvider(portal("02"))
        val options = await<Screen.Provider>(model)
        assertTrue(options.portal)
        assertEquals(listOf("News", "Invalid link"), options.options.rows.map { it.name })
        assertFalse(options.toString().contains("02:00:00"))
        model.addSelection(options.options.rows.first(), "Portal")
        val row = await<Screen.Playlists>(model).rows.single()
        assertTrue(row.portal && row.linked && !row.xtream)
        val api = Connect(requireNotNull(store.restore()))
        val item = api.library(Filter(playlist = row.id)).items.single()
        assertEquals("Portal News", item.title)
        assertEquals("https://icons.invalid/portal.png", api.channelLogo(item.id, row.id).provider)
        assertEquals("live", item.kind)
        assertThrows(PortalUnavailable::class.java) { api.stream(item.id) }
        fun noLease() = assertEquals(0, api.devices().single { it.current }.activePlaybacks)
        noLease()
        val stopped = assertThrows(ServerError::class.java) {
            api.stream(item.id) { _, _ ->
                api.changeDevice(api.devices().single { it.current }, DeviceAction.STOP)
                "$origin/live.m3u8"
            }
        }
        assertEquals(404, stopped.status)
        noLease()
        model.openPlaylist(row)
        await<Screen.Library>(model)
        fun play(): String {
            model.play(item)
            val stream = await<Screen.Playing>(model).stream
            assertTrue(stream.url.startsWith("$origin/live.m3u8?lease="))
            model.reload()
            await<Screen.Library>(model)
            noLease()
            return stream.url
        }
        val url = play()
        assertNotEquals(url, play())
        model.libraryBack()
        await<Screen.Playlists>(model)
        model.publishPlaylist(PlaylistTarget(row.name, row))
        val refreshed = await<Screen.Playlists>(model).rows.single()
        assertNotEquals(row.handle, refreshed.handle)
        assertEquals(item, api.library(Filter(playlist = row.id)).items.single())
        model.testProvider(portal("06"))
        model.addSelection(await<Screen.Provider>(model).options.rows.first(), "Truncated")
        assertEquals(R.string.invalid_playlist, await<Screen.Problem>(model).message)
        model.playlists()
        assertEquals(refreshed, await<Screen.Playlists>(model).rows.single())
        model.testProvider(saved = refreshed)
        model.addSelection(await<Screen.Provider>(model).options.rows.last(), "Bad link")
        val bad = await<Screen.Playlists>(model).rows.first()
        model.play(api.library(Filter(playlist = bad.id)).items.single())
        assertEquals(R.string.portal_unavailable, await<Screen.Tuning>(model) { it.error != null }.error)
        noLease()
        model.playlists()
        for (saved in await<Screen.Playlists>(model).rows) {
            model.changePlaylist(saved, null, false)
            await<Screen.Playlists>(model)
        }
        assertTrue(api.playlists().isEmpty())
    }

    private fun checkChannelGroups(model: LibraryModel, api: Connect, window: Screen.Timeline) {
        val channel = window.page.items.single()
        fun editor() = await<Screen.ChannelGroups>(model) { !it.loading }
        fun openPicker() {
            model.chooseGuideGroup()
            val lookup = await<Screen.GuideLookup>(model) { !it.loading }
            assertEquals(listOf(channel.group), lookup.groups.items)
            model.openChannelGroups()
        }

        fixture("deny")
        model.openChannelGroups(channel)
        assertTrue(editor().rows.isEmpty())
        model.saveChannelGroup(null, channel.group)
        val added = editor().rows.single()
        assertTrue(added.member)
        assertEquals(added, api.channelGroups(channel.id).single())
        // A second device renamed the group while this editor was open.
        api.changeChannelGroup(added, "Weekend")
        model.selectChannelGroup(added)
        model.leaveChannelGroups()
        val revised = editor()
        assertEquals(R.string.groups_changed, revised.notice)
        assertTrue(revised.rows.single().member)
        assertEquals("Weekend", revised.rows.single().name)
        model.leaveChannelGroups()
        openPicker()
        val current = editor().rows.single()
        api.changeChannelGroup(current, "Weekend news")
        model.selectChannelGroup(current)
        val filtered = await<Screen.Timeline>(model)
        assertEquals("Weekend news", filtered.position.custom?.name)
        assertNull(filtered.position.group)
        assertEquals(added.id, filtered.position.request.customGroup)
        assertEquals(channel, filtered.page.items.single())
        assertFalse(filtered.member.canImport)
        model.findProgramme()
        model.searchGuide(channel.title)
        val channels=await<Screen.GuideLookup>(model) { !it.loading }
        assertEquals(channel.id,channels.channels.items.single().id)
        model.selectGuideResult(0)
        val channelJump=await<Screen.Timeline>(model)
        assertEquals(channel.id,channelJump.position.channel)
        assertEquals(added.id,channelJump.position.custom?.id)
        model.findProgramme()
        model.searchGuide("Forecast")
        assertEquals(channel.id, await<Screen.GuideLookup>(model) { !it.loading }.hits.items.single().id)

        model.selectGuideResult(0)
        val jump = await<Screen.Timeline>(model)
        assertEquals(added.id, jump.position.custom?.id)
        assertEquals(channel.guide.last().start, jump.position.time)
        model.openChannelGroups(jump.page.items.single())
        model.selectChannelGroup(editor().rows.single())
        // Back immediately after a toggle must wait for the pending write.
        model.leaveChannelGroups()
        val empty = await<Screen.Timeline>(model)
        assertTrue(empty.page.items.isEmpty())
        assertTrue(api.searchGuide(empty.position.request, "Forecast", null).items.isEmpty())
        openPicker()
        model.saveChannelGroup(editor().rows.single(), "Today")
        assertEquals("Today", editor().rows.single().name)
        model.saveChannelGroup(editor().rows.single(), null)
        assertTrue(editor().rows.isEmpty())
        model.saveChannelGroup(null, "New")
        val removed = editor().rows.single()
        api.changeChannelGroup(removed, null)
        model.selectChannelGroup(removed)
        assertEquals(R.string.group_removed, editor().notice)
        assertTrue(editor().rows.isEmpty())
        fixture("allow")
        model.leaveChannelGroups()
        val unfiltered = await<Screen.GuideLookup>(model)
        assertNull(unfiltered.guide.position.custom)
        assertEquals(channel, unfiltered.guide.page.items.single())
        model.leaveLookup()
    }

    private fun checkChannelLabel(model: LibraryModel, api: Connect) {
        val window = await<Screen.Timeline>(model)
        val playlist = window.position.playlist
        val channel = window.page.items.single()
        model.editChannel(channel)
        val initial = await<Screen.ChannelEditor>(model)
        assertEquals(ChannelLabel(channel.title, null, null, 0), initial.label)
        initial.draft.name = "Discard"
        model.cancelChannelEdit()
        assertEquals(window, await<Screen.Timeline>(model))
        model.editChannel(channel)
        val editor = await<Screen.ChannelEditor>(model)
        assertEquals("", editor.draft.name)
        editor.draft.name = "Stale edit"
        api.saveChannelLabel(channel.id, playlist, initial.label.copy(number = 2))
        model.saveChannel()
        val stale = await<Screen.ChannelEditor>(model) { !it.saving }
        assertEquals(R.string.channel_stale, stale.notice)
        assertEquals("Stale edit", stale.draft.name)
        assertEquals("2", stale.draft.number)
        assertEquals("2 · ${channel.title}", stale.guide.page.items.single().title)
        stale.draft.name = "Local & regional"
        stale.draft.number = "718"
        model.saveChannel()
        val saved = await<Screen.Timeline>(model)
        val renamed = channel.copy(title = "718 · Local & regional")
        assertEquals(R.string.channel_saved, saved.notice)
        assertEquals(renamed, saved.page.items.single())
        assertEquals(window.position, saved.position)
        assertEquals(renamed.title, api.home().recent.first().title)
        assertEquals(renamed.title, api.searchGuide(window.position.request, "Forecast", null).items.single().channel)
        assertEquals(renamed.title, api.library(Filter("live", "718")).items.single().title)
        assertEquals(channel.title, api.channelLabel(channel.id, null).original)
        model.play(renamed)
        val playing = await<Screen.Playing>(model)
        assertEquals(renamed, playing.title)
        kotlinx.coroutines.runBlocking {
            val info = requireNotNull(model.channelInfo(playing))
            assertEquals(renamed.title, info.title)
            assertEquals(api.channelInfo(GuideRequest(System.currentTimeMillis() / 1000, playlist = playlist), renamed.id), info)
            assertTrue(info.guide.isNotEmpty())
            assertSame(playing, model.screen.value)
        }
        model.reload()
        val returned = await<Screen.Timeline>(model)
        assertEquals(renamed, returned.page.items.single())
        model.editChannel(renamed)
        val reset = await<Screen.ChannelEditor>(model)
        reset.draft.name = ""
        reset.draft.number = ""
        model.saveChannel()
        assertEquals(channel, await<Screen.Timeline>(model).page.items.single())
        assertEquals(ChannelLabel(channel.title, null, null, 3), api.channelLabel(channel.id, playlist))
    }

    private fun checkLiveSwitching(model: LibraryModel, api: Connect, rows: List<Title>) {
        assertEquals("Stations", rows.first().playlistName)
        fixture("playback-limit")
        assertEquals(1, api.me().playbackLimit)
        fun slots() = api.devices().single { it.current }.activePlaybacks
        fun started(index: Int): Screen.Playing {
            val playing = await<Screen.Playing>(model) { it.title?.id == rows[index].id }
            assertEquals(1, slots())
            model.markPlayed(playing)
            return playing
        }
        val numbered = rows[1].id
        api.saveChannelLabel(numbered, null, api.channelLabel(numbered, null).copy(number = 999999))
        model.play(rows.first())
        val initial = started(0)
        val denied = assertThrows(ServerError::class.java) {
            kotlinx.coroutines.runBlocking { model.addChannel(initial, rows[1]) }
        }
        assertEquals(409, denied.status)
        fixture("two-players")
        // Hold Main until the second start commits, then dismiss the picker
        // before it can create an engine. The original slot must survive.
        val pending = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            model.addChannel(initial, rows[1])
            fail("Cancelled channel was delivered")
        }
        for (i in 1..100) {
            if (slots() == 2) break
            Thread.sleep(10)
        }
        assertEquals(2, slots())
        pending.cancel()
        for (i in 1..100) {
            shadowOf(Looper.getMainLooper()).idle()
            if (pending.isCompleted) break
            Thread.sleep(10)
        }
        assertTrue(pending.isCompleted)
        assertEquals(1, slots())
        // Neither feed declares parallel connections. The same-origin guard
        // must release the extra grant even when the account allows two.
        assertEquals(409, assertThrows(ServerError::class.java) {
            kotlinx.coroutines.runBlocking { model.addChannel(initial, rows[1]) }
        }.status)
        fixture("playback-limit")
        assertSame(initial, model.screen.value)
        assertEquals(1, slots())
        kotlinx.coroutines.runBlocking {
            assertEquals(rows.first().id, model.channelInfo(initial)?.id)
            fixture("legacy-guide")
            assertEquals(rows.first().id, model.channelInfo(initial)?.id)
            api.hideChannel(rows.first().id)
            fixture("legacy-guide")
            assertNull(model.channelInfo(initial))
            api.restoreHidden(api.hiddenEntries().items.single { it.media == rows.first().id }.id)
            assertSame(initial, model.screen.value)
            assertEquals(1, slots())
            val first = requireNotNull(model.miniGuidePage(initial))
            assertEquals(rows.map { it.id }, first.items.map { it.id })
            val second = requireNotNull(model.miniGuidePage(initial, requireNotNull(first.next)))
            assertEquals("Station 13", second.items.first().title)
            assertEquals(first.items.map { it.id },
                model.miniGuidePage(initial, requireNotNull(second.previous))?.items?.map { it.id })
            assertTrue(model.selectLiveChannel(initial, rows.first().id))
            assertFalse(model.selectLiveChannel(initial, Int.MAX_VALUE))
            assertEquals(R.string.tune_missing, model.tuneNumber(initial, 99999))
            assertSame(initial, model.screen.value)
            api.renewPlayback(requireNotNull(initial.stream.playbackId))
            assertEquals(1, slots())
        }
        repeat(3) { model.switchChannel(ChannelAction.UP) }
        model.switchChannel(ChannelAction.DOWN)
        assertSame(initial, model.screen.value)
        shadowOf(Looper.getMainLooper()).idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
        val next = started(2)
        assertNotEquals(initial.stream.playbackId, next.stream.playbackId)
        model.switchChannel(ChannelAction.LAST)
        started(0)
        model.switchChannel(ChannelAction.LAST)
        val failed = await<Screen.Playing>(model) { it.title?.id == rows[2].id }
        model.liveFailed(failed)
        assertEquals(R.string.failed, await<Screen.Tuning>(model).error)
        for (i in 1..100) {
            if (slots() == 0) break
            Thread.sleep(10)
        }
        val competing = api.stream(rows[1].id)
        model.switchChannel(ChannelAction.LAST)
        await<Screen.Tuning>(model) { it.error == R.string.playback_limit }
        assertEquals(1, slots())
        api.releasePlayback(requireNotNull(competing.playbackId))
        model.play(rows.first())
        started(0)
        model.reload()
        assertEquals(rows.first().id, await<Screen.Timeline>(model).position.channel)
        assertEquals(0, slots())

        val confirmed = listOf(rows.first().id, rows[2].id)
        assertEquals(confirmed, api.home().liveHistory.take(2).map { it.id })
        assertEquals(confirmed, api.library(Filter("liveHistory", "Station")).items.map { it.id })
        api.clearLiveHistory()
        assertTrue(api.home().liveHistory.isEmpty())

        // Leave the Main looper paused until the server has granted the pending slot.
        model.play(rows[1])
        for (i in 1..100) {
            if (slots() == 1) break
            Thread.sleep(10)
        }
        assertEquals(1, slots())
        model.reload()
        await<Screen.Timeline>(model)
        model.play(rows[2])
        val playing = started(2)
        kotlinx.coroutines.runBlocking {
            assertTrue(model.selectLiveChannel(playing, rows[1].id))
        }
        val current = started(1)
        kotlinx.coroutines.runBlocking { assertNull(model.tuneNumber(current, 999999)) }
        assertSame(current, model.screen.value)
        api.renewPlayback(requireNotNull(current.stream.playbackId))
        model.switchChannel(ChannelAction.LAST)
        val other = started(2)
        kotlinx.coroutines.runBlocking { assertNull(model.tuneNumber(other, 999999)) }
        assertTrue(started(1).title!!.title.startsWith("999999 · "))
        model.reload()
        assertEquals(numbered, await<Screen.Timeline>(model).position.channel)
        assertEquals(0, slots())

        // Choosing a feed outside the active playlist must not reserve a second slot.
        val backupFile = "#EXTINF:-1 group-title=\"Sports & news\",Alternate\nhttps://media.invalid/live/spare"
        api.publish(PlaylistTarget("Alternate feeds"), backupFile.byteInputStream(), {}, {})
        val spare = api.playlists().single { it.name == "Alternate feeds" }
        val selection = GuideRequest(0, playlist = spare.id, group = "Sports & news")
        model.play(rows.first())
        val primary = started(0)
        val alternate = kotlinx.coroutines.runBlocking {
            val channel = requireNotNull(model.miniGuidePage(primary, 0, selection = selection)).items.single()
            assertNull(model.chooseBackup(primary, channel.id, null))
            requireNotNull(model.chooseBackup(primary, channel.id, selection))
        }
        assertSame(primary, model.screen.value)
        assertEquals(1, slots())
        model.liveFailed(primary)
        val fallback = await<Screen.Playing>(model) { it.title?.id == alternate.id }
        assertTrue(fallback.backupAttempt)
        assertEquals(1, slots())
        model.reload()
        assertEquals(spare.id, await<Screen.Timeline>(model).position.playlist)
        assertEquals(0, slots())
        api.changePlaylist(spare, null, false)
    }

    private fun checkChannelOrder(model: LibraryModel, api: Connect) {
        val raw = (1..55).joinToString("\n") { "#EXTINF:-1,Station $it\nhttps://media.invalid/move/$it" }
        model.publishPlaylist(PlaylistTarget("Stations"), file = { raw.byteInputStream() })
        val list = await<Screen.Playlists>(model).rows.single()
        model.openGuide(list)
        val initial = await<Screen.Timeline>(model)
        fixture("offline")
        kotlinx.coroutines.runBlocking { model.refreshGuide(initial) { true } }
        val offline = await<Screen.Timeline>(model)
        assertSame(initial.page, offline.page)
        assertEquals(R.string.guide_refresh_failed, offline.notice)
        kotlinx.coroutines.runBlocking { model.refreshGuide(offline) { true } }
        val guide = await<Screen.Timeline>(model)
        assertEquals(initial, guide)
        val first = guide.page.items.first()
        fun move() = await<Screen.ChannelMove>(model) { !it.loading && !it.saving }
        model.startChannelMove(first)
        model.chooseChannelPosition(3)
        assertEquals(guide.page.items[3], move().target)
        model.cancelChannelMove()
        assertEquals(guide, await<Screen.Timeline>(model))
        model.startChannelMove(first)
        model.pageChannelMove(requireNotNull(move().page.next))
        assertEquals(guide.page.next, move().after)
        model.chooseChannelPosition(0)
        val destination = requireNotNull(move().target)
        assertEquals("Station 13", destination.title)
        model.saveChannelMove()
        val saved = await<Screen.Timeline>(model)
        assertEquals(R.string.channel_order_saved, saved.notice)
        assertEquals(first.id, saved.position.channel)
        assertEquals(first.copy(channelPosition = destination.channelPosition), saved.page.items.first())
        assertNull(saved.page.total)
        val counts = api.guideCounts(saved.position.request, saved.page.items.first())
        assertEquals(55, counts.total)
        assertEquals(12, counts.preceding)
        val previous = api.timeline(guide.position.request.copy(after = saved.page.previous!!))
        assertEquals(destination.id, previous.items.last().id)
        assertEquals(first.id, api.timeline(guide.position.request.copy(anchor = first.id)).items.first().id)
        val library = api.library(Filter("live", playlist = list.id))
        assertEquals(first.id, library.items[12].id)
        assertEquals(5, api.library(Filter("live", after = library.next!!, playlist = list.id)).items.size)
        model.startChannelMove(saved.page.items.first())
        model.pageChannelMove(0)
        assertEquals(0, move().after)
        model.chooseChannelPosition(0)
        val stale = move()
        api.moveChannel(stale.item, requireNotNull(stale.target), list.id)
        model.saveChannelMove()
        val latest = await<Screen.Timeline>(model)
        assertEquals(R.string.channel_order_changed, latest.notice)
        assertEquals(guide.page.items, latest.page.items)
        model.editLogo(first)
        fun editor() = await<Screen.LogoEditor>(model) { !it.loading && !it.saving }
        assertNull(editor().preview)
        model.previewLogoLink("http://insecure.invalid")
        assertEquals(R.string.logo_error, editor().notice)
        val image = logoBitmap(ByteArray(24576) { -1 })
        api.saveLogo(first.id, list.id, ChannelLogo(0, image, null))
        assertTrue(model.startLogoPick())
        model.finishLogoPick { logoDocument().inputStream() }
        assertTrue(editor().changed)
        model.saveLogo()
        val conflict = editor()
        assertEquals(R.string.logo_stale, conflict.notice)
        assertFalse(conflict.changed)
        assertNotNull(conflict.preview)
        assertNotNull(api.library(Filter("live", playlist = list.id)).items.first().logo)
        model.clearLogo()
        model.saveLogo()
        val cleared = await<Screen.Timeline>(model)
        assertNull(cleared.page.items.first().logo)
        assertNull(api.library(Filter("live", playlist = list.id)).items.first().logo)
        model.editLogo(cleared.page.items.first())
        editor()
        assertTrue(model.startLogoPick())
        model.finishLogoPick { logoDocument().inputStream() }
        assertTrue(editor().changed)
        model.saveLogo()
        assertNotNull(await<Screen.Timeline>(model).page.items.first().logo)
        assertNotNull(api.channelLogo(first.id, null).image)
        checkLiveSwitching(model, api, latest.page.items)
        model.closeGuide()
        model.changePlaylist(await<Screen.Playlists>(model).rows.single(), null, false)
        assertTrue(await<Screen.Playlists>(model).rows.isEmpty())
    }

    private fun checkHidden(model: LibraryModel, api: Connect) {
        val guide = await<Screen.Timeline>(model)
        val channel = guide.page.items.single()
        fun hidden() = await<Screen.Hidden>(model) { !it.loading }
        model.hideChannel(channel, true)
        val empty = await<Screen.Timeline>(model)
        assertTrue(empty.page.items.isEmpty())
        assertEquals(R.string.group_hidden, empty.notice)
        assertTrue(api.searchGuide(guide.position.request, "Forecast", null).items.isEmpty())
        model.openHidden()
        val group = hidden().page.items.single()
        assertNull(group.media)
        assertEquals(channel.group, group.name)
        api.restoreHidden(group.id)
        model.restoreHidden(0)
        assertEquals(R.string.visibility_changed, hidden().notice)
        model.leaveHidden()
        assertEquals(channel, await<Screen.Timeline>(model).page.items.single())
        model.hideChannel(channel, false)
        assertTrue(await<Screen.Timeline>(model).page.items.isEmpty())
        model.chooseGuideGroup()
        assertTrue(await<Screen.GuideLookup>(model) { !it.loading }.groups.items.isEmpty())
        model.openHidden()
        assertEquals(channel.id, hidden().page.items.single().media)
        model.restoreHidden(0)
        model.leaveHidden()
        val picker = await<Screen.GuideLookup>(model) { !it.loading }
        assertEquals(channel.group, picker.groups.items.single())
        model.leaveLookup()
        assertEquals(channel, await<Screen.Timeline>(model).page.items.single())
        assertTrue(api.hiddenEntries().items.isEmpty())
    }

    private fun checkRadio(model: LibraryModel, origin: String, api: Connect) {
        val account = Xtream(origin, "test user", "sample+pass&key")
        model.testProvider(account)
        val root = await<Screen.Provider>(model)
        model.browseProvider(root.options.rows.single { it.kind == Catalog.RADIO })
        val category = await<Screen.Provider>(model).options.rows.single()
        assertEquals(Choice(Catalog.RADIO, "Music", "8"), category)
        // The same category may contain video when imported as an entire live source.
        val kinds = mutableListOf<String>()
        account.playlist(category.copy(kind = Catalog.LIVE), {}) { input ->
            parseLocalPlaylist(input, {}) { kinds.add(it.kind) }
        }
        assertEquals(listOf("radio", "live", "radio"), kinds)
        model.addSelection(category, "Stations")
        val row = await<Screen.Playlists>(model).rows.single()
        assertTrue(row.radioOnly && row.xtream)
        assertEquals(2, row.entries)
        fun stations() = api.library(Filter("radio", playlist = row.id)).items
        val entries = stations()
        assertEquals(setOf("Night FM", "Day FM"), entries.map { it.title }.toSet())
        assertTrue(entries.all { it.group == "Music" && !it.canResume && it.guide.isEmpty() })
        assertFalse(entries.toString().contains("sample"))
        assertTrue(api.timeline(GuideRequest(System.currentTimeMillis() / 1000, playlist = row.id)).items.isEmpty())
        val station = entries.single { it.title == "Night FM" }
        val stream = api.stream(station.id)
        assertEquals("$origin/live/test%20user/sample%2Bpass%26key/81.m3u8", stream.url)
        val slot = requireNotNull(stream.playbackId)
        assertEquals(404, assertThrows(ServerError::class.java) { api.liveStarted(slot) }.status)
        api.releasePlayback(slot)
        api.favorite(station.id, true)
        model.publishPlaylist(PlaylistTarget(row.name, row))
        val fresh = await<Screen.Playlists>(model).rows.single()
        assertTrue(fresh.radioOnly && fresh.xtream)
        assertNotEquals(row.handle, fresh.handle)
        assertEquals(row.revision + 1, fresh.revision)
        assertEquals(station.id, stations().single { it.favorite }.id)
        model.changePlaylist(fresh, null, false)
        assertTrue(await<Screen.Playlists>(model).rows.isEmpty())
    }

    private fun checkWholePlaylist(api:LibrarySource, origin:String) {
        val provider=Xtream(origin,"test user","sample+pass&key")
        provider.test()
        val target=PlaylistTarget("Coastal",parts=6)
        provider.playlist(Choice(Catalog.LIVE,target.name,"all",target.parts),{}) {
            api.publish(target,it,{}, {})
        }
        val row=api.playlists().single()
        assertEquals(6,row.parts)
        assertEquals(2,row.entries)
        val movie=api.library(Filter("vod",playlist=row.id)).items.single()
        assertEquals("https://images.invalid/westward.png",api.artwork(listOf(movie.id),row.id)[movie.id])
        assertTrue(api.library(Filter("episode",playlist=row.id)).items.isEmpty())
        val show=api.shows(row.id,"coast",0).single()
        assertEquals("https://images.invalid/coast.jpg",show.poster)
        assertEquals("On the coast (2021)",show.title)
        provider.episodes(show,{}) { input ->
            api.publish(PlaylistTarget(row.name,row,append=true),input,{}, {})
        }
        val episodes=api.library(Filter("episode",playlist=row.id)).items
        assertEquals(2,episodes.size)
        if (api is Connect) {
            api.me()
            assertTrue(api.catalogMatches)
            val film = Film("tt1234567","Westward",false,2019)
            fun find(film: Film, corrected: List<Int> = emptyList()) =
                api.matchVersions(film,null,null,0,emptyList(),corrected).map { it.ref.toInt() }
            assertEquals(listOf(movie.id),find(film))
            val other = film.copy(title="Different")
            assertTrue(find(other).isEmpty())
            assertEquals(listOf(movie.id),find(other,listOf(movie.id)))
            val series = Film("tt1234568","On the coast",true,2021)
            assertEquals(show.ref,api.matchingShows(row.id,series) {}.single().ref)
            val episode = Installment("tt1234568:2:3",2,3,"Arrival","","","",null)
            val version = api.matchVersions(series,episode,row.id,0,emptyList(),emptyList()).single()
            assertEquals("name:on the coast:2021:2:3",version.match)
            assertTrue(api.matchVersions(series,episode,null,0,listOf(row.id),emptyList()).isEmpty())
        }
        assertEquals(row.handle,api.playlists().single().handle)
        val revision=api.chooseGroup(row.id,row.revision,"episode",show.code,false)
        assertTrue(api.shows(row.id,"",0).isEmpty())
        assertTrue(api.library(Filter("episode",playlist=row.id)).items.isEmpty())
        val restored=api.chooseGroup(row.id,revision,"episode",null,true)
        assertEquals(episodes,api.library(Filter("episode",playlist=row.id)).items)
        api.changePlaylist(row.copy(revision=restored),null,false)
    }

    private fun checkXtream(model: LibraryModel, origin: String, store: SessionStore) {
        checkWholePlaylist(Connect(requireNotNull(store.restore())), origin)
        model.testProvider(Xtream(origin, "wrong", "wrong"))
        assertEquals(R.string.provider_denied, await<Screen.Playlists>(model).notice)
        model.testProvider(Xtream(origin, "expired", "wrong"))
        assertEquals(R.string.provider_expired, await<Screen.Playlists>(model).notice)
        val account = Xtream(origin, "test user", "sample+pass&key")
        model.testProvider(account)
        val root = await<Screen.Provider>(model)
        assertFalse(root.toString().contains("sample+pass"))
        val live = root.options.rows.first { it.kind == Catalog.LIVE }
        model.browseProvider(live)
        val station = await<Screen.Provider>(model).options.rows.single { it.id == "5" }
        model.addSelection(station, "Channels")
        val source = await<Screen.Playlists>(model).rows.single()
        val artwork = "https://images.invalid/poster?token=private"
        fun illustrated(channel: String, time: Long) = String(fixtureGuide(channel, time, false))
            .replace("<title>News", """<icon src="$artwork"/><title>News""").toByteArray()
        val guide = illustrated("channel.test", System.currentTimeMillis() / 1000)
        assertTrue(model.startPick(PlaylistTarget(source.name, source, guide = true)))
        model.finishPick { guide.inputStream() }
        val imported = await<Screen.Playlists>(model)
        assertTrue(imported.guide)
        assertEquals(ImportSummary(2, 1), imported.result)
        var channels = imported.rows.single()
        assertEquals(source.revision + 1, channels.revision)
        assertTrue(channels.xtream && channels.linked)
        val api = Connect(requireNotNull(store.restore()))
        val entry = api.library(Filter(playlist = channels.id)).items.single()
        assertEquals("live", entry.kind)
        assertEquals("Local news", entry.group)
        assertEquals("https://icons.invalid/news.png", api.channelLogo(entry.id, channels.id).provider)
        assertEquals(listOf("News & sport", "Forecast"), entry.guide.map { it.title })
        assertEquals(entry.guide, api.home().recent.first().guide)
        model.openGuide(channels)
        val window = await<Screen.Timeline>(model)
        assertEquals(entry.guide, window.page.items.single().guide)
        assertEquals(3, entry.guide.first().archiveDays)
        assertEquals(404, assertThrows(ServerError::class.java) {
            api.replay(entry.id, Replay(channels.id, entry.guide.last()))
        }.status)
        assertTrue(entry.guide.first().hasArtwork)
        assertFalse(entry.guide.last().hasArtwork)
        assertFalse(window.toString().contains("private"))
        assertEquals(artwork, api.programmeArtwork(entry.id, channels.id, entry.guide.first()))
        assertNull(api.programmeArtwork(entry.id, null, entry.guide.first().copy(title = "Replaced")))
        checkChannelGroups(model, api, window)
        checkChannelLabel(model, api)
        checkHidden(model, api)
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val reminder = Reminder(model.scope(window.member), channels.id, entry.id, entry.title, entry.guide.last())
        assertEquals(R.string.reminder_saved, Reminders.save(context, reminder))
        model.openReminder(reminder.id)
        val selected = await<Screen.Timeline>(model)
        assertEquals(reminder.show.start, selected.position.time)
        assertEquals(channels.id, selected.position.playlist)
        assertNull(selected.notice)
        val scope = window.position.request
        assertEquals(listOf("Local news"), api.guideGroups(scope, null).items)
        assertTrue(api.guideGroups(scope, "Local news").items.isEmpty())
        assertTrue(api.searchGuide(scope.copy(group = "Missing"), "news", null).items.isEmpty())
        val filtered = scope.copy(group = "Local news")
        assertEquals(api.playlists().map { it.id },api.pickerPlaylists().map { it.id })
        val match = api.searchGuide(filtered, "NEWS & spo", null).items.single()
        assertTrue(api.searchGuide(filtered, "news", match.cursor).items.isEmpty())
        assertEquals(entry.id, match.id)
        assertEquals(match.show.title, api.timeline(filtered).items.single().guide.first().title)
        assertTrue(api.timeline(window.position.request.copy(start = entry.guide.last().stop))
            .items.single().guide.isEmpty())
        model.editChannelGuide(window.page.items.single())
        val editor = await<Screen.GuideEditor>(model)
        assertEquals("channel.test", editor.settings.provider)
        assertEquals(listOf("channel.test"), editor.settings.ids.items)
        editor.draft.channel = "test.manual"
        editor.draft.minutes = "-60"
        model.saveGuideEdit()
        val adjusted = await<Screen.Timeline>(model)
        assertEquals(R.string.guide_saved, adjusted.notice)
        assertTrue(adjusted.page.items.single().guide.isEmpty())
        model.openReminder(reminder.id)
        assertEquals(R.string.guide_changed, await<Screen.Timeline>(model).notice)
        assertNull(Reminders.find(context, reminder.id))
        val saved = api.guideSettings(channels.id, entry.id)
        assertEquals(-60, saved.minutes)
        assertEquals("test.manual", saved.channel)
        model.closeGuide()
        val lists = await<Screen.Playlists>(model)
        assertEquals(channels.id, lists.focusId)
        val later = illustrated("test.manual", entry.guide.first().start + 3660)
        assertTrue(model.startPick(PlaylistTarget(channels.name, lists.rows.single(), guide = true, keepUnmatched = true)))
        model.finishPick { later.inputStream() }
        val mapped = await<Screen.Playlists>(model)
        assertEquals(ImportSummary(3, 0), mapped.result)
        assertEquals(entry.guide, api.timeline(filtered).items.single().guide)
        assertEquals(artwork, api.programmeArtwork(entry.id, channels.id, entry.guide.first()))
        assertEquals(match, api.searchGuide(filtered, "news", null).items.single())
        channels = mapped.rows.single()
        val stream = api.stream(entry.id)
        assertEquals(2, stream.connections)
        assertEquals("$origin/live/test%20user/sample%2Bpass%26key/20.m3u8", stream.url)
        api.releasePlayback(requireNotNull(stream.playbackId))
        model.testProvider(saved = channels)
        val movies = await<Screen.Provider>(model).options.rows.first { it.kind == Catalog.MOVIES }
        model.browseProvider(movies)
        val categories = await<Screen.Provider>(model)
        assertTrue(categories.options.more)
        assertEquals(50, categories.options.rows.size)
        model.browseProvider(movies, 1)
        assertEquals("51", await<Screen.Provider>(model).options.rows.single().id)
        model.browseProvider(movies)
        model.addSelection(await<Screen.Provider>(model).options.rows[1], "Broken")
        assertEquals(R.string.invalid_playlist, await<Screen.Problem>(model).message)
        assertEquals(listOf(channels.id), api.playlists().map { it.id })
        model.playlists()
        await<Screen.Playlists>(model)
        model.testProvider(saved = channels)
        await<Screen.Provider>(model)
        model.browseProvider(movies)
        model.addSelection(await<Screen.Provider>(model).options.rows.first(), "Movies")
        val movieList = await<Screen.Playlists>(model).rows.first()
        assertEquals(1, movieList.entries)
        model.openPlaylist(movieList)
        val film = await<Screen.Library>(model).page.items.single()
        assertEquals("Demo film", film.title)
        assertEquals("vod", film.kind)
        model.search("vod", "Demo")
        assertEquals(movieList.id, await<Screen.Library>(model).filter.playlist)
        model.libraryBack()
        await<Screen.Playlists>(model)
        model.publishPlaylist(PlaylistTarget(movieList.name, movieList))
        val renewed = await<Screen.Playlists>(model).rows.first()
        assertNotEquals(movieList.handle, renewed.handle)
        assertTrue(renewed.xtream)
        model.testProvider(saved = renewed)
        val series = await<Screen.Provider>(model).options.rows.first { it.kind == Catalog.SERIES }
        model.browseProvider(series)
        model.browseProvider(await<Screen.Provider>(model).options.rows.single())
        val show = await<Screen.Provider>(model).options.rows.single()
        assertEquals("On the coast", show.name)
        model.browseProvider(show)
        val seasons = await<Screen.Provider>(model).options.rows
        assertEquals(listOf(2, 10), seasons.map { it.season })
        model.addSelection(seasons.first(), "Season 2")
        val rows = await<Screen.Playlists>(model).rows
        assertEquals(3, rows.size)
        val episode = api.library(Filter(playlist = rows.first().id)).items.single()
        assertEquals("episode", episode.kind)
        assertEquals("On the coast S02E03 Arrival", episode.title)
        assertEquals(58, episode.duration)
        val video = api.episode(episode, rows.first().id)
        assertNull(video.episodes!!.next)
        assertEquals("$origin/series/test%20user/sample%2Bpass%26key/71.mp4", video.url)
        api.releasePlayback(requireNotNull(video.playbackId))
        account.playlist(seasons.last(), {}) {
            api.publish(PlaylistTarget("Season 10"), it, {}, {})
        }
        val lastList = api.playlists().single { it.name == "Season 10" }
        val finale = api.library(Filter(playlist = lastList.id)).items.single()
        val otherDevice = Connect.login(origin, "viewer", System.getenv().getValue("NUVORA_FIXTURE_PASSWORD"))
        try {
            model.openPlaylist(rows.first())
            await<Screen.Library>(model)
            model.play(episode)
            val first = await<Screen.Playing>(model)
            assertEquals(finale.id, first.stream.episodes!!.next!!.id)
            val newer = otherDevice.save(finale.id, Position(17.5, 0))
            model.checkpoint(0, watched = true)
            model.switchEpisode(first, true)
            val last = await<Screen.Playing>(model)
            assertEquals(newer, last.stream.position)
            assertNull(last.stream.episodes!!.next)
            model.switchEpisode(first, false)
            model.switchEpisode(last, true)
            assertSame(last, model.screen.value)
            model.checkpoint(21000)
            model.reload()
            val finished = await<Screen.Library>(model).page.items.single()
            assertTrue(finished.watched)
            val remote = otherDevice.episode(finale, lastList.id)
            assertEquals(21.0, remote.position.seconds, 0.001)
            otherDevice.releasePlayback(requireNotNull(remote.playbackId))
            model.play(finale.copy(seconds = 21.0), restart = true)
            assertEquals(R.string.episode_changed, await<Screen.Problem>(model).message)
            model.reload()
            await<Screen.Library>(model)
            model.toggleWatched(finished)
            assertFalse(await<Screen.Library>(model).page.items.single().watched)
            model.libraryBack()
            model.openPlaylist(await<Screen.Playlists>(model).rows.single { it.id == lastList.id })
            val reviewed = await<Screen.Library>(model).page.items.single()
            otherDevice.save(finale.id, Position(23.0, reviewed.revision!!))
            model.play(reviewed, restart = true)
            assertEquals(R.string.conflict, await<Screen.Problem>(model).message)
            model.reload()
            val restart = await<Screen.Library>(model).page.items.single()
            model.play(restart, restart = true)
            assertTrue(await<Screen.Playing>(model).restart)
            model.checkpoint(0)
            model.reload()
            assertFalse(await<Screen.Library>(model).page.items.single().canRestart)
            model.libraryBack()
            await<Screen.Playlists>(model)
        } finally {
            otherDevice.logout()
        }
        api.changePlaylist(lastList, null, false)
        model.playlists()
        await<Screen.Playlists>(model)
        model.editPlaylistOrder(rows.last())
        val cancelled = await<Screen.PlaylistOrder>(model)
        cancelled.draft.select(0)
        model.cancelPlaylistOrder()
        assertEquals(rows, await<Screen.Playlists>(model).rows)
        assertEquals(rows.map { it.id }, api.playlists().map { it.id })

        model.editPlaylistOrder(rows.first())
        await<Screen.PlaylistOrder>(model).draft.select(2)
        model.savePlaylistOrder()
        val savedOrder = await<Screen.Playlists>(model)
        val moved = rows.drop(1) + rows.first()
        assertEquals(moved, savedOrder.rows)
        assertEquals(rows.first().id, savedOrder.focusId)
        assertEquals(R.string.order_saved, savedOrder.notice)
        assertEquals(moved.map { it.id }, api.playlists().map { it.id })
        assertEquals(entry.guide, api.timeline(filtered).items.single().guide)

        model.editPlaylistOrder(moved.last())
        await<Screen.PlaylistOrder>(model).draft.select(0)
        api.reorderPlaylists(moved.map { it.id }, moved.reversed().map { it.id })
        model.savePlaylistOrder()
        val conflict = await<Screen.Playlists>(model)
        assertEquals(R.string.playlist_stale, conflict.notice)
        assertEquals(moved.reversed(), conflict.rows)

        model.editPlaylistOrder(conflict.rows.first())
        await<Screen.PlaylistOrder>(model).draft.select(1)
        fixture("deny")
        model.savePlaylistOrder()
        assertEquals(R.string.denied, await<Screen.Problem>(model).message)
        fixture("allow")
        model.playlists()
        assertEquals(conflict.rows, await<Screen.Playlists>(model).rows)
        // Legacy servers accept only the original text fields and omit guideArtwork from /me.
        fixture("legacy-artwork")
        val legacy = Connect(requireNotNull(store.restore()))
        legacy.importGuide(rows.single { it.id == channels.id }, later.inputStream(), {}, {}, true)
        val plain = legacy.timeline(filtered).items.single().guide
        assertEquals(entry.guide.map { it.copy(hasArtwork = false) }, plain)
        model.playlists()
        for (row in await<Screen.Playlists>(model).rows) {
            model.changePlaylist(row, null, false)
            await<Screen.Playlists>(model)
        }
        assertTrue(api.playlists().isEmpty())
    }

    private fun checkOtherDevices(restored: LibraryModel, origin: String, store: SessionStore) {
        fun device() = Connect.login(origin, "viewer", System.getenv().getValue("NUVORA_FIXTURE_PASSWORD"))
        restored.authenticate { device() }
        await<Screen.Home>(restored)
        restored.devices()
        val initial = await<Screen.Devices>(restored)
        assertNotNull(initial.review)
        restored.reviewOthers(initial)
        val cancelled = await<Screen.Devices>(restored) { it.reviewing }
        restored.devicesBack()
        restored.signOutOthers(cancelled)
        assertEquals(initial, restored.screen.value)
        restored.reviewOthers(restored.screen.value as Screen.Devices)
        val stale = await<Screen.Devices>(restored) { it.reviewing }
        val joined = device()
        restored.signOutOthers(stale)
        val changed = await<Screen.Devices>(restored)
        assertEquals(R.string.devices_changed, changed.notice)
        assertFalse(changed.reviewing)
        assertEquals("viewer", joined.me().name)
        restored.reviewOthers(changed)
        val confirmed = await<Screen.Devices>(restored) { it.reviewing }
        restored.signOutOthers(confirmed)
        val result = await<Screen.Devices>(restored)
        assertEquals(R.string.others_signed_out, result.notice)
        assertTrue(result.rows.single().current)
        assertNull(result.review)
        assertEquals(401, assertThrows(ServerError::class.java) { joined.me() }.status)
        assertEquals("viewer", requireNotNull(store.client()).me().name)
    }

    @Test fun connectedClientUsesTheServerContract() {
        val env = System.getenv()
        assumeTrue("Run npm run test:android for a live fixture", env.containsKey("NUVORA_FIXTURE_CERT"))
        val origin = env.getValue("NUVORA_FIXTURE_ORIGIN")
        withFixtureCertificate {
            val app = RuntimeEnvironment.getApplication()
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = SessionStore(app, key)
            val model = LibraryModel(app, store, playlistKey = { key }, addonKey = { key },
                cloudKey = { key }, metadataKey = { key }, cloudEndpoint = { origin })
            await<Screen.Welcome>(model)
            Robolectric.buildActivity(android.app.Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val welcome = Screens(activity,model) {}.welcome(null) as ViewGroup
                activity.setContentView(welcome)
                val looper = shadowOf(Looper.getMainLooper())
                looper.idle()
                fun click(label: String) = welcome.descendants.filterIsInstance<Button>().first { it.text == label }.performClick()
                fun fields() = welcome.descendants.filterIsInstance<android.widget.EditText>().toList()
                fun rejected(label: String, values: List<String>) {
                    val controls = fields()
                    controls.zip(values).forEach { (field, value) -> field.setText(value) }
                    click(label)
                    await<Screen.Welcome>(model) { controls.last().error != null }
                    assertEquals(controls, fields())
                    assertEquals(values, fields().map { it.text.toString() })
                    assertTrue(fields().all { it.isEnabled && !it.isSaveEnabled })
                    assertNull(store.restore())
                }
                rejected("Check code",listOf(origin,"000000000000"))
                click("Use a password")
                rejected("Sign in",listOf(origin,"viewer","wrong-password"))
                rejected("Sign in",listOf(origin,"viewer","wrong-password-again"))
            }
            val standaloneTracks = TrackDefaults("fr", TrackDefaults.OFF,
                SubtitleAppearance(SubtitleSize.NORMAL, SubtitleStyle.OUTLINE), rewindSeconds = 20, forwardSeconds = 60,
                video = VideoSettings(150, -300, VideoRatio.CINEMA, true, 120),
                output = OutputSettings(DisplayMatch.SOURCE, Decoder.HARDWARE))
            val accountTracks = TrackDefaults("de", "en",
                SubtitleAppearance(SubtitleSize.LARGE, SubtitleStyle.YELLOW_ON_BLACK), rewindSeconds = 10, forwardSeconds = 30,
                video = VideoSettings(-100, 400, VideoRatio.STANDARD, false, 110),
                output = OutputSettings(DisplayMatch.OFF, Decoder.SOFTWARE, false))
            model.trackPreferences.save("local", standaloneTracks)
            assertEquals(standaloneTracks, model.trackDefaults())
            val id = installation(app, origin)
            assertEquals(id, installation(app, origin))
            assertTrue(id != installation(app, "https://another.invalid"))
            val code = URL("$origin/fixture/pair-code").readText()
            model.previewPair(origin, code)
            val abandonedReview = await<Screen.ConfirmPair>(model)
            assertEquals("viewer", abandonedReview.username)
            assertEquals(origin, abandonedReview.origin)
            assertNull(store.restore())
            model.dismissReview()
            model.confirmPair(abandonedReview)
            await<Screen.Welcome>(model)
            assertNull(store.restore())
            model.previewPair(origin, code)
            val review = await<Screen.ConfirmPair>(model)
            fixture("limit")
            model.confirmPair(review)
            assertEquals(R.string.device_limit, await<Screen.Welcome>(model).message)
            assertNull(store.restore())
            fixture("unlimited")
            model.previewPair(origin, code.lowercase())
            model.confirmPair(await<Screen.ConfirmPair>(model))
            val pairedHome = await<Screen.Home>(model)
            val updates = requireNotNull(model.updateClient)
            val rules = requireNotNull(Connect.updateRules(origin))
            assertEquals(rules, ClientRules.read(requireNotNull(updates.profile)))
            assertTrue(rules.accepts(BuildConfig.VERSION_CODE, BuildConfig.CONNECT_PROTOCOL))
            assertNull(updates.reportVersion(versionReport()))
            assertNull(pairedHome.shelves.featured)
            checkManagedPicker(model, pairedHome, origin)
            checkAssignedStreamTabs(model, pairedHome, Connect(requireNotNull(store.restore())))
            val cloudStore = DebridStore(app) { key }
            val personal = CloudProfile(DebridService.PREMIUMIZE, "local-only", "Premium", null)
            cloudStore.link("local", personal, CloudToken("local-secret"))
            model.openDebrid()
            fun cloud() = await<Screen.Debrid>(model) { !it.loading }.browser
            assertTrue(cloud().accounts.isEmpty())
            model.debrid.begin(DebridService.PREMIUMIZE)
            model.debrid.link("fixture+key")
            val profile = requireNotNull(cloud().account)
            val cloudScope = requireNotNull(model.recordingScope())
            assertEquals(listOf(profile), cloudStore.profiles(cloudScope))
            assertEquals(listOf(personal), cloudStore.profiles("local"))
            model.debrid.browse(profile)
            model.debrid.browse(profile, cloud().directory!!.page.items.single())
            val file = cloud().directory!!.page.items.single()
            model.selectCloud(profile, file, 0)
            assertEquals(0L, cloud().progress)
            model.playCloud()
            val cloudStream = await<Screen.Playing>(model).stream
            assertNotNull(cloudStream.playbackId)
            model.checkpoint(6200)
            model.reload()
            assertEquals(6200L, cloud().progress)
            assertEquals(0L, cloudStore.positions.position(profile.positionKey("local", file)))
            model.addVersion()
            val pinned = await<Screen.Unified>(model) { !it.loading }
            assertEquals(Origin.CLOUD, pinned.browser.versions.single().source)
            model.playVersion()
            val cloudResume = await<Screen.Playing>(model)
            assertNotNull(cloudResume.stream.playbackId)
            assertEquals(6.2, cloudResume.stream.position.seconds, 0.001)
            model.reload()
            await<Screen.Unified>(model)
            repeat(2) { model.unifiedBack() }
            await<Screen.Home>(model)
            model.openAddons()
            assertTrue(await<Screen.Addons>(model) { !it.loading }.browser.rows.isEmpty())
            model.addonBack()
            await<Screen.Home>(model)
            assertEquals(TrackDefaults(), model.trackDefaults())
            model.trackPreferences.save(model.scope(pairedHome.member), accountTracks)
            assertEquals(accountTracks, model.trackDefaults())
            assertTrue(model.startPick())
            fixture("deny")
            var opened = false
            model.finishPick { opened = true; null }
            assertEquals(R.string.denied, await<Screen.Problem>(model).message)
            assertFalse(opened)
            model.reload()
            assertFalse(await<Screen.Home>(model).member.canImport)
            assertFalse(model.startPick())
            fixture("allow")
            model.reload()
            assertTrue(await<Screen.Home>(model).member.canImport)
            model.playlists()
            assertTrue(await<Screen.Playlists>(model).rows.isEmpty())
            checkChannelOrder(model, requireNotNull(store.client()))
            checkPortal(model, origin, store)
            checkRadio(model, origin, requireNotNull(store.client()))
            checkXtream(model, origin, store)
            model.publishPlaylist(PlaylistTarget("News"), "$origin/provider/playlist?token=test")
            val added = await<Screen.Playlists>(model).rows.single()
            assertTrue(added.linked && added.enabled)
            assertFalse(added.toString().contains("token="))
            model.publishPlaylist(PlaylistTarget("News", added), "$origin/provider/redirect")
            assertEquals(R.string.source_failed, await<Screen.Problem>(model).message)
            model.playlists()
            assertEquals(added, await<Screen.Playlists>(model).rows.single())
            model.publishPlaylist(PlaylistTarget("News", added))
            val refreshedList = await<Screen.Playlists>(model).rows.single()
            assertNotEquals(added.handle, refreshedList.handle)
            assertTrue(refreshedList.linked)
            model.scheduleRefresh(refreshedList, false, 6)
            val scheduled = await<Screen.Playlists>(model).rows.single()
            val due = scheduled.refresh.next
            assertEquals(6, scheduled.refresh.hours)
            val jobs = RefreshStore(app) { key }
            val scope = model.scope(await<Screen.Playlists>(model).member)
            fun plan() = requireNotNull(jobs.read("$scope:${scheduled.id}"))
            val freshStore = SessionStore(app, key)
            assertSame(store.client(), freshStore.client())
            val worker = RefreshWorker(app, freshStore, { key })
            fixture("deny")
            var downloaded = false
            RefreshWorker(app, freshStore, { key }) { _, _ -> downloaded = true }.run(due)
            assertFalse(downloaded)
            assertEquals(RefreshResult.DENIED, plan().playlist.result)
            fixture("allow")
            val partial = "#EXTM3U\n#EXTINF:30,New\nhttps://media.invalid/demo.mp4\nunsupported"
            RefreshWorker(app, freshStore, { key }) { _, consume -> partial.byteInputStream().use(consume) }
                .run(plan().playlist.next)
            assertEquals(RefreshResult.FAILED, plan().playlist.result)
            assertEquals(scheduled.revision, requireNotNull(store.client()).playlists().single().revision)
            val before = requireNotNull(store.restore()).token
            fixture("expire")
            worker.run(plan().playlist.next)
            assertNotEquals(before, requireNotNull(store.restore()).token)
            assertEquals(RefreshResult.UPDATED, plan().playlist.result)
            model.playlists()
            val automatic = await<Screen.Playlists>(model).rows.single()
            assertEquals(scheduled.revision + 1, automatic.revision)
            assertNotEquals(scheduled.handle, automatic.handle)
            assertTrue(automatic.linked)
            val guideUrl = "$origin/provider/guide?token=guide-secret"
            model.publishPlaylist(PlaylistTarget("News", automatic, guide = true, keepUnmatched = true), guideUrl)
            val attached = await<Screen.Playlists>(model).rows.single()
            assertNotNull(attached.guideRefresh)
            assertFalse(attached.toString().contains("guide-secret"))
            model.scheduleRefresh(attached, true, 12)
            val linkedGuide = await<Screen.Playlists>(model).rows.single()
            model.publishPlaylist(PlaylistTarget("News", linkedGuide, guide = true))
            val manual = await<Screen.Playlists>(model)
            assertEquals(ImportSummary(1, 0), manual.result)
            assertEquals(12, manual.rows.single().guideRefresh?.hours)
            assertEquals(6, manual.rows.single().refresh.hours)
            model.changePlaylist(manual.rows.single(), "Updated", false)
            val hidden = await<Screen.Playlists>(model).rows.single()
            assertEquals("Updated", hidden.name)
            assertTrue(hidden.linked && !hidden.enabled)
            model.changePlaylist(hidden, null, false)
            assertTrue(await<Screen.Playlists>(model).rows.isEmpty())
            assertTrue(jobs.plans().isEmpty())
            model.reload()
            assertNull(await<Screen.Home>(model).shelves.featured)
            assertTrue(model.startPick())
            model.finishPick { "#EXTM3U\n#EXT-X-TARGETDURATION:5".byteInputStream() }
            assertEquals(R.string.invalid_playlist, await<Screen.Problem>(model).message)
            model.reload()
            await<Screen.Home>(model)
            assertTrue(model.startPick())
            val playlist = buildString {
                appendLine("#EXTM3U")
                repeat(80) { appendLine("#" + "x".repeat(1024)) }
                appendLine("unsupported")
                repeat(53) {
                    appendLine("#EXTINF:30 group-title=\"Test\",Film $it")
                    appendLine("https://media.invalid/$it.webm")
                }
            }
            model.finishPick { playlist.byteInputStream() }
            assertEquals(ImportSummary(53, 1), await<Screen.Imported>(model).result)
            model.reload()
            val home = await<Screen.Home>(model)
            assertEquals(10, home.shelves.recent.size)
            assertEquals("Film 52", home.shelves.featured?.title)
            assertTrue(home.shelves.favorites.isEmpty())
            model.search("", "")
            val library = await<Screen.Library>(model)
            assertEquals(50, library.page.items.size)
            model.next(requireNotNull(library.page.next))
            assertEquals(3, await<Screen.Library>(model).page.items.size)
            assertTrue(model.previous())
            assertEquals(1, await<Screen.Library>(model).pageNumber)
            val original = requireNotNull(store.restore())
            assertNotNull(original.refresh)
            fixture("expire")
            model.reload()
            await<Screen.Library>(model)
            val rotated = requireNotNull(store.restore())
            assertTrue(original.token != rotated.token)
            assertTrue(original.refresh != rotated.refresh)
            val paired = Connect(rotated)
            assertEquals(401, assertThrows(ServerError::class.java) { Connect.pair(origin, code) }.status)
            assertEquals("viewer", paired.me().name)
            model.search("vod", "Film 51")
            val item = await<Screen.Library>(model).page.items.single()
            assertTrue(item.canResume)
            assertEquals(30, item.duration)
            model.favorite(item)
            assertTrue(await<Screen.Library>(model).page.items.single().favorite)
            assertEquals(item.id, paired.library(Filter("favorites")).items.single().id)
            model.home()
            assertEquals(item.copy(favorite = true), await<Screen.Home>(model).shelves.favorites.single())
            model.search("vod", "Film 51")
            await<Screen.Library>(model)
            fixture("playback-limit")
            assertEquals(1, paired.me().playbackLimit)
            // Leave Main paused until the server has reserved the slot. Stop before
            // the pending result can reach the player, as during an app switch.
            model.play(item)
            fun slots() = paired.devices().single { it.current }.activePlaybacks
            val deadline = System.nanoTime() + 5_000_000_000L
            while (slots() == 0 && System.nanoTime() < deadline) Thread.sleep(25)
            assertEquals(1, slots())
            assertEquals(Screen.OpeningPlayback, model.screen.value)
            model.stopPlayer()
            await<Screen.Library>(model) { slots() == 0 }
            model.play(item)
            val initial = await<Screen.Playing>(model)
            assertEquals("https://media.invalid/51.webm", initial.stream.url)
            assertEquals(1f, initial.speed)
            initial.speed = 1.5f
            model.checkpoint(8500)
            model.resume()
            val reopened = await<Screen.Playing>(model)
            assertEquals(1.5f, reopened.speed)
            val resumed = reopened.stream
            val saved = resumed.position
            assertEquals(8.5, saved.seconds, 0.001)
            val other = Connect.login(origin, "viewer", env.getValue("NUVORA_FIXTURE_PASSWORD"))
            val current = requireNotNull(resumed.playbackId)
            paired.renewPlayback(current)
            assertEquals(409, assertThrows(ServerError::class.java) { other.stream(item.id) }.status)
            model.releasePlayback(resumed)
            model.reload()
            await<Screen.Library>(model)
            val competing = other.stream(item.id)
            assertEquals(saved, competing.position)
            model.play(item)
            assertEquals(R.string.playback_limit, await<Screen.Problem>(model).message)
            other.releasePlayback(requireNotNull(competing.playbackId))
            model.play(item)
            assertEquals(1f, await<Screen.Playing>(model).speed)
            fixture("playback-expire")
            model.verifySession()
            assertEquals(R.string.playback_expired, await<Screen.Problem>(model).message)
            model.reload()
            await<Screen.Library>(model)
            assertEquals(409, assertThrows(ServerError::class.java) {
                paired.save(item.id, initial.stream.position)
            }.status)
            val reviewed = paired.home().ongoing.single()
            assertTrue(reviewed.canRestart)
            val latest = paired.save(item.id, saved.copy(seconds = 11.0))
            model.play(reviewed, restart = true)
            assertEquals(R.string.conflict, await<Screen.Problem>(model).message)
            model.reload()
            val refreshed = await<Screen.Library>(model).page.items.single()
            assertEquals(latest.seconds, refreshed.seconds, 0.001)
            model.play(refreshed, restart = true)
            val restarting = await<Screen.Playing>(model)
            assertTrue(restarting.restart)
            assertEquals(latest, restarting.stream.position)
            model.checkpoint(0)
            model.reload()
            assertFalse(await<Screen.Library>(model).page.items.single().canRestart)
            assertTrue(paired.home().ongoing.isEmpty())
            assertEquals("dark", paired.me().defaultTheme)
            assertEquals("light", paired.setTheme("light").preferredTheme)
            assertEquals("dark", paired.setTheme(null).theme)
            assertNull(other.me().preferredTheme)
            assertEquals("oled", paired.setTheme("oled").theme)
            assertEquals("oled", other.me().theme)
            fixture("limit")
            assertEquals(1, paired.me().deviceLimit)
            fixture("unlimited")
            assertNull(paired.me().deviceLimit)
            assertFalse(paired.me().supportsDeviceTheme)
            assertEquals("light", paired.setTheme("light").theme)
            assertEquals("light", other.me().theme)
            assertNull(other.me().deviceTheme)
            fixture("lock")
            assertTrue(paired.me().managed)
            assertEquals("dark", paired.me().theme)
            assertEquals("dark", other.me().theme)
            assertEquals(403, assertThrows(ServerError::class.java) {
                paired.setTheme(null)
            }.status)
            fixture("release")
            assertEquals("light", paired.me().theme)
            assertEquals("light", other.me().theme)
            val remote = other.stream(item.id)
            model.devices()
            val deviceList = await<Screen.Devices>(model)
            assertEquals(1, deviceList.rows.count { it.current })
            val target = deviceList.rows.single { it.activePlaybacks > 0 }
            model.renameDevice(target, "Küche TV")
            val named = await<Screen.Devices>(model)
            assertEquals(R.string.name_saved, named.notice)
            assertEquals(target.id, named.focusId)
            assertEquals("Küche TV", other.devices().single { it.current }.name)
            model.renameDevice(named.rows.single { it.id == target.id }, null)
            val cleared = await<Screen.Devices>(model)
            assertEquals(R.string.name_cleared, cleared.notice)
            assertNull(other.devices().single { it.current }.name)
            val old = cleared.rows.single { it.id == target.id }
            assertFalse(old.current)
            other.releasePlayback(requireNotNull(remote.playbackId))
            val replacement = other.stream(item.id)
            model.changeDevice(old, DeviceAction.STOP)
            val updated = await<Screen.Devices>(model)
            assertEquals(R.string.devices_changed, updated.notice)
            assertEquals(old.id, updated.focusId)
            other.renewPlayback(requireNotNull(replacement.playbackId))
            model.changeDevice(updated.rows.single { it.id == old.id }, DeviceAction.STOP)
            val stopped = await<Screen.Devices>(model)
            assertEquals(R.string.slots_released, stopped.notice)
            assertTrue(stopped.rows.all { it.activePlaybacks == 0 })
            assertEquals(404, assertThrows(ServerError::class.java) {
                other.renewPlayback(requireNotNull(replacement.playbackId))
            }.status)
            assertEquals("viewer", other.me().name)
            model.changeDevice(stopped.rows.single { it.id == old.id }, DeviceAction.REVOKE)
            val signedOut = await<Screen.Devices>(model)
            assertEquals(R.string.device_revoked, signedOut.notice)
            assertFalse(signedOut.rows.any { it.id == old.id })
            model.issueCode()
            val first = await<Screen.Pairing>(model)
            assertTrue(paired.remaining(first.code) in 1..120)
            model.issueCode()
            val next = await<Screen.Pairing>(model)
            assertEquals(0, paired.remaining(first.code))
            assertFalse(paired.cancelCode(first.code))
            assertTrue(paired.remaining(next.code) > 0)
            model.cancelCode()
            assertEquals(R.string.code_cancelled, await<Screen.Devices>(model).notice)
            assertEquals(401, assertThrows(ServerError::class.java) { Connect.pair(origin, next.code) }.status)

            model.issueCode()
            val abandoned = await<Screen.Pairing>(model)
            model.hideCode()
            assertEquals(R.string.code_hidden, await<Screen.Devices>(model).notice)
            model.issueCode()
            val expired = await<Screen.Pairing>(model)
            assertEquals(0, paired.remaining(abandoned.code))
            fixture("pair-expire")
            model.verifySession()
            assertEquals(R.string.code_inactive, await<Screen.Devices>(model).notice)
            assertEquals(401, assertThrows(ServerError::class.java) { Connect.pair(origin, expired.code) }.status)

            model.issueCode()
            val valid = await<Screen.Pairing>(model)
            fixture("limit")
            assertEquals(409, assertThrows(ServerError::class.java) { Connect.pair(origin, valid.code) }.status)
            assertTrue(paired.remaining(valid.code) > 0)
            fixture("unlimited")
            assertEquals(401, assertThrows(ServerError::class.java) {
                Connect.pair(origin, valid.code, username = "other")
            }.status)
            val linked = Connect.pair(origin, valid.code, username = "viewer")
            assertEquals("viewer", linked.me().name)
            model.verifySession()
            assertEquals(R.string.code_inactive, await<Screen.Devices>(model).notice)
            assertEquals(401, assertThrows(ServerError::class.java) { Connect.pair(origin, valid.code) }.status)
            linked.logout()
            model.issueCode()
            model.hideCode()
            model.devices()
            assertEquals(1, await<Screen.Devices>(model).rows.count { it.current })
            model.reload()
            assertEquals(item.id, await<Screen.Library>(model).page.items.single().id)
            assertEquals(401, assertThrows(ServerError::class.java) { other.me() }.status)
            model.devices()
            await<Screen.Devices>(model)
            checkPairingLifecycle(model)
            fixture("expire")
            val restored = LibraryModel(app, SessionStore(app, key))
            assertEquals("light", await<Screen.Home>(restored).member.theme)
            assertEquals(accountTracks, restored.trackDefaults())
            assertTrue(rotated.refresh != requireNotNull(store.restore()).refresh)
            fixture("offline")
            val cached = restored.screen.value
            restored.verifySession()
            assertSame(cached, await<Screen.Home>(restored) { !restored.checking })
            assertNotNull(store.restore())
            restored.direct("https://media.invalid/example.webm")
            assertSame(cached, restored.screen.value)
            assertEquals(accountTracks, restored.trackDefaults())
            fixture("offline")
            restored.reload()
            assertEquals(pairedHome.member.profileId,await<Screen.Home>(restored).member.profileId)
            restored.reload()
            await<Screen.Home>(restored)
            restored.play(item)
            val player=await<Screen.Playing>(restored)
            fixture("offline-renewal")
            restored.verifySession()
            assertSame(player,await<Screen.Playing>(restored){!restored.checking})
            shadowOf(Looper.getMainLooper()).idleFor(44,java.util.concurrent.TimeUnit.SECONDS)
            assertSame(player,restored.screen.value)
            shadowOf(Looper.getMainLooper()).idleFor(2,java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(R.string.playback_expired,await<Screen.Problem>(restored).message)
            restored.reload()
            await<Screen.Home>(restored)
            restored.play(item)
            await<Screen.Playing>(restored)
            fixture("revoke")
            restored.verifySession()
            assertEquals(R.string.expired, await<Screen.Welcome>(restored).message)
            assertEquals(standaloneTracks, restored.trackDefaults())
            assertNull(store.restore())
            assertEquals(401, assertThrows(ServerError::class.java) { paired.stream(item.id) }.status)
            val login = Connect.login(origin, "viewer", env.getValue("NUVORA_FIXTURE_PASSWORD"), id, staySignedIn = true)
            val extended = login.devices().single { it.current }
            assertEquals(30L, java.time.Duration.between(java.time.Instant.parse(extended.started),
                java.time.Instant.parse(extended.expires)).toDays())
            assertEquals("light", login.me().theme)
            assertEquals("dark", login.setTheme(null).theme)
            val brokenStore = Connect(login.session) { throw java.io.IOException() }
            fixture("expire")
            assertThrows(SessionStorageError::class.java) { brokenStore.me() }
            assertEquals(401, assertThrows(ServerError::class.java) { login.me() }.status)

            checkOtherDevices(restored, origin, store)
            assertEquals(accountTracks, restored.trackDefaults())
        }
    }
}

internal fun withFixtureCertificate(test: () -> Unit) {
    val env = System.getenv()
    val certificate = File(env.getValue("NUVORA_FIXTURE_CERT")).inputStream().use {
        CertificateFactory.getInstance("X.509").generateCertificate(it)
    }
    val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        setCertificateEntry("fixture", certificate)
    }
    val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    managers.init(trust)
    val original = HttpsURLConnection.getDefaultSSLSocketFactory()
    val tls = SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }
    HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
    try {
        test()
    } finally {
        HttpsURLConnection.setDefaultSSLSocketFactory(original)
    }
}
