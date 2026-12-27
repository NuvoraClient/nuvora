package dev.nuvora.player

import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import java.security.KeyPairGenerator
import java.security.Signature
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class UpdateCatalogTest {
    private val stable=AndroidRelease("0.2.0",5,4,24,"0".repeat(64),42,"Test")
    private val beta=stable.copy(version="0.2.1-beta.1",build=6)
    private val rules=ClientRules(4,setOf(4))

    @Test fun clientSelectsHighestCompatibleBuildAndHonorsChannelAndSdk() {
        val list=UpdateCatalog(1,listOf(beta,stable,beta.copy(build=7,protocol=5),beta.copy(build=8,minSdk=35)))
        assertEquals(beta,list.latest(rules,30,true))
        assertEquals(stable,list.latest(rules,30,false))
        assertEquals(7,list.latest(null,30,true)?.build)
        assertEquals(8,list.latest(rules,35,true)?.build)
        assertNull(list.latest(ClientRules(9,setOf(4)),35,true))
        assertFalse(rules.accepts(3,4))
        assertFalse(rules.accepts(6,5))
        assertNull(ClientRules.read(JSONObject()))
        assertEquals(rules,ClientRules.read(JSONObject("""{"clients":{"android":{"minimumBuild":4,"supportedProtocols":[4]}}}""")))
    }

    @Test fun signedCatalogRejectsReplayTamperingAndEvenSignedArbitraryUrls() {
        fun encode(bytes:ByteArray)=Base64.encodeToString(bytes,Base64.NO_WRAP)
        val pair=KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val publicKey=encode(pair.public.encoded)
        fun signed(url:String):JSONObject {
            val row=JSONObject().put("version",stable.version).put("build",5).put("requiredProtocol",4)
                .put("minimumAndroidApi",24).put("size",42).put("sha256",stable.sha256).put("notes","Test").put("url",url)
            val bytes=JSONObject().put("schema",1).put("revision",2).put("releases",JSONArray().put(row)).toString().toByteArray()
            val signature=Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(bytes) }.sign()
            return JSONObject().put("payload",encode(bytes)).put("signature",encode(signature))
        }
        val good=signed(stable.url)
        assertEquals(stable,UpdateCatalog.verify(good.toString(),publicKey,2).releases.single())
        assertThrows(Exception::class.java){UpdateCatalog.verify(good.toString(),publicKey,3)}
        assertThrows(Exception::class.java){UpdateCatalog.verify(signed("https://example.invalid").toString(),publicKey,1)}
        assertThrows(Exception::class.java){UpdateCatalog.verify(good.put("payload","e30=").toString(),publicKey,1)}
    }

    @Test fun apkMustMatchBothSignedSizeAndDigest() {
        val release = stable.copy(size = 3, sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        fun download(value: String) = runBlocking {
            val out = ByteArrayOutputStream()
            var progress = 0
            copyVerifiedApk(release, value.byteInputStream(), out) { progress = it }
            assertEquals(100, progress)
            assertEquals(value, out.toString("UTF-8"))
        }
        download("abc")
        for (bad in listOf("ab", "abcd", "abd"))
            assertThrows(IllegalArgumentException::class.java) { download(bad) }
    }

    @Test fun reportUsesInstalledBuildAndDoesNotClaimAReleaseBeforeChecking() {
        val installed = versionReport()
        assertEquals(clientHeader, "android/${installed.getInt("build")}/${installed.getInt("protocol")}")
        assertTrue(installed.isNull("latest"))
        assertTrue(installed.isNull("checkedAt"))
        assertEquals("unknown", installed.getString("result"))
        val report = versionReport(beta, 123, "checked")
        assertEquals(beta.build, report.getJSONObject("latest").getInt("build"))
        assertEquals(123, report.getInt("checkedAt"))
    }
}
