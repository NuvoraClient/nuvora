package dev.nuvora.player

import javax.crypto.KeyGenerator
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class ArchiveTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val key=KeyGenerator.getInstance("AES").generateKey()
    @Test fun archiveAndVaultHaveIndependentPurposesAndRejectWrongPassphraseOrDamage() {
        val pass="fixture passphrase"
        val file=PortableArchive.derive(pass).encrypt(JSONObject().put("version",1).put("content","example"))
        val archive=PortableArchive.derive(pass,file)
        assertEquals("example",archive.decrypt(file).getString("content"))
        assertThrows(Exception::class.java){PortableArchive.derive(pass+"!",file).decrypt(file)}
        assertThrows(Exception::class.java){PortableArchive.derive(pass,file,PortableArchive.VAULT)}
        assertThrows(Exception::class.java){archive.decrypt(file.take(60)+"ABCD"+file.drop(64))}
    }

    @Test fun recoveryExcludesMediaAndReattachesActivityAfterReimport() {
        val url="https://test.invalid/private/channel.mp4"
        val tables=LocalLibrary(app){key}.use { local ->
            local.publish(PlaylistTarget("Movies"),"#EXTINF:300,Movie\n$url".byteInputStream(),{},{})
            val id=local.library(Filter()).items.single().id
            local.favorite(id,true)
            local.save(id,Position(15.0,0))
            val header=JSONObject().put("version",2).put("kind","offline")
            val parts=setOf("Settings","Activity")
            val public=local.backupPayload(header,parts){}
            assertFalse(public.decodeToString().contains("private"))
            val archive=PortableArchive.fromKey(ByteArray(48))
            val size=archive.encrypt(public).length
            assertArrayEquals(public,local.backupPayload(header,parts,size){})
            assertThrows(IllegalArgumentException::class.java) { local.backupPayload(header,parts,size-1){} }
            assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                local.backupPayload(header,parts){throw kotlinx.coroutines.CancellationException()}
            }
            val file=archive.encrypt(local.backupPayload(header,parts){})
            assertFalse(public.decodeToString().contains("Movie"))
            archive.decrypt(file).getJSONArray("personal")
        }
        app.deleteDatabase("standalone.db")
        val fresh=KeyGenerator.getInstance("AES").generateKey()
        LocalLibrary(app){fresh}.use { local ->
            local.restorePersonal(tables,setOf("Activity"),true)
            assertTrue(local.playlists().isEmpty())
        }
        LocalLibrary(app){fresh}.use { local ->
            local.publish(PlaylistTarget("Movies"),"#EXTINF:300,Movie\n$url".byteInputStream(),{},{})
            val movie=local.library(Filter()).items.single()
            assertTrue(movie.favorite)
            assertEquals(15.0,movie.seconds,0.0)
            assertEquals(url,local.stream(movie.id).url)
            local.restorePersonal(tables,setOf("Activity"),true)
            assertEquals(url,local.stream(movie.id).url)
        }
    }

    @Test fun olderFilesOnlySupplyPersonalChanges() {
        val raw="""{"media":[{"id":1,"title":"One","address":"private","fingerprint":"a","favorite":0,"seconds":0,"watched":0},{"id":2,"title":"Two","address":"secret","fingerprint":"b","favorite":1,"seconds":16,"watched":10}],"playlists":[{"name":"Library"}],"completed":[{"media":2}]}"""
        val records=legacyPersonal(JSONObject(raw))
        assertEquals(1,records.length())
        assertEquals(1,records.getJSONObject(0).getInt("completed"))
        assertFalse(records.toString().contains("address"))
        assertFalse(records.toString().contains("title"))
    }

    @Test fun restoringActivityIncludesEarlierEpisodesAfterRemovingTheResumeCard() {
        UnifiedStore(app){key}.use { db ->
            val local=db.library("local")
            val show=Film("tt1234567","Fixture",true)
            fun play(number:Int)=CatalogPlay(show,Installment("video:$number",1,number,"Episode","","","",null))
            local.progress(ContinueItem(play(1),0,0,100),true)
            local.progress(ContinueItem(play(2),22,0,100))
            val items=local.savedEpisodes()
            local.clearProgress()
            assertTrue(local.episodeProgress(show).isEmpty())
            local.loadEpisodes(items)
            assertEquals(mapOf("video:1" to 1f,"video:2" to 0.22f),local.episodeProgress(show))
            assertThrows(IllegalArgumentException::class.java){ db.library("managed").loadEpisodes(items) }
        }
    }

    @Test fun localSavedListsNeverContainManagedPicks() {
        UnifiedStore(app){key}.use { db ->
            val local=db.library("local")
            local.discover.set(Card(VideoKind.MOVIE,"tt1234567","Fixture"),WATCHLIST,true)
            val account=db.library("managed")
            account.discover.set(Card(VideoKind.MOVIE,"tt1234568","Private"),WATCHLIST,true)
            val items=local.savedLists()
            assertFalse(items.toString().contains("Private"))
            assertThrows(IllegalArgumentException::class.java){account.savedLists()}
            local.loadLists(items)
            assertEquals(1,local.discover.picks(WATCHLIST,0).size)
        }
    }
}
