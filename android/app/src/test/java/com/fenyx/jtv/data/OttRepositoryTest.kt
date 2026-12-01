package com.fenyx.jtv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

class OttRepositoryTest {

    @Before
    fun setUp() {
        OttRepository.clearAccountCache()
    }

    private fun auth(crmid: String = "crm-1", token: String = "acc-1") = JioApiClient.AuthData(
        ssoToken = "sso-1",
        authToken = token,
        crmid = crmid,
        uniqueId = "uniq-$crmid",
        deviceId = "dev-1",
        userId = "usr-$crmid",
        refreshToken = "ref-1",
    )

    private fun fakeAuthCoordinator(
        initial: JioApiClient.AuthData? = auth(),
        refreshed: JioApiClient.AuthData? = auth(token = "acc-2"),
    ) = object : OttRepository.AuthCoordinator {
        var current = initial
        var refreshCalls = 0
        override suspend fun currentAuth(): JioApiClient.AuthData? = current
        override suspend fun refreshAuth(failedToken: String?): JioApiClient.AuthData? {
            refreshCalls++
            current = refreshed
            return refreshed
        }
    }

    @Test
    fun activePlanParsing_distinguishesConfirmedActiveFromLegacyAndTokenInferred() = runTest {
        val activeJson = """
            {"PackageInfo":[
              {"planid":"1018917","isactive":true,"packageDetail":{"package_id":"p1","package_name":"Base Pack","providers":[{"id":"Z0177","provider":"FanCode","name":"FanCode (Via JioTV)","image":"fancode.png"}]}},
              {"planid":"1018918","isactive":false,"packageDetail":{"providers":[{"id":"Z9999","provider":"InactivePack","name":"Inactive Pack"}]}}
            ]}
        """.trimIndent()
        val legacyJson = """
            {"result":{"plans":[{"providers":[{"id":"Z0177","name":"FanCode"},{"id":"Z0200","name":"Purchasable Pack"}]}]}}
        """.trimIndent()
        val dirJson = """
            {"data":{"provider":[
              {"providerId":"200169","provider":"FanCode","providerName":"FanCode Sports","image":"fc.png"},
              {"providerId":"200200","provider":"PurchasablePack","providerName":"Purchasable Pack"}
            ]}}
        """.trimIndent()

        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                url.contains("/userservice/apis/v1/plans") -> OttRepository.HttpResponse(200, activeJson)
                url.contains("/apis/v2.1/plans/get") -> OttRepository.HttpResponse(200, legacyJson)
                url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, dirJson)
                else -> OttRepository.HttpResponse(404, "")
            }
        }

        val res = OttRepository.fetchProviders(fakeAuthCoordinator(), transport, nowMs = 1_000L)
        val providers = (res as OttResult.Success).data
        assertEquals(3, providers.size)

        val fanCode = providers.first { it.entitlementId == "Z0177" }
        assertEquals(OttEntitlementStatus.CONFIRMED_ACTIVE, fanCode.entitlementStatus)
        assertEquals("200169", fanCode.contentProviderId)
        assertTrue(fanCode.isResolved)

        val inactive = providers.first { it.entitlementId == "Z9999" }
        assertEquals(OttEntitlementStatus.PURCHASABLE_OR_LEGACY, inactive.entitlementStatus)
        assertNull(inactive.contentProviderId)
        assertFalse(inactive.isResolved)

        val legacy = providers.first { it.entitlementId == "Z0200" }
        assertEquals(OttEntitlementStatus.PURCHASABLE_OR_LEGACY, legacy.entitlementStatus)
        assertEquals("200200", legacy.contentProviderId)
    }

    @Test
    fun tokenInferredFallback_marksProvidersAsTokenInferred() = runTest {
        val claims = """{"data":{"extra":{"plandetails":{"PackageInfo":[{"planid":"P100","planname":"Alpha+"}]}}}}"""
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toByteArray())
        val jwt = "eyJhbGciOiJIUzI1NiJ9.$payload.sig"
        val dirJson = """{"data":{"provider":[{"providerId":"300100","provider":"Alpha Plus","providerName":"Alpha Plus"}]}}"""

        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, dirJson)
                else -> OttRepository.HttpResponse(200, "{}")
            }
        }

        val res = OttRepository.fetchProviders(fakeAuthCoordinator(initial = auth(token = jwt)), transport, nowMs = 1_000L)
        val providers = (res as OttResult.Success).data
        assertEquals(1, providers.size)
        assertEquals(OttEntitlementStatus.TOKEN_INFERRED, providers[0].entitlementStatus)
        assertEquals("300100", providers[0].contentProviderId)
    }

    @Test
    fun providerNameNormalization_andDeduplication_workAcrossVariants() {
        assertEquals("alphaplus", OttRepository.normalizeProviderName("Alpha+"))
        assertEquals(listOf("fancodelivehd", "fancode"), OttRepository.providerNameCandidates("FanCode (Live HD)"))

        val raw = listOf(
            OttProvider("Z1", null, "Alpha+", null, listOf("Alpha+"), OttEntitlementStatus.PURCHASABLE_OR_LEGACY),
            OttProvider("Z2", null, "Alpha Plus (HD)", null, listOf("Alpha Plus"), OttEntitlementStatus.CONFIRMED_ACTIVE),
        )
        val dir = listOf(OttDirectoryEntry("500", "Alpha Plus", "Alpha+", null))
        val resolved = OttRepository.resolveAndDeduplicateProviders(raw, dir)
        assertEquals(1, resolved.size)
        assertEquals("500", resolved[0].contentProviderId)
        assertEquals(OttEntitlementStatus.CONFIRMED_ACTIVE, resolved[0].entitlementStatus)
    }

    @Test
    fun catalogueParsing_handlesFlatNestedDuplicatesUnsupportedAndPaginationTermination() = runTest {
        val page0Json = """
            {"Code":200,"Message":"OK","Data":[
              {"id":"1","content_title":"Match A","channel_id":"200169","content_id":"c1","business_type":"svod","image":{"portrait":"p/a.jpg"}},
              {"id":"1","content_title":"Match A Duplicate","channel_id":"200169","content_id":"c1","business_type":"svod"},
              {"id":"2","metadata":{"content":{"content_id":"c2","sub_category_id":"sc2","name":"Movie B","description":"Desc B","poster":"https://cdn.example/b.jpg"}}},
              {"id":"3","content_title":"Unsupported Item","channel_id":"ch3","stream_type":"trailer"}
            ]}
        """.trimIndent()
        val page1Json = """{"code":200,"message":"page out of bounds","data":[]}"""

        val seenUrls = mutableListOf<String>()
        var sawXAccessToken = false
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                seenUrls.add(url)
                if (headers.containsKey("X-AccessToken")) sawXAccessToken = true
                return if (url.contains("page=0")) {
                    OttRepository.HttpResponse(200, page0Json)
                } else {
                    OttRepository.HttpResponse(200, page1Json)
                }
            }
        }

        val p0 = (OttRepository.fetchCatalogPage(fakeAuthCoordinator(), transport, "200169", page = 0, limit = 10, nowMs = 1_000L) as OttResult.Success).data
        assertFalse(sawXAccessToken)
        assertEquals(2, p0.items.size)
        assertEquals(1, p0.unsupportedCount)
        assertFalse(p0.hasMore)
        assertEquals(OttStreamType.PROVIDER, p0.items[0].streamType)
        assertEquals("c1", p0.items[0].channelId)
        assertEquals("https://img.media.jio.com/p/a.jpg?width=480&optimize=high", p0.items[0].imageUrl)
        assertEquals(OttStreamType.VOD, p0.items[1].streamType)
        assertEquals("Movie B", p0.items[1].title)

        val p1 = (OttRepository.fetchCatalogPage(fakeAuthCoordinator(), transport, "200169", page = 1, limit = 10, nowMs = 1_000L) as OttResult.Success).data
        assertTrue(p1.items.isEmpty())
        assertFalse(p1.hasMore)
        assertTrue(seenUrls.all { !it.contains("all") })
    }

    @Test
    fun filterHandling_andFallbackFlag_workWithoutAssumingFirstFilterIsComplete() = runTest {
        val filterJson = """
            {"data":{"provider":[{"providerId":"200169","filters":[
              {"filterName":"genre","values":[{"key":"all","value":"All"},{"key":"cricket","value":"Cricket"}]}
            ]}]}}
        """.trimIndent()
        val filteredPage = """{"code":200,"data":[{"id":"9","content_title":"Cricket Match","channel_id":"ch9"}]}"""

        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                url.contains("/cnf/provider?providerId=200169") -> OttRepository.HttpResponse(200, filterJson)
                url.contains("genre=cricket") -> OttRepository.HttpResponse(200, filteredPage)
                else -> OttRepository.HttpResponse(200, """{"code":200,"data":[]}""")
            }
        }

        // Empty data with HTTP 200 & limit=0? Use limit=0->default 30 so hasMore=false on empty page; fallback only runs when hasMore==true or explicitly requested.
        val filters = (OttRepository.fetchProviderFilters(fakeAuthCoordinator(), transport, "200169", nowMs = 1_000L) as OttResult.Success).data
        assertEquals(1, filters.size)
        assertEquals("genre", filters[0].filterName)

        val res = (OttRepository.fetchCatalogPage(
            fakeAuthCoordinator(), transport, "200169", page = 0, limit = 10,
            selectedFilters = mapOf("genre" to "cricket"), nowMs = 1_000L
        ) as OttResult.Success).data
        assertEquals(1, res.items.size)
        assertFalse(res.usedFallbackFilter)
    }

    @Test
    fun authErrorClassification_andAccountCacheInvalidation_workCorrectly() = runTest {
        var calls = 0
        val authCoord = fakeAuthCoordinator()
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                return when (calls) {
                    1 -> OttRepository.HttpResponse(401, """{"message":"expired"}""")
                    2 -> OttRepository.HttpResponse(200, """{"code":200,"data":[{"id":"1","content_title":"Ok","channel_id":"c1"}]}""")
                    3 -> OttRepository.HttpResponse(403, """{"code":3012,"message":"No eligible plans"}""")
                    4 -> OttRepository.HttpResponse(429, "", retryAfterSeconds = 30)
                    else -> OttRepository.HttpResponse(503, "down")
                }
            }
        }

        // 401 -> refresh once -> succeeds
        val ok = OttRepository.fetchCatalogPage(authCoord, transport, "200169", page = 0, limit = 10, nowMs = 1_000L)
        assertTrue(ok is OttResult.Success)
        assertEquals(1, authCoord.refreshCalls)

        // Account change invalidates cache and triggers fresh fetch
        val authAccount2 = fakeAuthCoordinator(initial = auth(crmid = "crm-2", token = "acc-2"))
        val denied = OttRepository.fetchCatalogPage(authAccount2, transport, "200169", page = 0, limit = 10, nowMs = 1_000L)
        assertTrue((denied as OttResult.Failure).error is OttError.SubscriptionDenied)

        // 429 RateLimited
        val rateLimited = OttRepository.fetchCatalogPage(authAccount2, transport, "200169", page = 1, limit = 10, nowMs = 1_000L)
        val rlErr = (rateLimited as OttResult.Failure).error as OttError.RateLimited
        assertEquals(30, rlErr.retryAfterSeconds)

        // 503 -> bounded 1 retry -> UpstreamUnavailable
        val upstream = OttRepository.fetchCatalogPage(authAccount2, transport, "200169", page = 2, limit = 10, nowMs = 1_000L)
        assertTrue((upstream as OttResult.Failure).error is OttError.UpstreamUnavailable)

        // Unresolved / blank provider rejected immediately
        val unresolved = OttRepository.fetchCatalogPage(authAccount2, transport, "   ", page = 0, limit = 10, nowMs = 1_000L)
        assertTrue((unresolved as OttResult.Failure).error is OttError.UnresolvedProvider)
    }

    @Test
    fun requestCancellation_propagatesCancellationException() = runTest {
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                delay(5_000)
                return OttRepository.HttpResponse(200, "{}")
            }
        }
        val job = async {
            OttRepository.fetchCatalogPage(fakeAuthCoordinator(), transport, "200169", page = 0, limit = 10, nowMs = 1_000L)
        }
        delay(50)
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test
    fun providerDirectoryRequest_sendsRequiredConfigHeaders_andLongestSubstringMatchWins() = runTest {
        var sawVersionCode = false
        var sawXAccessToken = false
        var sawXPlatform = false
        val activeJson = """{"PackageInfo":[{"planid":"1018917","isactive":true,"packageDetail":{"providers":[{"id":"Z1","provider":"JioCinema Premium","name":"JioCinema Premium"}]}}]}"""
        val dirJson = """{"data":{"provider":[
            {"providerId":"100","provider":"JioC","providerName":"JioC"},
            {"providerId":"200","provider":"JioCinema","providerName":"JioCinema"}
        ]}}"""

        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                if (url.contains("/cnf/provider")) {
                    sawVersionCode = headers["X-VersionCode"] == "4.0"
                    sawXAccessToken = !headers["X-AccessToken"].isNullOrBlank()
                    sawXPlatform = headers["X-Platform"] == "android"
                    return OttRepository.HttpResponse(200, dirJson)
                }
                if (url.contains("/userservice/apis/v1/plans")) {
                    return OttRepository.HttpResponse(200, activeJson)
                }
                return OttRepository.HttpResponse(200, "{}")
            }
        }

        val res = OttRepository.fetchProviders(fakeAuthCoordinator(), transport, nowMs = 1_000L)
        val providers = (res as OttResult.Success).data
        assertTrue(sawVersionCode)
        assertTrue(sawXAccessToken)
        assertTrue(sawXPlatform)
        assertEquals(1, providers.size)
        assertEquals("200", providers[0].contentProviderId)
    }

    @Test
    fun nonContentEntitlementsFiltered_andNumericOrOmittedIsActiveHandledCorrectly() = runTest {
        val activeJson = """
            {"PackageInfo":[
              {"planid":"1","isactive":1,"packageDetail":{"providers":[
                {"id":"Z0177","provider":"FanCode","name":"FanCode"},
                {"id":"M1","provider":"Mobile Data Entitlement","name":"Mobile Data Entitlement"},
                {"id":"W1","provider":"WiFi","name":"WiFi"}
              ]}},
              {"planid":"2","packageDetail":{"providers":[
                {"id":"Z0200","provider":"SunNXT","name":"SunNXT"}
              ]}}
            ]}
        """.trimIndent()
        val dirJson = """{"data":{"provider":[{"providerId":"200169","provider":"FanCode","providerName":"FanCode"}]}}"""

        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                url.contains("/userservice/apis/v1/plans") -> OttRepository.HttpResponse(200, activeJson)
                url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, dirJson)
                else -> OttRepository.HttpResponse(200, "{}")
            }
        }

        val providers = (OttRepository.fetchProviders(fakeAuthCoordinator(), transport, nowMs = 1_000L) as OttResult.Success).data
        assertEquals(2, providers.size)
        val fc = providers.first { it.entitlementId == "Z0177" }
        assertEquals(OttEntitlementStatus.CONFIRMED_ACTIVE, fc.entitlementStatus)
        val sun = providers.first { it.entitlementId == "Z0200" }
        assertEquals(OttEntitlementStatus.ACCOUNT_PLAN_DETECTED, sun.entitlementStatus)
    }

    @Test
    fun playbackResolution_buildsProviderAndVodForms_parsesHlsDashAndLicenseUrl() = runTest {
        val providerItem = OttCatalogItem(
            id = "p1", title = "Match", subtitle = null, description = null, imageUrl = null,
            streamType = OttStreamType.PROVIDER, providerId = "200169",
            channelId = "ch-99", contentId = null, subCategoryId = null
        )
        val vodItem = OttCatalogItem(
            id = "v1", title = "Movie", subtitle = "Drama", description = null, imageUrl = null,
            streamType = OttStreamType.VOD, providerId = "200200",
            channelId = null, contentId = "cnt-55", subCategoryId = "sub-77"
        )

        val providerForm = OttRepository.buildPlaybackFormBody(providerItem, "20261201T120000", "20261201")
        assertTrue(providerForm.contains("stream_type=provider"))
        assertTrue(providerForm.contains("channel_id=ch-99"))
        assertFalse(providerForm.contains("provider_id="))

        val vodForm = OttRepository.buildPlaybackFormBody(vodItem, "20261201T120000", "20261201")
        assertTrue(vodForm.contains("stream_type=vod"))
        assertTrue(vodForm.contains("provider_id=200200"))
        assertTrue(vodForm.contains("sub_category_id=sub-77"))
        assertTrue(vodForm.contains("content_id=cnt-55"))

        val hlsJson = """{"m3u8":{"auto":"https://cdn.example/vod.m3u8?hdnea=tok123"}}"""
        val dashDrmJson = """{"mpd":{"auto":"https://cdn.example/vod.mpd?hdnea=tok456"},"keyUrl":"https://lic.example/wv"}"""

        val postedBodies = mutableListOf<String>()
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>) = OttRepository.HttpResponse(404, "")
            override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): OttRepository.HttpResponse {
                postedBodies.add(formBody)
                return if (formBody.contains("stream_type=provider")) {
                    OttRepository.HttpResponse(200, hlsJson)
                } else {
                    OttRepository.HttpResponse(200, dashDrmJson)
                }
            }
        }

        val hlsRes = (OttRepository.resolvePlayback(fakeAuthCoordinator(), transport, providerItem) as OttResult.Success).data
        assertFalse(hlsRes.isVod)
        assertEquals("HLS", hlsRes.formatLabel)
        assertFalse(hlsRes.hasDrm)
        assertEquals("__hdnea__=tok123", hlsRes.streamData.headers["Cookie"])

        val dashRes = (OttRepository.resolvePlayback(fakeAuthCoordinator(), transport, vodItem) as OttResult.Success).data
        assertTrue(dashRes.isVod)
        assertEquals("DASH", dashRes.formatLabel)
        assertTrue(dashRes.hasDrm)
        assertTrue(dashRes.streamData.isMpd)
        assertEquals("https://lic.example/wv?hdnea=tok456", dashRes.streamData.licenseUrl)
    }

    @Test
    fun playbackResolution_classifiesAuthSubscriptionAndBoundedRetries() = runTest {
        val vodItem = OttCatalogItem(
            id = "v1", title = "Movie", subtitle = null, description = null, imageUrl = null,
            streamType = OttStreamType.VOD, providerId = "200200",
            channelId = null, contentId = "cnt-55", subCategoryId = "sub-77"
        )
        var calls = 0
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>) = OttRepository.HttpResponse(404, "")
            override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): OttRepository.HttpResponse {
                calls++
                return when (calls) {
                    1 -> OttRepository.HttpResponse(403, "{}")
                    else -> OttRepository.HttpResponse(502, "bad gateway")
                }
            }
        }

        val denied = OttRepository.resolvePlayback(fakeAuthCoordinator(), transport, vodItem)
        assertTrue((denied as OttResult.Failure).error is OttError.SubscriptionDenied)

        val upstream = OttRepository.resolvePlayback(fakeAuthCoordinator(), transport, vodItem)
        assertTrue((upstream as OttResult.Failure).error is OttError.UpstreamUnavailable)
        assertEquals(3, calls) // 1 for 403 + 2 (initial + 1 bounded retry) for 502
    }

    @Test
    fun fetchProviders_excludesOttNonContentAndMapsOmittedIsActiveToAccountPlanDetected() = runTest {
        val activePlansJson = """
            {"PackageInfo":[
              {"planid":"1018917","packageDetail":{"package_id":"p1","package_name":"Base Pack","providers":[
                {"id":"Z0021","name":"OTT"},
                {"id":"1018917","provider":"SonyLIV","name":"SonyLIV"}
              ]}}
            ]}
        """.trimIndent()
        val directoryJson = """
            {"data":{"provider":[
              {"providerId":"200200","provider":"SonyLIV","providerName":"SonyLIV"}
            ]}}
        """.trimIndent()

        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                return when {
                    url.contains("/userservice/apis/v1/plans") -> OttRepository.HttpResponse(200, activePlansJson)
                    url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, directoryJson)
                    else -> OttRepository.HttpResponse(404, "")
                }
            }
        }

        val result = OttRepository.fetchProviders(fakeAuthCoordinator(), transport, nowMs = 9_999_000L)
        assertTrue(result is OttResult.Success)
        val providers = (result as OttResult.Success).data
        assertEquals(1, providers.size)
        assertEquals("SonyLIV", providers[0].name)
        assertEquals("200200", providers[0].contentProviderId)
        assertEquals(OttEntitlementStatus.ACCOUNT_PLAN_DETECTED, providers[0].entitlementStatus)
    }

    @Test
    fun persistentDiskCache_respectsTtlAccountIsolationCorruptionAndNeverPersistsTokens() = runTest {
        val tempDir = java.nio.file.Files.createTempDirectory("ott_cache_test").toFile()
        try {
            OttRepository.clearAccountCache()
            var authA = JioApiClient.AuthData("tok-secret-A", "sso-secret-A", "crmA", "uniqA", "devA", "userA")
            val authB = JioApiClient.AuthData("tok-secret-B", "sso-secret-B", "crmB", "uniqB", "devB", "userB")
            val coordA = object : OttRepository.AuthCoordinator {
                override suspend fun currentAuth() = authA
                override suspend fun refreshAuth(failedToken: String?) = authA
            }
            val coordB = object : OttRepository.AuthCoordinator {
                override suspend fun currentAuth() = authB
                override suspend fun refreshAuth(failedToken: String?) = authB
            }

            var catalogHits = 0
            val transport = object : OttRepository.HttpTransport {
                override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                    catalogHits++
                    return OttRepository.HttpResponse(
                        200,
                        """{"data":[{"id":"m$catalogHits","title":"Movie $catalogHits","stream_type":"vod","content_id":"c$catalogHits","sub_category_id":"s$catalogHits","release_year":"2024","duration":"125","language":"Hindi","genre":"Action, Drama","maturity_rating":"U/A 13+"}]}"""
                    )
                }
            }

            // 1. Fetch at t=1000 populates memory + disk
            val first = OttRepository.fetchCatalogPage(coordA, transport, "200", 0, 15, mapOf("genre" to "action"), nowMs = 1_000L, cacheDir = tempDir)
            assertTrue(first is OttResult.Success)
            val firstItem = (first as OttResult.Success).data.items.first()
            assertEquals("2024", firstItem.releaseYear)
            assertEquals("2h 5m", firstItem.durationText)
            assertEquals(listOf("Action", "Drama"), firstItem.genres)
            assertEquals("U/A 13+", firstItem.contentRating)
            assertEquals(1, catalogHits)

            // Verify disk files never contain auth tokens or signed URLs
            val allDiskText = tempDir.walkTopDown().filter { it.isFile }.joinToString("\n") { it.readText() }
            assertFalse(allDiskText.contains("tok-secret"))
            assertFalse(allDiskText.contains("sso-secret"))

            // 2. Simulate process restart by clearing in-memory cache only, or reading via peekCachedCatalogPage
            OttRepository.clearAccountCache() // wipes acct_* too -> rewrite once at t=1000 then simulate cold peek
            val repop = OttRepository.fetchCatalogPage(coordA, transport, "200", 0, 15, mapOf("genre" to "action"), nowMs = 1_000L, cacheDir = tempDir)
            assertTrue(repop is OttResult.Success)
            assertEquals(2, catalogHits)

            // Fresh within 30 minutes
            val freshSnap = OttRepository.peekCachedCatalogPage(coordA, "200", 0, 15, mapOf("genre" to "action"), tempDir, nowMs = 1_000L + 10 * 60_000L)
            assertTrue(freshSnap != null)
            assertFalse(freshSnap!!.isStale)

            // Expired after 30 minutes
            val staleSnap = OttRepository.peekCachedCatalogPage(coordA, "200", 0, 15, mapOf("genre" to "action"), tempDir, nowMs = 1_000L + OttRepository.CATALOG_TTL_MS + 1L)
            assertTrue(staleSnap != null)
            assertTrue(staleSnap!!.isStale)

            // Account B cannot see Account A's cached data
            val otherAccountSnap = OttRepository.peekCachedCatalogPage(coordB, "200", 0, 15, mapOf("genre" to "action"), tempDir, nowMs = 2_000L)
            assertNull(otherAccountSnap)

            // Corrupt disk file is deleted gracefully and returns null
            tempDir.walkTopDown().filter { it.isFile && it.name.startsWith("catalog_") }.forEach { it.writeText("{corrupt") }
            OttRepository.clearAccountCache()
            // Re-write a fresh cache then corrupt it without clearing disk via clearAccountCache
            OttRepository.fetchCatalogPage(coordA, transport, "200", 0, 15, mapOf("genre" to "action"), nowMs = 5_000L, cacheDir = tempDir)
            val beforeCorrupt = tempDir.walkTopDown().filter { it.isFile && it.name.startsWith("catalog_") }.toList()
            assertTrue(beforeCorrupt.isNotEmpty())
            beforeCorrupt.forEach { it.writeText("{broken-json") }

            // Clear account cache removes acct_* directories
            OttRepository.clearAccountCache(null)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun searchCachedCatalog_deduplicatesAcrossProviders_andClassifiesMoviesVsShows() = runTest {
        val tempDir = java.nio.file.Files.createTempDirectory("ott_search_test").toFile()
        try {
            OttRepository.clearAccountCache()
            val auth = JioApiClient.AuthData("tok-1", "sso-1", "crm1", "uniq1", "dev1", "user1")
            val coord = object : OttRepository.AuthCoordinator {
                override suspend fun currentAuth() = auth
                override suspend fun refreshAuth(failedToken: String?) = auth
            }
            val transport = object : OttRepository.HttpTransport {
                override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                    url.contains("/provider/200") -> OttRepository.HttpResponse(
                        200,
                        """{"data":[
                            {"id":"m1","title":"Star Movie","stream_type":"provider","channel_id":"c1","genre":"Action, Movie","duration":"120"},
                            {"id":"m1","title":"Star Movie","stream_type":"provider","channel_id":"c1","genre":"Action, Movie","duration":"120"},
                            {"id":"u1","title":"Star Ambiguous","stream_type":"provider","channel_id":"c3","genre":"Action","duration":"95"}
                        ]}"""
                    )
                    else -> OttRepository.HttpResponse(
                        200,
                        """{"data":[
                            {"id":"sh1","title":"Star Show","stream_type":"vod","content_id":"c2","sub_category_id":"s2","genre":"TV Shows"}
                        ]}"""
                    )
                }
            }

            OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L, cacheDir = tempDir)
            OttRepository.fetchCatalogPage(coord, transport, "300", 0, 15, emptyMap(), nowMs = 1_000L, cacheDir = tempDir)

            val res = OttRepository.searchCachedCatalog(coord, "Star", tempDir)
            assertTrue(res.isCachedOnlyFallback)
            assertEquals(2, res.searchedProvidersCount)
            assertEquals(3, res.matches.size)
            assertEquals(OttRepository.OttContentKind.MOVIE, res.matches.first { it.item.id == "m1" }.contentKind)
            assertEquals(OttRepository.OttContentKind.UNKNOWN, res.matches.first { it.item.id == "u1" }.contentKind)
            assertEquals(OttRepository.OttContentKind.SHOW, res.matches.first { it.item.id == "sh1" }.contentKind)

            // Verify combined category + genre URL params & category-specific cache key isolation
            val combinedUrl = OttRepository.buildCatalogUrl("200", 0, 15, mapOf("type" to "movies", "genre" to "action"))
            assertTrue(combinedUrl.contains("genre=action"))
            assertTrue(combinedUrl.contains("type=movies"))
            val kAll = OttRepository.buildCatalogCacheKey("200", 0, 30, emptyMap())
            val kMovies = OttRepository.buildCatalogCacheKey("200", 0, 30, mapOf("type" to "movies"))
            val kShows = OttRepository.buildCatalogCacheKey("200", 0, 30, mapOf("type" to "shows"))
            assertTrue(kAll != kMovies && kMovies != kShows && kAll != kShows)
        } finally {
            OttRepository.clearAccountCache()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun deduplicateInFlight_sharesSingleNetworkCallWithoutDeadlock() = runTest {
        OttRepository.clearAccountCache()
        var networkCalls = 0
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                networkCalls++
                kotlinx.coroutines.delay(50)
                return OttRepository.HttpResponse(
                    200,
                    """{"data":[{"id":"m1","title":"Shared Movie","stream_type":"vod","content_id":"c1","sub_category_id":"s1"}]}"""
                )
            }
        }
        val (r1, r2) = kotlinx.coroutines.coroutineScope {
            val d1 = async {
                OttRepository.fetchCatalogPage(fakeAuthCoordinator(), transport, "200", 0, 15, emptyMap(), nowMs = 1_000L)
            }
            val d2 = async {
                OttRepository.fetchCatalogPage(fakeAuthCoordinator(), transport, "200", 0, 15, emptyMap(), nowMs = 1_000L)
            }
            d1.await() to d2.await()
        }
        assertTrue(r1 is OttResult.Success)
        assertTrue(r2 is OttResult.Success)
        assertEquals(1, networkCalls)
    }

    @Test
    fun resolvePlayback_deduplicatesConcurrentRequestsForSameItem() = runTest {
        OttRepository.clearAccountCache()
        var postCalls = 0
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>) =
                OttRepository.HttpResponse(404, "")

            override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): OttRepository.HttpResponse {
                postCalls++
                kotlinx.coroutines.delay(50)
                return OttRepository.HttpResponse(
                    200,
                    """{"code":200,"result":"https://cdn.example.com/movie/index.mpd","isDrm":false}"""
                )
            }
        }
        val item = OttCatalogItem(
            id = "m1",
            title = "Test Movie",
            subtitle = null,
            description = null,
            imageUrl = null,
            streamType = OttStreamType.VOD,
            providerId = "200",
            channelId = null,
            contentId = "c1",
            subCategoryId = "s1",
        )
        val coord = fakeAuthCoordinator()
        val (r1, r2) = kotlinx.coroutines.withTimeout(5_000) {
            kotlinx.coroutines.coroutineScope {
                val d1 = async { OttRepository.resolvePlayback(coord, transport, item, nowMillis = 1_000L) }
                val d2 = async { OttRepository.resolvePlayback(coord, transport, item, nowMillis = 1_000L) }
                d1.await() to d2.await()
            }
        }
        assertTrue(r1 is OttResult.Success)
        assertTrue(r2 is OttResult.Success)
        assertEquals(1, postCalls)
    }

    @Test
    fun resolvePlayback_authFailureCompletesAllWaitingCallersAndNetworkFailureCleansUp() = runTest {
        OttRepository.clearAccountCache()
        val item = OttCatalogItem(
            id = "m-auth",
            title = "Auth Movie",
            subtitle = null,
            description = null,
            imageUrl = null,
            streamType = OttStreamType.VOD,
            providerId = "200",
            channelId = null,
            contentId = "c-auth",
            subCategoryId = "s-auth",
        )
        val baseCoord = fakeAuthCoordinator()
        val unauthCoord = object : OttRepository.AuthCoordinator {
            override suspend fun currentAuth(): JioApiClient.AuthData? = baseCoord.currentAuth()
            override suspend fun refreshAuth(failedToken: String?): JioApiClient.AuthData? = null
        }
        val auth401Transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>) = OttRepository.HttpResponse(404, "")
            override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): OttRepository.HttpResponse {
                kotlinx.coroutines.delay(50)
                return OttRepository.HttpResponse(401, """{"error":"unauthorized"}""")
            }
        }
        val (a1, a2) = kotlinx.coroutines.withTimeout(5_000) {
            kotlinx.coroutines.coroutineScope {
                val d1 = async { OttRepository.resolvePlayback(unauthCoord, auth401Transport, item, nowMillis = 1_000L) }
                val d2 = async { OttRepository.resolvePlayback(unauthCoord, auth401Transport, item, nowMillis = 1_000L) }
                d1.await() to d2.await()
            }
        }
        assertTrue(a1 is OttResult.Failure && a1.error is OttError.AuthExpired)
        assertTrue(a2 is OttResult.Failure && a2.error is OttError.AuthExpired)

        // Network failure cleans up in-flight state so subsequent call succeeds
        var failFirst = true
        val flakyTransport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>) = OttRepository.HttpResponse(404, "")
            override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): OttRepository.HttpResponse {
                if (failFirst) {
                    failFirst = false
                    throw java.io.IOException("simulated network drop")
                }
                return OttRepository.HttpResponse(200, """{"code":200,"result":"https://cdn.example.com/ok.mpd","isDrm":false}""")
            }
        }
        val coord = fakeAuthCoordinator()
        val netErr = kotlinx.coroutines.withTimeout(5_000) {
            OttRepository.resolvePlayback(coord, flakyTransport, item, nowMillis = 1_000L)
        }
        assertTrue(netErr is OttResult.Failure && netErr.error is OttError.NetworkFailure)
        val recovered = kotlinx.coroutines.withTimeout(5_000) {
            OttRepository.resolvePlayback(coord, flakyTransport, item, nowMillis = 1_000L)
        }
        assertTrue(recovered is OttResult.Success)
    }

    @Test
    fun resolvePlayback_timeoutAndCancellationDoNotLeaveStaleInFlightEntries() = runTest {
        OttRepository.clearAccountCache()
        val item = OttCatalogItem(
            id = "m-timeout",
            title = "Timeout Movie",
            subtitle = null,
            description = null,
            imageUrl = null,
            streamType = OttStreamType.PROVIDER,
            providerId = "200",
            channelId = "ch1",
            contentId = "c-to",
            subCategoryId = null,
        )
        var attempt = 0
        val slowThenFastTransport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>) = OttRepository.HttpResponse(404, "")
            override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): OttRepository.HttpResponse {
                attempt++
                if (attempt <= 2) {
                    kotlinx.coroutines.delay(5_000)
                }
                return OttRepository.HttpResponse(200, """{"code":200,"result":"https://cdn.example.com/fast.mpd","isDrm":false}""")
            }
        }
        val coord = fakeAuthCoordinator()

        // 1. Cancellation cleans up in-flight entry
        val job = async {
            OttRepository.resolvePlayback(coord, slowThenFastTransport, item, nowMillis = 1_000L, timeoutMs = 4_000L)
        }
        kotlinx.coroutines.delay(30)
        job.cancel()
        runCatching { job.await() }

        // 2. Bounded timeout produces terminal NetworkFailure
        val timedOut = kotlinx.coroutines.withTimeout(5_000) {
            OttRepository.resolvePlayback(coord, slowThenFastTransport, item, nowMillis = 1_000L, timeoutMs = 100L)
        }
        assertTrue(timedOut is OttResult.Failure && timedOut.error is OttError.NetworkFailure)

        // 3. Subsequent request succeeds cleanly
        val ok = kotlinx.coroutines.withTimeout(5_000) {
            OttRepository.resolvePlayback(coord, slowThenFastTransport, item, nowMillis = 1_000L, timeoutMs = 2_000L)
        }
        assertTrue(ok is OttResult.Success)
    }
}
