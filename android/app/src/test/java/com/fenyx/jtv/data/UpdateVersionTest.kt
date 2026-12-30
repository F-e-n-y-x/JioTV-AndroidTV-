package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateVersionTest {
    private fun newer(remote: String, current: String) = AppUpdateManager.isNewerVersion(remote, current)
    private fun release(tag: String, apk: Boolean = true, draft: Boolean = false) = org.json.JSONObject().put("tag_name", tag).put("draft", draft)
        .put("assets", org.json.JSONArray().apply { if (apk) put(org.json.JSONObject().put("name", "JTV.apk")) })
    private fun newest(vararg r: org.json.JSONObject) = AppUpdateManager.newestRelease(org.json.JSONArray(r.toList()))?.getString("tag_name")

    @Test fun readsReleaseTags() {
        assertEquals("2.0-beta.44", AppUpdateManager.releaseVersion("v2.0-beta.44"))
        assertEquals("3.0-beta.1", AppUpdateManager.releaseVersion("beta-v3.0-beta.1"))
        assertEquals("3.0", AppUpdateManager.releaseVersion("v3.0"))
        assertNull(AppUpdateManager.releaseVersion("lite-v0.1.0"))
    }

    /** What apps up to 2.0-beta.43 do with a tag: drop a leading v, then compare. They must not move to a 3.0 beta. */
    @Test fun olderAppsIgnoreThe3Betas() {
        assertFalse(newer("beta-v3.0-beta.1".removePrefix("v"), "2.0-beta.43"))
        assertFalse(newer("beta-v3.0-beta.1".removePrefix("v"), "2.0-beta.31"))
        assertTrue(newer("v2.0-beta.44".removePrefix("v"), "2.0-beta.43"))
        assertTrue(newer("v3.0".removePrefix("v"), "2.0-beta.43"))
    }

    @Test fun betaTakesTheNewestOfBoth() {
        assertEquals("beta-v3.0-beta.2", newest(release("v2.0-beta.45"), release("beta-v3.0-beta.2"), release("beta-v3.0-beta.1"), release("lite-v9.0")))
        assertEquals("v3.0", newest(release("beta-v3.0-beta.9"), release("v3.0")))
        assertEquals("v2.0-beta.45", newest(release("beta-v3.0-beta.2", apk = false), release("beta-v3.0-beta.3", draft = true), release("v2.0-beta.45")))
        assertNull(newest())
    }

    @Test fun onlyThe3BetasStartOnBeta() {
        assertTrue(AppUpdateManager.betaByDefault("3.0-beta.1"))
        assertFalse(AppUpdateManager.betaByDefault("3.0"))
        assertFalse(AppUpdateManager.betaByDefault("2.0-beta.44"))
    }


    @Test fun stableUsersNeverDowngradeFromBeta() = assertFalse(newer("1.5.7", "2.0-beta"))
    @Test fun stableOfSameLineBeatsBeta() = assertTrue(newer("2.0.0", "2.0-beta"))
    @Test fun laterBetaBeatsEarlierBeta() = assertTrue(newer("2.0-beta.2", "2.0-beta"))
    @Test fun betaIsNotNewerThanItsStable() = assertFalse(newer("2.0-beta.3", "2.0"))
    @Test fun betaSuffixDoesNotLookLikePatch() = assertFalse(newer("2.0-beta.2", "2.0.1"))
    @Test fun normalStableBumps() = assertTrue(newer("1.5.8", "1.5.7"))
}
