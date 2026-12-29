package com.fenyx.jtv.data

import com.fenyx.jtv.data.OttLogins.MAIN
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OttLoginsTest {
    private val auth = JioApiClient.AuthData("sso-secret", "token-secret", "c", "u", "d", "x", "refresh-secret")
    private fun service(id: String, name: String = id) = OttProvider("e$id", id, name, null)
    private fun login(id: String, vararg services: String, expired: Boolean = false) =
        OttLogin(id, "9$id", auth, services.map { service(it) }, expired = expired)
    private val denied = OttResult.Failure(OttError.SubscriptionDenied("no", 403))

    @Test
    fun `automatic uses the logins whose plan has the service, the main one first`() {
        val s = OttLogins.State(listOf(login("a", "sony"), login("b", "zee", "sony"), login("c", "sony", expired = true)))
        assertEquals(listOf(MAIN, "a", "b"), OttLogins.order(s, "SONY", onMain = true, last = null))
        assertEquals(listOf("b"), OttLogins.order(s, "zee", onMain = false, last = null))
        assertEquals(listOf(MAIN), OttLogins.order(s, "sun", onMain = false, last = null))
    }

    @Test
    fun `the login that last played it goes first`() {
        val s = OttLogins.State(listOf(login("a", "sony"), login("b", "sony")))
        assertEquals(listOf("b", MAIN, "a"), OttLogins.order(s, "sony", onMain = true, last = "b"))
        assertEquals(listOf(MAIN, "a", "b"), OttLogins.order(s, "sony", onMain = true, last = "gone"))
    }

    @Test
    fun `a chosen login is the only one used, until it is removed`() {
        val s = OttLogins.State(listOf(login("a"), login("b", "sony")), mapOf("sony" to "a", "zee" to "removed"))
        assertEquals(listOf("a"), OttLogins.order(s, "Sony", onMain = true, last = "b"))
        assertEquals(listOf(MAIN), OttLogins.order(s, "zee", onMain = true, last = null))
    }

    @Test
    fun `only a missing plan or a lost sign-in moves on to the next login`() = runBlocking {
        val asked = ArrayList<String>()
        val ok = OttLogins.playWithLogins(listOf(MAIN, "a", "b"), "p1") { asked += it; if (it == "a") OttResult.Success("played") else denied }
        assertEquals(OttResult.Success("played"), ok)
        assertEquals(listOf(MAIN, "a"), asked)

        asked.clear()
        val broken = OttResult.Failure(OttError.NetworkFailure("down"))
        assertEquals(broken, OttLogins.playWithLogins<String>(listOf(MAIN, "a"), "p2") { asked += it; broken })
        assertEquals(listOf(MAIN), asked)
        assertEquals(denied, OttLogins.playWithLogins<String>(listOf(MAIN, "a"), "p3") { denied })
    }

    @Test
    fun `other logins only add services the main one lacks`() {
        val all = OttLogins.merge(listOf(service("fan")), listOf(login("a", "FAN", "sony"), login("b", "sony", "zee"), login("c", "sun", expired = true)))
        assertEquals(listOf("fan", "sony", "zee"), all.map { it.contentProviderId })
    }

    @Test
    fun `a login never shows its tokens as text`() {
        assertFalse(login("a").toString().contains("secret"))
        assertEquals("m9876543210", OttLogins.idOf("+91 98765 43210"))
    }

    @Test
    fun `free services are named, single and playable by anyone`() {
        assertEquals(FreeOtt.services.size, FreeOtt.services.map { it.id }.distinct().size)
        assertEquals(FreeOtt.services.size, FreeOtt.services.map { it.name }.distinct().size)
        assertTrue(FreeOtt.providers.all { it.isFree && it.isBrowsable && FreeOtt.languageOf(it.contentProviderId) != null })
        assertFalse(FreeOtt.isFree("200169"))
    }

    @Test
    fun `codes in titles become the signs they stand for`() {
        assertEquals("Rock 'n' Roll & \"More\"", OttRepository.plainText("Rock &apos;n&#39; Roll &amp; &quot;More&#x22;"))
        assertEquals("AT&T &unknown; &#0;", OttRepository.plainText("AT&T &unknown; &#0;"))
    }

    @Test
    fun `logins come back from storage as they were`() {
        val one = OttLogin(OttLogins.idOf("9876543210"), "9876543210", auth, listOf(service("200200", "SonyLIV").copy(entitlementStatus = OttEntitlementStatus.CONFIRMED_ACTIVE)), checkedAt = 1_798_000_000_000, expired = true)
        assertEquals(listOf(one), OttLogins.parseLogins(OttLogins.write(listOf(one))))
        assertEquals(emptyList<OttLogin>(), OttLogins.parseLogins("not json"))
        assertEquals(mapOf("200200" to "m9876543210"), OttLogins.parseChoices("""{"200200":"m9876543210","x":""}"""))
        assertEquals(emptyMap<String, String>(), OttLogins.parseChoices(null))
    }

    @Test
    fun `another login's services are read with its own tokens, the directory with the main one`() = runBlocking {
        OttRepository.clearAccountCache()
        fun who(token: String) = object : OttRepository.AuthCoordinator {
            override suspend fun currentAuth() = auth.copy(authToken = token, crmid = token)
            override suspend fun refreshAuth(failedToken: String?) = null
        }
        val asked = ArrayList<String>()
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                asked += url.substringBefore('?').substringAfterLast('/') + ":" + (if (headers.values.any { it == "second" }) "second" else "main")
                return OttRepository.HttpResponse(200, when {
                    "userservice" in url -> """{"PackageInfo":[{"planid":"1","isactive":true,"packageDetail":{"package_id":"p","package_name":"Pack","providers":[{"id":"Z1","provider":"SonyLIV","name":"SonyLIV"}]}}]}"""
                    "cnf/provider" in url -> """{"data":{"provider":[{"providerId":"200200","provider":"SonyLIV"}]}}"""
                    else -> "{}"
                })
            }
        }
        val r = OttRepository.servicesOf(who("second"), who("main"), transport)
        assertEquals(listOf("200200"), (r as OttResult.Success).data.map { it.contentProviderId })
        assertEquals(listOf("plans:second", "get:second", "provider:main"), asked)
        OttRepository.clearAccountCache()
    }

    @Test
    fun `Jio's stand-in picture counts as none`() {
        assertEquals(null, OttRepository.normalizeImageUrl("metadata/119b60d39e71be3757f102ed93370edd.jpg?width=216&optimize=low&format=jpg"))
        assertTrue(OttRepository.normalizeImageUrl("metadata/abc.jpg")!!.contains("metadata/abc.jpg"))
    }
}
