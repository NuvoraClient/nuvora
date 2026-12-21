package dev.nuvora.player

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ManagedProvidersTest {
    @Test fun managedFormsExposeOnlyApplicableCredentialsAndControls() {
        val providers = managedProviders.associateBy { it.kind }
        assertEquals(17, providers.size)
        assertEquals(managedProviders.size, providers.size)
        assertEquals(setOf("metadata", "omdb", "imdb", "tvdb", "fanart"),
            providers.filterValues { it.metadata && !it.indexed }.keys)
        assertEquals(setOf("m3u", "xtream", "stalker"), providers.filterValues { it.live }.keys)
        val inputs = mapOf("url" to "https://server.example", "username" to "viewer", "password" to " secret ",
            "key" to "test-token", "pin" to "321", "guide" to "https://server.example/feed", "mac" to "02:22:33:44:55:66")
        for (provider in providers.values) for (setup in provider.setups) {
            if (setup.linkPlex) {
                assertTrue(setup.fields.isEmpty())
                assertTrue(runCatching { setup.endpoint(inputs) }.isFailure)
            } else {
                val data = setup.endpoint(inputs)
                assertEquals(setup.fields.map { it.name }.toSet() + "url", data.keys().asSequence().toSet())
                assertTrue(setup.fields.filter { it.name in setOf("password","key","mac","pin") }.all { it.secret })
            }
        }
        for (kind in listOf("jellyfin", "emby")) {
            val setups = providers.getValue(kind).setups
            assertEquals(" secret ", setups.first().endpoint(inputs).getString("password"))
            assertFalse(setups.first().endpoint(inputs).has("key"))
            assertFalse(setups.last().endpoint(inputs).has("password"))
            assertTrue(runCatching { setups.first().endpoint(inputs - "password") }.isFailure)
            assertEquals("http://local",setups.first().endpoint(inputs + ("url" to "http://local")).getString("url"))
            assertTrue(runCatching { setups.first().endpoint(inputs + ("url" to "ftp://local")) }.isFailure)
        }
        assertTrue(providers.getValue("plex").setups.first().linkPlex)
        for ((kind, origin) in mapOf("alldebrid" to "https://api.alldebrid.com",
            "premiumize" to "https://www.premiumize.me", "torbox" to "https://api.torbox.app",
            "omdb" to "https://www.omdbapi.com", "tvdb" to "https://api4.thetvdb.com",
            "fanart" to "https://webservice.fanart.tv")) {
            val setup = providers.getValue(kind).setups.single()
            assertEquals(origin, setup.endpoint(mapOf("key" to "token")).getString("url"))
        }
    }

    @Test fun offlineOmdbUsesOnlyAnExactMovieOrEpisodeId() {
        val row = JSONObject().put("Response","True").put("imdbID","tt1234567").put("Type","episode")
            .put("Title","Pilot").put("Plot","A new beginning").put("Poster","https://m.media-amazon.com/p.jpg")
        val provider = MetadataProviders(JSONObject().put("omdb","k+1")) {
            assertEquals("https://www.omdbapi.com",it.origin)
            assertEquals("/?i=tt1234567&plot=full&apikey=k%2B1",it.path)
            row
        }
        val details = provider.lookup("tt1234567",true)
        assertEquals("Pilot",details.title)
        assertEquals("OMDb",details.credit)
        assertEquals(row.getString("Poster"),details.images.single())
        assertTrue(runCatching { provider.lookup("tt1234567",false) }.isFailure)
        row.put("imdbID","tt1234568")
        assertTrue(runCatching { provider.lookup("tt1234567",true) }.isFailure)
    }

    @Test fun detailsWorkWithoutTmdbAndKeepFallbacksForMissingOrUntrustedArt() {
        val film = Film("tt1234567", "Original", false, poster = "original.jpg", description = "Summary")
        assertEquals(film, film.withManagedDetails(JSONObject()))
        val data = JSONObject().put("logo","https://assets.fanart.tv/films/logo.png")
            .put("poster","https://other.invalid/img").put("rating","7.2").put("year",2023)
        val enriched = film.withManagedDetails(data)
        assertEquals("original.jpg", enriched.poster)
        assertEquals("Summary",enriched.description)
        assertEquals("7.2",enriched.rating)
        assertNull(enriched.tmdb)
        assertEquals(data.getString("logo"),enriched.logo)
        data.put("poster_path","/valid.jpg").put("id",123)
        assertEquals("https://image.tmdb.org/t/p/w780/valid.jpg", film.withManagedDetails(data).poster)
    }
}
