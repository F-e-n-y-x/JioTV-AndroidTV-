package com.fenyx.jtv.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64
import kotlin.concurrent.thread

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

        val ok = OttRepository.fetchCatalogPage(authCoord, transport, "200169", page = 0, limit = 10, nowMs = 1_000L)
        assertTrue(ok is OttResult.Success)
        assertEquals(1, authCoord.refreshCalls)

        val authAccount2 = fakeAuthCoordinator(initial = auth(crmid = "crm-2", token = "acc-2"))
        val denied = OttRepository.fetchCatalogPage(authAccount2, transport, "200169", page = 0, limit = 10, nowMs = 1_000L)
        assertTrue((denied as OttResult.Failure).error is OttError.SubscriptionDenied)

        val rateLimited = OttRepository.fetchCatalogPage(authAccount2, transport, "200169", page = 1, limit = 10, nowMs = 1_000L)
        val rlErr = (rateLimited as OttResult.Failure).error as OttError.RateLimited
        assertEquals(30, rlErr.retryAfterSeconds)

        val upstream = OttRepository.fetchCatalogPage(authAccount2, transport, "200169", page = 2, limit = 10, nowMs = 1_000L)
        assertTrue((upstream as OttResult.Failure).error is OttError.UpstreamUnavailable)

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
        assertEquals("https://lic.example/wv", dashRes.streamData.licenseUrl)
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
        assertEquals(3, calls)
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
            val authA = JioApiClient.AuthData("tok-secret-A", "sso-secret-A", "crmA", "uniqA", "devA", "userA")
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

            val first = OttRepository.fetchCatalogPage(coordA, transport, "200", 0, 15, mapOf("genre" to "action"), nowMs = 1_000L, cacheDir = tempDir)
            assertTrue(first is OttResult.Success)
            val firstItem = (first as OttResult.Success).data.items.first()
            assertEquals("2024", firstItem.releaseYear)
            assertEquals("2h 5m", firstItem.durationText)
            assertEquals(listOf("Action", "Drama"), firstItem.genres)
            assertEquals("U/A 13+", firstItem.contentRating)
            assertEquals(1, catalogHits)

            val allDiskText = tempDir.walkTopDown().filter { it.isFile }.joinToString("\n") { it.readText() }
            assertFalse(allDiskText.contains("tok-secret"))
            assertFalse(allDiskText.contains("sso-secret"))

            OttRepository.clearAccountCache()
            val repop = OttRepository.fetchCatalogPage(coordA, transport, "200", 0, 15, mapOf("genre" to "action"), nowMs = 1_000L, cacheDir = tempDir)
            assertTrue(repop is OttResult.Success)
            assertEquals(2, catalogHits)

            val freshSnap = OttRepository.peekCachedCatalogPage(coordA, "200", 0, 15, mapOf("genre" to "action"), tempDir, nowMs = 1_000L + 10 * 60_000L)
            assertTrue(freshSnap != null)
            assertFalse(freshSnap!!.isStale)

            val staleSnap = OttRepository.peekCachedCatalogPage(coordA, "200", 0, 15, mapOf("genre" to "action"), tempDir, nowMs = 1_000L + OttRepository.CATALOG_TTL_MS + 1L)
            assertTrue(staleSnap != null)
            assertTrue(staleSnap!!.isStale)

            val otherAccountSnap = OttRepository.peekCachedCatalogPage(coordB, "200", 0, 15, mapOf("genre" to "action"), tempDir, nowMs = 2_000L)
            assertNull(otherAccountSnap)

            OttRepository.clearAccountCache()
            OttRepository.fetchCatalogPage(coordA, transport, "200", 0, 15, mapOf("genre" to "action"), nowMs = 5_000L, cacheDir = tempDir)
            // Switch active account scope so in-memory cache is cleared without deleting acct_A disk files
            assertNull(OttRepository.peekCachedCatalogPage(coordB, "200", 0, 15, mapOf("genre" to "action"), tempDir, nowMs = 5_000L))
            val beforeCorrupt = tempDir.walkTopDown().filter { it.isFile && it.name.startsWith("catalog_") }.toList()
            assertTrue(beforeCorrupt.isNotEmpty())
            beforeCorrupt.forEach { it.writeText("{broken-json") }
            assertNull(OttRepository.peekCachedCatalogPage(coordA, "200", 0, 15, mapOf("genre" to "action"), tempDir, nowMs = 5_001L))

            OttRepository.fetchCatalogPage(coordA, transport, "200", 0, 15, mapOf("genre" to "action"), nowMs = 6_000L, cacheDir = tempDir)
            OttRepository.clearAccountCache(null)
            val remainingAcctDirs = tempDir.listFiles()?.filter { it.isDirectory && it.name.startsWith("acct_") }.orEmpty()
            assertTrue(remainingAcctDirs.isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun clearAccountCache_withContext_deletesAcctDirsEvenWhenLastDiskCacheDirIsNull() {
        val tempRoot = java.nio.file.Files.createTempDirectory("ott_cold_logout_test").toFile()
        val acctDir = java.io.File(tempRoot, "ott_cache/acct_stale").apply { mkdirs() }
        val staleFile = java.io.File(acctDir, "catalog_200.json").apply { writeText("{}") }
        val lastDirField = OttRepository::class.java.getDeclaredField("lastDiskCacheDir").apply { isAccessible = true }
        val previousDir = lastDirField.get(OttRepository)
        try {
            lastDirField.set(OttRepository, null)
            val fakeContext = object : android.content.ContextWrapper(null) {
                override fun getCacheDir(): java.io.File = tempRoot
            }
            OttRepository.clearAccountCache(fakeContext)
            assertFalse(staleFile.exists())
            assertFalse(acctDir.exists())
        } finally {
            lastDirField.set(OttRepository, previousDir)
            tempRoot.deleteRecursively()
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
                delay(50)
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
                delay(50)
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
                delay(50)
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
                    delay(5_000)
                }
                return OttRepository.HttpResponse(200, """{"code":200,"result":"https://cdn.example.com/fast.mpd","isDrm":false}""")
            }
        }
        val coord = fakeAuthCoordinator()

        val job = async {
            OttRepository.resolvePlayback(coord, slowThenFastTransport, item, nowMillis = 1_000L, timeoutMs = 4_000L)
        }
        delay(30)
        job.cancel()
        runCatching { job.await() }

        val timedOut = kotlinx.coroutines.withTimeout(5_000) {
            OttRepository.resolvePlayback(coord, slowThenFastTransport, item, nowMillis = 1_000L, timeoutMs = 100L)
        }
        assertTrue(timedOut is OttResult.Failure && timedOut.error is OttError.NetworkFailure)

        val ok = kotlinx.coroutines.withTimeout(5_000) {
            OttRepository.resolvePlayback(coord, slowThenFastTransport, item, nowMillis = 1_000L, timeoutMs = 2_000L)
        }
        assertTrue(ok is OttResult.Success)
    }

    @Test
    fun dynamicDiscovery_supportsUnknownFutureProviders_explicitIds_andNeverEquatesZIds() = runTest {
        val activeJson = """
            {"PackageInfo":[{"planid":"9001","isactive":true,"packageDetail":{"providers":[
              {"id":"Z0991","provider":"FutureStream","name":"FutureStream"},
              {"id":"Z0992","contentProviderId":"900992","provider":"Alias Partner","name":"Partner Display"},
              {"id":"Z0200","provider":"Completely Different Name","name":"Different Name"}
            ]}}]}
        """.trimIndent()
        val dirJson = """
            {"data":{"provider":[
              {"providerId":"900991","provider":"FutureStream","providerName":"FutureStream"},
              {"providerId":"900992","provider":"Brand Official","providerName":"Brand Official"},
              {"providerId":"Z0200","provider":"Wrong Collision","providerName":"Wrong Collision"}
            ]}}
        """.trimIndent()

        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                url.contains("/userservice/apis/v1/plans") -> OttRepository.HttpResponse(200, activeJson)
                url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, dirJson)
                else -> OttRepository.HttpResponse(200, "{}")
            }
        }

        val res = OttRepository.fetchProviders(fakeAuthCoordinator(), transport, nowMs = 1_000L) as OttResult.Success
        assertFalse(res.isStaleFallback)
        val future = res.data.first { it.entitlementId == "Z0991" }
        assertEquals("900991", future.contentProviderId)
        val explicit = res.data.first { it.entitlementId == "Z0992" }
        assertEquals("900992", explicit.contentProviderId)
        val zCollision = res.data.first { it.entitlementId == "Z0200" }
        assertNull(zCollision.contentProviderId)
    }

    @Test
    fun lookupDirectoryEntry_prioritizesExactMatch_andRejectsAmbiguousExactOrContainmentMatches() {
        val exactVsContainmentDir = listOf(
            OttDirectoryEntry("100", "Alpha", "Alpha", null),
            OttDirectoryEntry("101", "Alpha Sports", "Alpha Sports", null),
        )
        val exactWins = OttRepository.resolveAndDeduplicateProviders(
            listOf(OttProvider("Z1", null, "Alpha", null, listOf("Alpha"), OttEntitlementStatus.CONFIRMED_ACTIVE)),
            exactVsContainmentDir,
        )
        assertEquals("100", exactWins.single().contentProviderId)

        val duplicateExactDir = listOf(
            OttDirectoryEntry("200", "Gamma", "Gamma India", null),
            OttDirectoryEntry("201", "Gamma", "Gamma Global", null),
        )
        val ambiguousExact = OttRepository.resolveAndDeduplicateProviders(
            listOf(OttProvider("Z2", null, "Gamma", null, listOf("Gamma"), OttEntitlementStatus.CONFIRMED_ACTIVE)),
            duplicateExactDir,
        )
        assertNull(ambiguousExact.single().contentProviderId)

        val ambiguousContainmentDir = listOf(
            OttDirectoryEntry("300", "Discovery+", "Discovery+", null),
            OttDirectoryEntry("301", "Discovery Kids India", "Discovery Kids India", null),
        )
        val ambiguousContainment = OttRepository.resolveAndDeduplicateProviders(
            listOf(OttProvider("Z3", null, "Discovery", null, listOf("Discovery"), OttEntitlementStatus.CONFIRMED_ACTIVE)),
            ambiguousContainmentDir,
        )
        assertNull(ambiguousContainment.single().contentProviderId)
    }

    @Test
    fun liveTvBundles_excludedDynamicallyWithoutFalseAliases_whilePreservingValidOtt() = runTest {
        val activeJson = """
            {"PackageInfo":[
              {"planid":"1","isactive":true,"packageDetail":{"providers":[
                {"id":"Z0234","provider":"Sun TV Network","name":"Sun Live Channels"},
                {"id":"Z0235","provider":"Warner Bros. Discovery","name":"Discovery Live Channels"},
                {"id":"Z0236","provider":"JioStar","name":"JioStar Live Channels"},
                {"id":"Z0237","provider":"ETV","name":"ETV Live Channels"},
                {"id":"Z0888","provider":"Sony Pictures","name":"Sony Live Channels"},
                {"id":"Z0177","provider":"Sun NXT","name":"Sun NXT"},
                {"id":"Z0178","provider":"Discovery+","name":"Discovery+"},
                {"id":"Z0179","provider":"JioHotstar","name":"JioHotstar"},
                {"id":"Z0180","provider":"ETV Win","name":"ETV Win"},
                {"id":"Z0181","provider":"SonyLIV","name":"SonyLIV"}
              ]}},
              {"planid":"2","isactive":true,"packageType":"LIVE_CHANNELS","packageDetail":{"providers":[
                {"id":"Z0889","provider":"Regional Bouquet","name":"Regional Pack"}
              ]}}
            ]}
        """.trimIndent()
        val dirJson = """
            {"data":{"provider":[
              {"providerId":"200101","provider":"SunNXT","providerName":"Sun NXT"},
              {"providerId":"200102","provider":"DiscoveryPlus","providerName":"Discovery+"},
              {"providerId":"200103","provider":"JioHotstar","providerName":"JioHotstar"},
              {"providerId":"200104","provider":"ETVWin","providerName":"ETV Win"},
              {"providerId":"200200","provider":"SonyLIV","providerName":"SonyLIV"}
            ]}}
        """.trimIndent()

        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                url.contains("/userservice/apis/v1/plans") -> OttRepository.HttpResponse(200, activeJson)
                url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, dirJson)
                else -> OttRepository.HttpResponse(200, "{}")
            }
        }

        val providers = (OttRepository.fetchProviders(fakeAuthCoordinator(), transport, nowMs = 1_000L) as OttResult.Success).data
        assertEquals(
            setOf("Z0177", "Z0178", "Z0179", "Z0180", "Z0181"),
            providers.map { it.entitlementId }.toSet(),
        )
        assertTrue(providers.all { it.isResolved })
    }

    @Test
    fun transientPlansAndDirectoryFailures_preserveValidCacheWithoutOverwritingDegradedData() = runTest {
        val tempDir = java.nio.file.Files.createTempDirectory("ott_resilience_test").toFile()
        try {
            val activeJson = """{"PackageInfo":[{"planid":"1","isactive":true,"packageDetail":{"providers":[{"id":"Z0181","provider":"SonyLIV","name":"SonyLIV"}]}}]}"""
            val legacyJson = """{"result":{"plans":[{"providers":[{"id":"Z0200","name":"FanCode"}]}]}}"""
            val dirJson = """{"data":{"provider":[{"providerId":"200200","provider":"SonyLIV","providerName":"SonyLIV"},{"providerId":"200169","provider":"FanCode","providerName":"FanCode"}]}}"""

            var failActive = false
            var failDir = false
            val transport = object : OttRepository.HttpTransport {
                override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                    url.contains("/userservice/apis/v1/plans") ->
                        if (failActive) OttRepository.HttpResponse(503, "down") else OttRepository.HttpResponse(200, activeJson)
                    url.contains("/apis/v2.1/plans/get") -> OttRepository.HttpResponse(200, legacyJson)
                    url.contains("/cnf/provider") ->
                        if (failDir) OttRepository.HttpResponse(503, "down") else OttRepository.HttpResponse(200, dirJson)
                    else -> OttRepository.HttpResponse(404, "")
                }
            }
            val coord = fakeAuthCoordinator()

            val initial = OttRepository.fetchProviders(coord, transport, nowMs = 1_000L, cacheDir = tempDir) as OttResult.Success
            assertFalse(initial.isStaleFallback)
            assertEquals(OttEntitlementStatus.CONFIRMED_ACTIVE, initial.data.first { it.entitlementId == "Z0181" }.entitlementStatus)
            assertEquals(OttEntitlementStatus.PURCHASABLE_OR_LEGACY, initial.data.first { it.entitlementId == "Z0200" }.entitlementStatus)

            failActive = true
            val afterPlansErr = OttRepository.fetchProviders(coord, transport, nowMs = 1_000L + OttRepository.PROVIDERS_TTL_MS + 1L, cacheDir = tempDir) as OttResult.Success
            assertTrue(afterPlansErr.isStaleFallback)
            assertTrue(afterPlansErr.fromCache)
            assertEquals(OttEntitlementStatus.CONFIRMED_ACTIVE, afterPlansErr.data.first { it.entitlementId == "Z0181" }.entitlementStatus)
            assertTrue(OttRepository.peekCachedProviders(coord, tempDir, nowMs = 1_000L + OttRepository.PROVIDERS_TTL_MS + 1L)!!.isStale)

            failActive = false
            failDir = true
            File(tempDir, "directory_v1.json").delete()
            val afterDirErr = OttRepository.fetchProviders(coord, transport, nowMs = 1_000L + OttRepository.PROVIDERS_TTL_MS + 2L, cacheDir = tempDir, forceRefresh = true) as OttResult.Success
            assertTrue(afterDirErr.isStaleFallback)
            assertEquals("200200", afterDirErr.data.first { it.entitlementId == "Z0181" }.contentProviderId)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun subscriptionUpgradeDowngradeTtlAndAccountIsolation_updateAuthoritatively() = runTest {
        val tempDir = java.nio.file.Files.createTempDirectory("ott_upgrade_test").toFile()
        try {
            var activePlansA = """{"PackageInfo":[{"planid":"1","isactive":true,"packageDetail":{"providers":[{"id":"Z1","provider":"SonyLIV","name":"SonyLIV"}]}}]}"""
            val activePlansB = """{"PackageInfo":[{"planid":"2","isactive":true,"packageDetail":{"providers":[{"id":"Z2","provider":"FanCode","name":"FanCode"}]}}]}"""
            var dirJson = """{"data":{"provider":[{"providerId":"200200","provider":"SonyLIV","providerName":"SonyLIV"},{"providerId":"200169","provider":"FanCode","providerName":"FanCode"}]}}"""
            var currentAccount = "crm-A"
            var planCalls = 0
            val transport = object : OttRepository.HttpTransport {
                override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                    url.contains("/userservice/apis/v1/plans") -> {
                        planCalls++
                        OttRepository.HttpResponse(200, if (currentAccount == "crm-A") activePlansA else activePlansB)
                    }
                    url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, dirJson)
                    else -> OttRepository.HttpResponse(200, "{}")
                }
            }
            val coordA = fakeAuthCoordinator(initial = auth(crmid = "crm-A"))
            val coordB = fakeAuthCoordinator(initial = auth(crmid = "crm-B"))

            val first = OttRepository.fetchProviders(coordA, transport, nowMs = 1_000L, cacheDir = tempDir) as OttResult.Success
            assertEquals(listOf("200200"), first.data.map { it.contentProviderId })
            val withinTtl = OttRepository.fetchProviders(coordA, transport, nowMs = 1_000L + 60_000L, cacheDir = tempDir) as OttResult.Success
            assertTrue(withinTtl.fromCache)
            assertEquals(1, planCalls)

            activePlansA = """{"PackageInfo":[{"planid":"1","isactive":true,"packageDetail":{"providers":[{"id":"Z1","provider":"SonyLIV","name":"SonyLIV"},{"id":"Z3","provider":"NewFlix","name":"NewFlix"}]}}]}"""
            dirJson = """{"data":{"provider":[{"providerId":"200200","provider":"SonyLIV","providerName":"SonyLIV"},{"providerId":"200169","provider":"FanCode","providerName":"FanCode"},{"providerId":"900300","provider":"NewFlix","providerName":"NewFlix"}]}}"""
            val upgraded = OttRepository.fetchProviders(coordA, transport, nowMs = 1_000L + 60_000L, cacheDir = tempDir, forceRefresh = true) as OttResult.Success
            assertFalse(upgraded.fromCache)
            assertFalse(upgraded.isStaleFallback)
            assertEquals(listOf("200200", "900300"), upgraded.data.map { it.contentProviderId })

            activePlansA = """{"PackageInfo":[{"planid":"1","isactive":true,"packageDetail":{"providers":[{"id":"Z3","provider":"NewFlix","name":"NewFlix"}]}}]}"""
            val downgraded = OttRepository.fetchProviders(coordA, transport, nowMs = 1_000L + 60_000L + OttRepository.PROVIDERS_TTL_MS + 1L, cacheDir = tempDir) as OttResult.Success
            assertEquals(listOf("900300"), downgraded.data.map { it.contentProviderId })

            activePlansA = """{"PackageInfo":[]}"""
            val expired = OttRepository.fetchProviders(coordA, transport, nowMs = 1_000L + 60_000L + (2 * OttRepository.PROVIDERS_TTL_MS) + 2L, cacheDir = tempDir) as OttResult.Success
            assertTrue(expired.data.isEmpty())

            currentAccount = "crm-B"
            val accountB = OttRepository.fetchProviders(coordB, transport, nowMs = 1_000L + 60_000L + (3 * OttRepository.PROVIDERS_TTL_MS), cacheDir = tempDir) as OttResult.Success
            assertEquals(listOf("200169"), accountB.data.map { it.contentProviderId })
            assertNull(OttRepository.peekCachedProviders(coordA, tempDir)?.data?.firstOrNull())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun playbackSchemaDiagnostics_logFieldStructureWithoutExposingUrlsTokensOrBodies() {
        val sampleJson = """
            {"code":200,"message":"Open on Zee5 app to watch","data":{"deeplink":"https://secret.cdn/path?hdnea=tok999","alt":{"high":"https://cdn.example/secret.m3u8"}}}
        """.trimIndent()
        val schema = OttRepository.describePlaybackSchema(sampleJson)
        assertTrue(schema.contains("jsonCode=200"))
        assertTrue(schema.contains("msgCat=partner_app"))
        assertTrue(schema.contains("deeplink:str(nonblank)"))
        assertFalse(schema.contains("secret"))
        assertFalse(schema.contains("tok999"))
        assertFalse(schema.contains("Open on Zee5"))

        val parsed = OttRepository.parsePlaybackResponse(sampleJson, auth(), isVod = true)
        assertTrue(parsed is OttResult.Failure)
        val err = (parsed as OttResult.Failure).error
        assertTrue(err is OttError.UnsupportedContent && err.isUnrecognizedResponse)
    }

    @Test
    fun typedPlaybackModel_distinguishesDeepLinks_directMediaFormats_denials_unavailable_andUnknownSchemas() {
        val sampleAuth = auth()

        val deepLinkJson = """
            {
              "deepLinkUrl":"https://zee5.onelink.me/open?title=abc",
              "nativeDeepLinkUrl":"zee5://watch/abc?token=secret",
              "extId":"ext-1",
              "isDRM":false,
              "firstConsumption":true,
              "algoName":"default",
              "algoNumber":1,
              "ads":{"vast":"https://ads.example/vast"}
            }
        """.trimIndent()
        val deepOutcome = OttRepository.parsePlaybackOutcome(deepLinkJson, sampleAuth, isVod = true)
        assertTrue(deepOutcome is OttPlaybackResolution.PartnerDeepLink)
        deepOutcome as OttPlaybackResolution.PartnerDeepLink
        assertEquals("zee5", deepOutcome.scheme)
        assertEquals("watch", deepOutcome.host)
        assertTrue(deepOutcome.hasNativeDeepLink)

        val deepResult = OttRepository.parsePlaybackResponse(deepLinkJson, sampleAuth, isVod = true)
        assertTrue(deepResult is OttResult.Failure && deepResult.error is OttError.PartnerAppRequired)

        val dashJson = """{"mpd":{"auto":"https://cdn.partner.com/v.mpd?hdnea=st=100~exp=1999999999~acl=/*~hmac=abc"},"keyUrl":"https://tv.media.jio.com/wv"}"""
        val dashOutcome = OttRepository.parsePlaybackOutcome(dashJson, sampleAuth, isVod = true) as OttPlaybackResolution.DirectMedia
        assertEquals("DASH", dashOutcome.playback.formatLabel)
        assertEquals("widevine", dashOutcome.playback.drmScheme)
        assertEquals(1999999999L, dashOutcome.playback.tokenExpiryEpochSec)
        assertTrue(dashOutcome.playback.hasDrm)

        val hlsJson = """{"m3u8":{"auto":"https://cdn.partner.com/p.m3u8?hdnea=st=100~exp=1888888888~acl=/*~hmac=xyz"}}"""
        val hlsOutcome = OttRepository.parsePlaybackOutcome(hlsJson, sampleAuth, isVod = false) as OttPlaybackResolution.DirectMedia
        assertEquals("HLS", hlsOutcome.playback.formatLabel)
        assertNull(hlsOutcome.playback.drmScheme)
        assertEquals(1888888888L, hlsOutcome.playback.tokenExpiryEpochSec)
        assertFalse(hlsOutcome.playback.hasDrm)

        assertTrue(OttRepository.parsePlaybackOutcome("""{"code":403,"message":"No eligible plans"}""", sampleAuth, true) is OttPlaybackResolution.EntitlementDenied)
        assertTrue(OttRepository.parsePlaybackOutcome("""{"code":200,"message":"No active subscription"}""", sampleAuth, true) is OttPlaybackResolution.EntitlementDenied)
        // A stream is a stream, whatever words come with it.
        assertTrue(OttRepository.parsePlaybackOutcome("""{"code":200,"subscriptionType":"bundle","result":"https://example.cdn.jio.com/a.m3u8"}""", sampleAuth, true) is OttPlaybackResolution.DirectMedia)
        assertTrue(OttRepository.parsePlaybackOutcome("""{"code":404,"message":"Gone"}""", sampleAuth, true) is OttPlaybackResolution.ContentUnavailable)
        assertTrue(OttRepository.parsePlaybackOutcome("""{"code":415}""", sampleAuth, true) is OttPlaybackResolution.UnsupportedFormat)
        assertTrue(OttRepository.parsePlaybackOutcome("""{"code":503}""", sampleAuth, true) is OttPlaybackResolution.TransientFailure)
    }

    @Test
    fun credentialDestinationIsolation_restrictsJioAuthHeadersToTrustedJioHttpsHostsOnly() {
        val sampleAuth = auth()
        val sensitiveKeys = setOf("accesstoken", "ssotoken", "crmid", "subscriberId", "uniqueId", "deviceId", "appName")

        // 1. Third-party HTTPS DRM license host must NOT receive Jio account credentials
        val externalDrmJson = """{"mpd":{"auto":"https://cdn.partner.com/movie.mpd?hdnea=tok1"},"keyUrl":"https://drm.lionsgate.example/license"}"""
        val externalRes = (OttRepository.parsePlaybackResponse(externalDrmJson, sampleAuth, true) as OttResult.Success).data
        for (key in sensitiveKeys) {
            assertFalse("External DRM headers must not contain $key", externalRes.streamData.licenseHeaders.containsKey(key))
            assertFalse("CDN headers must not contain $key", externalRes.streamData.headers.containsKey(key))
        }

        // 2. Cleartext HTTP and lookalike jio.com hosts must NOT receive credentials
        assertFalse(OttRepository.isTrustedJioCredentialHost("http://tv.media.jio.com/wv"))
        assertFalse(OttRepository.isTrustedJioCredentialHost("https://evil-jio.com/wv"))
        assertFalse(OttRepository.isTrustedJioCredentialHost("https://jio.com.evil.com/wv"))
        val httpHeaders = OttRepository.buildScopedLicenseHeaders("http://tv.media.jio.com/wv", sampleAuth, "tok1")
        for (key in sensitiveKeys) {
            assertFalse(httpHeaders.containsKey(key))
        }

        // 3. Trusted HTTPS Jio license host receives scoped credentials
        assertTrue(OttRepository.isTrustedJioCredentialHost("https://jio.com/wv"))
        assertTrue(OttRepository.isTrustedJioCredentialHost("https://tv.media.jio.com/wv"))
        val jioHeaders = OttRepository.buildScopedLicenseHeaders("https://tv.media.jio.com/wv", sampleAuth, "tok1")
        assertEquals(sampleAuth.authToken, jioHeaders["accesstoken"])
        assertEquals(sampleAuth.ssoToken, jioHeaders["ssotoken"])
        assertEquals(sampleAuth.crmid, jioHeaders["crmid"])
    }

    @Test
    fun defaultTransport_disablesRedirectFollowing() = runTest {
        val field = OttRepository::class.java.getDeclaredField("defaultTransport")
        field.isAccessible = true
        val transport = field.get(OttRepository) as OttRepository.HttpTransport

        val loopback = InetAddress.getByName("127.0.0.1")
        var redirectTargetHit = false
        ServerSocket(0, 1, loopback).use { targetServer ->
            ServerSocket(0, 1, loopback).use { originServer ->
                val targetThread = thread(isDaemon = true) {
                    runCatching {
                        targetServer.soTimeout = 1_500
                        targetServer.accept().use {
                            redirectTargetHit = true
                        }
                    }
                }
                val originThread = thread(isDaemon = true) {
                    originServer.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val resp = "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:${targetServer.localPort}/steal\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                        socket.getOutputStream().flush()
                    }
                }

                val response = transport.get("http://127.0.0.1:${originServer.localPort}/test", emptyMap())
                originThread.join(1_500)
                targetThread.interrupt()

                assertEquals(302, response.code)
                assertFalse("defaultTransport must not follow HTTP redirects", redirectTargetHit)
            }
        }
    }

    @Test
    fun genericDisambiguation_resolvesDuplicateDirectoryEntriesWithoutNumericBias_andRetainsAmbiguityWhenUnverifiable() = runTest {
        val plansJson = """{"PackageInfo":[{"planid":"1","isactive":true,"packageDetail":{"providers":[{"id":"Z500","provider":"Chaupal","name":"Chaupal"}]}}]}"""
        val dirJson = """
            {"data":{"provider":[
              {"providerId":"200191","provider":"Chaupal","providerName":"Chaupal"},
              {"providerId":"64fb1c0dfa0b1d493a1a9e73","provider":"Chaupal","providerName":"Chaupal"}
            ]}}
        """.trimIndent()

        var numericPlayable = false
        val hexPlayable = true
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                url.contains("/userservice/apis/v1/plans") -> OttRepository.HttpResponse(200, plansJson)
                url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, dirJson)
                url.contains("/apis/browse/provider/200191") ->
                    if (numericPlayable) OttRepository.HttpResponse(200, """{"data":[{"id":"m1","content_title":"Film","stream_type":"vod","content_id":"c1","sub_category_id":"sc1"}]}""")
                    else OttRepository.HttpResponse(200, """{"data":[]}""")
                url.contains("/apis/browse/provider/64fb1c0dfa0b1d493a1a9e73") ->
                    if (hexPlayable) OttRepository.HttpResponse(200, """{"data":[{"id":"m2","content_title":"Film 2","stream_type":"vod","content_id":"c2","sub_category_id":"sc2"}]}""")
                    else OttRepository.HttpResponse(404, "{}")
                else -> OttRepository.HttpResponse(200, "{}")
            }
        }

        val hexWins = (OttRepository.fetchProviders(fakeAuthCoordinator(), transport, nowMs = 1_000L, forceRefresh = true) as OttResult.Success).data
        assertEquals(listOf("64fb1c0dfa0b1d493a1a9e73"), hexWins.map { it.contentProviderId })

        OttRepository.clearAccountCache()
        numericPlayable = true
        val stillAmbiguous = (OttRepository.fetchProviders(fakeAuthCoordinator(), transport, nowMs = 2_000L, forceRefresh = true) as OttResult.Success).data
        assertNull(stillAmbiguous.single().contentProviderId)
        assertFalse(stillAmbiguous.single().isResolved)
        assertTrue(stillAmbiguous.single().isAmbiguous)

        val notFoundTransport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>) = OttRepository.HttpResponse(404, "")
            override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String) = OttRepository.HttpResponse(404, """{"message":"missing"}""")
        }
        val item = OttCatalogItem("1", "Missing", null, null, null, OttStreamType.VOD, "200", null, "c1", "s1")
        val nfRes = OttRepository.resolvePlayback(fakeAuthCoordinator(), notFoundTransport, item)
        assertTrue(nfRes is OttResult.Failure && nfRes.error is OttError.ContentUnavailable)
    }

    @Test
    fun phase542_preservesSignedLicenseUrl_isolatesCrossHostToken_andPreservesPartnerHeaders() {
        val sampleAuth = auth()
        val json = """
            {
              "mpd": {"auto": "https://cdn.partner.com/stream.mpd?hdnea=tok123&exp=999"},
              "keyUrl": "https://liopva2c.anycast.nagra.com/wv?token=abc&tenant=xy",
              "drmHeaders": {"nv-authorizations": "partner-jwt", "accesstoken": "should-strip"}
            }
        """.trimIndent()
        val parsed = (OttRepository.parsePlaybackResponse(json, sampleAuth, isVod = true) as OttResult.Success).data
        assertEquals("https://cdn.partner.com/stream.mpd?hdnea=tok123&exp=999", parsed.streamData.streamUrl)
        assertEquals("https://liopva2c.anycast.nagra.com/wv?token=abc&tenant=xy", parsed.streamData.licenseUrl)
        assertFalse(parsed.streamUrlModified)
        assertFalse(parsed.licenseUrlModified)
        assertEquals("partner-jwt", parsed.streamData.licenseHeaders["nv-authorizations"])
        assertFalse(parsed.streamData.licenseHeaders.containsKey("accesstoken"))
        assertFalse(parsed.streamData.licenseHeaders.containsKey("Cookie"))
        assertEquals("hdnea,exp", OttRepository.describeQueryParamNames(parsed.streamData.streamUrl))
        assertEquals("token,tenant", OttRepository.describeQueryParamNames(parsed.streamData.licenseUrl))
        assertTrue(parsed.partnerAuthFields.contains("drmHeaders"))
    }

    @Test
    fun phase542_equivalentAliasesDeduplicate_andDistinctExplicitCataloguesPreserveOriginalItemProviderIds() = runTest {
        val aliasPlans = """{"PackageInfo":[{"planid":"1","isactive":true,"packageDetail":{"providers":[{"id":"Z500","provider":"Chaupal","name":"Chaupal"}]}}]}"""
        val aliasDir = """
            {"data":{"provider":[
              {"providerId":"200191","provider":"Chaupal","providerName":"Chaupal"},
              {"providerId":"64fb1c0dfa0b1d493a1a9e73","provider":"Chaupal","providerName":"Chaupal","filters":[{"filterName":"genre","values":[{"key":"drama","value":"Drama"}]}]}
            ]}}
        """.trimIndent()
        val sharedItems = """{"data":[{"id":"m1","content_title":"Film 1","stream_type":"vod","content_id":"c1","sub_category_id":"sc1","extId":"ext-1"}]}"""
        val aliasTransport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                url.contains("/userservice/apis/v1/plans") -> OttRepository.HttpResponse(200, aliasPlans)
                url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, aliasDir)
                url.contains("/apis/browse/provider/") -> OttRepository.HttpResponse(200, sharedItems)
                else -> OttRepository.HttpResponse(200, "{}")
            }
        }
        val aliasResolved = (OttRepository.fetchProviders(fakeAuthCoordinator(), aliasTransport, nowMs = 1_000L, forceRefresh = true) as OttResult.Success).data.single()
        assertEquals("64fb1c0dfa0b1d493a1a9e73", aliasResolved.contentProviderId)
        assertTrue(aliasResolved.additionalContentProviderIds.isEmpty())
        assertFalse(aliasResolved.isAmbiguous)

        OttRepository.clearAccountCache()
        val multiPlans = """{"PackageInfo":[{"planid":"1","isactive":true,"packageDetail":{"providers":[{"id":"302","providerId":"301","provider":"PartnerX","name":"PartnerX"}]}}]}"""
        val multiDir = """
            {"data":{"provider":[
              {"providerId":"301","provider":"PartnerX Main","providerName":"PartnerX Main"},
              {"providerId":"302","provider":"PartnerX Extra","providerName":"PartnerX Extra"}
            ]}}
        """.trimIndent()
        val multiTransport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                url.contains("/userservice/apis/v1/plans") -> OttRepository.HttpResponse(200, multiPlans)
                url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, multiDir)
                url.contains("/apis/browse/provider/301") -> OttRepository.HttpResponse(
                    200,
                    """{"data":[{"id":"a1","content_title":"Show A","stream_type":"vod","content_id":"ca1","sub_category_id":"s1"}]}""",
                )
                url.contains("/apis/browse/provider/302") -> OttRepository.HttpResponse(
                    200,
                    """{"data":[{"id":"b1","content_title":"Show B","stream_type":"vod","content_id":"cb1","sub_category_id":"s2"}]}""",
                )
                else -> OttRepository.HttpResponse(200, "{}")
            }
        }
        val multiResolved = (OttRepository.fetchProviders(fakeAuthCoordinator(), multiTransport, nowMs = 2_000L, forceRefresh = true) as OttResult.Success).data.single()
        assertEquals("301", multiResolved.contentProviderId)
        assertEquals(listOf("302"), multiResolved.additionalContentProviderIds)
        assertEquals(listOf("301", "302"), multiResolved.allContentProviderIds)
        assertFalse(multiResolved.isAmbiguous)
        val distinctItemsA = (OttRepository.fetchCatalogPage(fakeAuthCoordinator(), multiTransport, "301", nowMs = 2_000L) as OttResult.Success).data.items
        val distinctItemsB = (OttRepository.fetchCatalogPage(fakeAuthCoordinator(), multiTransport, "302", nowMs = 2_000L) as OttResult.Success).data.items
        assertEquals("301", distinctItemsA.single().providerId)
        assertEquals("302", distinctItemsB.single().providerId)
        assertFalse(OttRepository.areEquivalentCatalogueSamples(distinctItemsA, distinctItemsB))
    }

    @Test
    fun phase542_partnerDeepLinkIsPerTitle_andDoesNotBlockDirectMediaOnOtherTitles() {
        val sampleAuth = auth()
        val deepLinkJson = """{"deepLinkUrl":"https://partner.example/watch/1","nativeDeepLinkUrl":"partner://watch/1","isDRM":true}"""
        val directJson = """{"bitrates":{"auto":"https://cdn.partner.com/trailer.m3u8?hdnea=tok9"}}"""
        val res1 = OttRepository.parsePlaybackOutcome(deepLinkJson, sampleAuth, isVod = true)
        val res2 = OttRepository.parsePlaybackOutcome(directJson, sampleAuth, isVod = true)
        assertTrue(res1 is OttPlaybackResolution.PartnerDeepLink)
        assertTrue(res2 is OttPlaybackResolution.DirectMedia)
    }

    @Test
    fun phase543_nagraNvAuthorizations_scopedToLicenseHeadersOnly_withoutJioCredentialsOrUrlMutation() {
        val sampleAuth = auth()
        val json = """
            {
              "mpd": {"auto": "https://cdn.partner.example/manifest.mpd?hdnea=tok99"},
              "keyUrl": "https://liopva2c.anycast.nagra.com/wvls/contentlicenseservice/v1/licenses",
              "nvAuthorizations": "nagra-jwt-token-xyz",
              "isDRM": true
            }
        """.trimIndent()
        val parsed = (OttRepository.parsePlaybackResponse(json, sampleAuth, isVod = true) as OttResult.Success).data
        assertEquals("https://liopva2c.anycast.nagra.com/wvls/contentlicenseservice/v1/licenses", parsed.streamData.licenseUrl)
        assertFalse(parsed.licenseUrlModified)
        assertEquals("nagra-jwt-token-xyz", parsed.streamData.licenseHeaders["nv-authorizations"])
        assertFalse(parsed.streamData.headers.containsKey("nv-authorizations"))
        assertFalse(parsed.streamData.licenseHeaders.containsKey("accesstoken"))
        assertFalse(parsed.streamData.licenseHeaders.containsKey("Cookie"))
        assertTrue(parsed.partnerAuthFields.contains("nvAuthorizations"))
    }

    @Test
    fun phase543_ambiguousDisjointNameMatchedCandidates_allowBrowsingWithoutClaimingVerifiedEntitlement() = runTest {
        val plansJson = """{"PackageInfo":[{"planid":"1","isactive":true,"packageDetail":{"providers":[{"id":"Z500","provider":"Chaupal","name":"Chaupal"}]}}]}"""
        val dirJson = """
            {"data":{"provider":[
              {"providerId":"200191","provider":"Chaupal","providerName":"Chaupal"},
              {"providerId":"64fb1c0dfa0b1d493a1a9e73","provider":"Chaupal","providerName":"Chaupal"}
            ]}}
        """.trimIndent()
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse = when {
                url.contains("/userservice/apis/v1/plans") -> OttRepository.HttpResponse(200, plansJson)
                url.contains("/cnf/provider") -> OttRepository.HttpResponse(200, dirJson)
                url.contains("/apis/browse/provider/200191") -> OttRepository.HttpResponse(
                    200,
                    """{"data":[{"id":"m1","content_title":"Film 1","stream_type":"vod","content_id":"c1","sub_category_id":"sc1"}]}""",
                )
                url.contains("/apis/browse/provider/64fb1c0dfa0b1d493a1a9e73") -> OttRepository.HttpResponse(
                    200,
                    """{"data":[{"id":"m2","content_title":"Film 2","stream_type":"vod","content_id":"c2","sub_category_id":"sc2"}]}""",
                )
                else -> OttRepository.HttpResponse(200, "{}")
            }
        }
        val provider = (OttRepository.fetchProviders(fakeAuthCoordinator(), transport, nowMs = 3_000L, forceRefresh = true) as OttResult.Success).data.single()
        assertNull(provider.contentProviderId)
        assertFalse(provider.isResolved)
        assertTrue(provider.isAmbiguous)
        assertTrue(provider.isBrowsable)
        assertEquals(listOf("200191", "64fb1c0dfa0b1d493a1a9e73"), provider.candidateContentProviderIds)
        assertEquals(listOf("200191", "64fb1c0dfa0b1d493a1a9e73"), provider.allContentProviderIds)
    }

    @Test
    fun phase56_safeErrorBodyAndTokenShape_neverExposeSecrets() {
        val jwtPayload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"sub":"secret-user","exp":1900000000,"headerName":"secret-val"}""".toByteArray())
        val fakeJwt = "eyJhbGciOiJIUzI1NiJ9.$jwtPayload.sigsecret"
        val shape = OttRepository.describeTokenShape(fakeJwt)
        assertEquals("jwt(claims=[exp,headerName,sub])", shape)
        assertFalse(shape.contains("secret-user"))
        assertFalse(shape.contains("secret-val"))
        assertFalse(shape.contains("sigsecret"))

        val errSummary = com.fenyx.jtv.player.classifySafeErrorBody("""{"message":"Unauthorized: missing playback token","code":401}""".toByteArray())
        assertEquals("errType=json errJsonKeys=[message,code] errCode=401 errCat=missing_token", errSummary)
        assertFalse(errSummary.contains("Unauthorized: missing playback token"))

        val accessDeniedSummary = com.fenyx.jtv.player.classifySafeErrorBody("""{"code":401,"message":"Access Denied"}""".toByteArray())
        assertEquals("errType=json errJsonKeys=[code,message] errCode=401 errCat=access_denied", accessDeniedSummary)
        assertFalse(accessDeniedSummary.contains("Access Denied"))

        val tokenReqSummary = com.fenyx.jtv.player.classifySafeErrorBody("""{"code":1001,"message":"Token not provided"}""".toByteArray())
        assertEquals("errType=json errJsonKeys=[code,message] errCode=1001 errCat=token_required", tokenReqSummary)

        val strCodeKnown = com.fenyx.jtv.player.classifySafeErrorBody("""{"code":"TOKEN_MISSING","message":"Not authorized"}""".toByteArray())
        assertEquals("errType=json errJsonKeys=[code,message] errCode=token_missing errCat=missing_token", strCodeKnown)
        val strCodeUnknown = com.fenyx.jtv.player.classifySafeErrorBody("""{"code":"CUSTOM_XYZ","message":"Auth failed"}""".toByteArray())
        assertEquals("errType=json errJsonKeys=[code,message] errCode=str_len_10 errCat=auth_failed", strCodeUnknown)
        assertFalse(strCodeUnknown.contains("CUSTOM_XYZ"))
    }

    @Test
    fun phase58_deepLinkDiagnostics_captureIntentEncodedNestedAndAuthKeysSafely() {
        val encodedWeb = "https%3A%2F%2Fwww.sunnxt.com%2Fwatch%3Fid%3D999%26token%3Dsecret_tok%26redirect%3Dhttps%3A%2F%2Fapp.sunnxt.com%2Fplay"
        val intentUri = "intent://play/999?ssoToken=secret_sso&utm=1#Intent;scheme=sunnxt;package=com.suntv.sunnxt;S.authTicket=secret_tkt;end"
        val json = """
            {
              "deepLinkUrl": "$encodedWeb",
              "nativeDeepLinkUrl": "$intentUri",
              "extId": "sun-999",
              "isDRM": true,
              "algoName": "partner"
            }
        """.trimIndent()

        val outcome = OttRepository.parsePlaybackOutcome(json, auth(), isVod = true) as OttPlaybackResolution.PartnerDeepLink
        assertEquals("sunnxt", outcome.scheme)
        assertEquals("play", outcome.host)

        val extra = OttRepository.describeExtraPlaybackMetadata(json)
        assertTrue(extra.contains("deepLink={type=str len=${encodedWeb.length} scheme=https host=www.sunnxt.com qKeys=[id,token,redirect] encoded=true isIntent=false pkg=none hasFragment=false hasNestedUrl=true authKeys=[token]}"))
        assertTrue(extra.contains("nativeDeepLink={type=str len=${intentUri.length} scheme=intent intentScheme=sunnxt host=play qKeys=[ssoToken,utm] encoded=false isIntent=true pkg=com.suntv.sunnxt hasFragment=true hasNestedUrl=false authKeys=[ssoToken,authTicket]}"))
        assertFalse(extra.contains("secret_tok"))
        assertFalse(extra.contains("secret_sso"))
        assertFalse(extra.contains("secret_tkt"))
    }

    @Test
    fun phaseD_ownerCancelled_activeWaiterRetriesAndSucceeds() = runTest {
        OttRepository.clearAccountCache()
        var calls = 0
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                if (calls == 1) {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                }
                return OttRepository.HttpResponse(
                    200,
                    """{"data":[{"id":"m1","title":"Recovered","stream_type":"vod","content_id":"c1","sub_category_id":"s1"}]}"""
                )
            }
        }
        val coord = fakeAuthCoordinator()
        val owner = launch {
            OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L)
        }
        firstStarted.await()
        val waiter = async {
            OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L)
        }
        // Ensure waiter is deterministically suspended on existing.await() before cancelling owner.
        testScheduler.runCurrent()
        owner.cancelAndJoin()
        val waiterRes = waiter.await()
        assertTrue(waiterRes is OttResult.Success)
        assertEquals("Recovered", (waiterRes as OttResult.Success).data.items.first().title)
        assertEquals(2, calls)
    }

    @Test
    fun phaseD_ownerTimeout_activeWaiterRetriesAndSucceeds() = runTest {
        OttRepository.clearAccountCache()
        var calls = 0
        val firstStarted = CompletableDeferred<Unit>()
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>) = OttRepository.HttpResponse(404, "")
            override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): OttRepository.HttpResponse {
                calls++
                if (calls == 1) {
                    firstStarted.complete(Unit)
                    delay(200)
                } else {
                    delay(10)
                }
                return OttRepository.HttpResponse(200, """{"code":200,"result":"https://cdn.example.com/ok.mpd","isDrm":false}""")
            }
        }
        val item = OttCatalogItem("m1", "Movie", null, null, null, OttStreamType.VOD, "200", null, "c1", "s1")
        val coord = fakeAuthCoordinator()
        val owner = async {
            OttRepository.resolvePlayback(coord, transport, item, nowMillis = 1_000L, timeoutMs = 50L)
        }
        firstStarted.await()
        val waiter = async {
            OttRepository.resolvePlayback(coord, transport, item, nowMillis = 1_000L, timeoutMs = 5_000L)
        }
        testScheduler.runCurrent()
        val ownerRes = owner.await()
        val waiterRes = waiter.await()
        assertTrue(ownerRes is OttResult.Failure)
        assertTrue(waiterRes is OttResult.Success)
        assertEquals(2, calls)
    }

    @Test
    fun phaseD_individualWaiterCancelled_ownerAndOtherWaiterSucceed() = runTest {
        OttRepository.clearAccountCache()
        var calls = 0
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                started.complete(Unit)
                release.await()
                return OttRepository.HttpResponse(
                    200,
                    """{"data":[{"id":"m1","title":"Shared","stream_type":"vod","content_id":"c1","sub_category_id":"s1"}]}"""
                )
            }
        }
        val coord = fakeAuthCoordinator()
        val owner = async { OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L) }
        started.await()
        val cancelledWaiter = launch { OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L) }
        val activeWaiter = async { OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L) }
        // Advance current virtual time so both waiters register on existing.await() before cancelling one.
        testScheduler.runCurrent()
        cancelledWaiter.cancelAndJoin()
        release.complete(Unit)
        assertTrue(owner.await() is OttResult.Success)
        assertTrue(activeWaiter.await() is OttResult.Success)
        assertEquals(1, calls)
    }

    @Test
    fun phaseD_allCancelled_cleansMapAndSubsequentCallSucceeds() = runTest {
        OttRepository.clearAccountCache()
        var calls = 0
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                if (calls == 1) {
                    started.complete(Unit)
                    never.await()
                }
                return OttRepository.HttpResponse(
                    200,
                    """{"data":[{"id":"m2","title":"Fresh","stream_type":"vod","content_id":"c2","sub_category_id":"s2"}]}"""
                )
            }
        }
        val coord = fakeAuthCoordinator()
        val owner = launch { OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L) }
        started.await()
        val waiter = launch { OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L) }
        testScheduler.runCurrent()
        waiter.cancelAndJoin()
        owner.cancelAndJoin()

        val next = OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L)
        assertTrue(next is OttResult.Success)
        assertEquals(2, calls)
    }

    @Test
    fun phaseD_failureThenRetry_doesNotPoisonSubsequentCall() = runTest {
        OttRepository.clearAccountCache()
        var calls = 0
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                if (calls == 1) return OttRepository.HttpResponse(404, "not found")
                return OttRepository.HttpResponse(
                    200,
                    """{"data":[{"id":"m1","title":"OkAfterFail","stream_type":"vod","content_id":"c1","sub_category_id":"s1"}]}"""
                )
            }
        }
        val coord = fakeAuthCoordinator()
        val first = OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L)
        assertTrue(first is OttResult.Failure)
        val second = OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L)
        assertTrue(second is OttResult.Success)
        assertEquals(2, calls)
    }

    @Test
    fun phaseD_accountSwitchIsolatesInFlightAndRejectsStaleGeneration() = runTest {
        OttRepository.clearAccountCache()
        var current = auth(crmid = "crm-1", token = "tok-1")
        val coord = object : OttRepository.AuthCoordinator {
            override suspend fun currentAuth() = current
            override suspend fun refreshAuth(failedToken: String?) = current
        }
        var calls = 0
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>) = OttRepository.HttpResponse(404, "")
            override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): OttRepository.HttpResponse {
                calls++
                if (calls == 1) {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                }
                return OttRepository.HttpResponse(200, """{"code":200,"result":"https://cdn.example.com/v$calls.mpd","isDrm":false}""")
            }
        }
        val item = OttCatalogItem("m1", "Movie", null, null, null, OttStreamType.VOD, "200", null, "c1", "s1")
        val firstJob = async { OttRepository.resolvePlayback(coord, transport, item, nowMillis = 1_000L) }
        firstStarted.await()

        // Switch account while first request is in flight.
        current = auth(crmid = "crm-2", token = "tok-2")
        val secondRes = OttRepository.resolvePlayback(coord, transport, item, nowMillis = 1_000L)
        releaseFirst.complete(Unit)
        val firstRes = firstJob.await()

        assertEquals(2, calls)
        assertTrue(secondRes is OttResult.Success)
        assertTrue(firstRes is OttResult.Failure)
        assertTrue((firstRes as OttResult.Failure).error is OttError.AuthExpired)
    }

    @Test
    fun phaseEA_scopedStreamHeaders_doesNotLeakHdneaToThirdPartyHost() = runTest {
        OttRepository.clearAccountCache()
        val item = OttCatalogItem("v1", "Movie", null, null, null, OttStreamType.VOD, "200", null, "c1", "s1")
        val json = """
            {
              "result": "https://partner-cdn.example.com/stream/index.mpd",
              "m3u8": { "auto": "https://jiotvmblive.cdn.jio.com/fallback/index.m3u8?__hdnea__=st=1~exp=2~hmac=SECRET" },
              "keyUrl": "https://lic.partner.example.com/wv",
              "nvAuthorizations": "nv-secret-123",
              "isDrm": true
            }
        """.trimIndent()
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>) = OttRepository.HttpResponse(404, "")
            override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String) =
                OttRepository.HttpResponse(200, json)
        }
        val res = (OttRepository.resolvePlayback(fakeAuthCoordinator(), transport, item, nowMillis = 1_000L) as OttResult.Success).data
        assertFalse(res.streamData.streamUrl.contains("__hdnea__"))
        assertNull(res.streamData.headers["Cookie"])
        assertEquals("nv-secret-123", res.streamData.licenseHeaders["nv-authorizations"])

        // Trusted Jio host and same-host CDN still receive Cookie: __hdnea__.
        assertEquals(
            "__hdnea__=tok",
            OttRepository.buildScopedStreamHeaders("https://jiotvmblive.cdn.jio.com/x.m3u8", "tok", "other.example")["Cookie"]
        )
        assertEquals(
            "__hdnea__=tok",
            OttRepository.buildScopedStreamHeaders("https://cdn.example.com/x.m3u8", "tok", "cdn.example.com")["Cookie"]
        )
        assertNull(
            OttRepository.buildScopedStreamHeaders("https://partner.example.com/x.m3u8", "tok", "cdn.example.com")["Cookie"]
        )
    }

    @Test
    fun phaseF_jioClock_usedForPlaybackDatesAndJwtExpiryWhenDeviceClockSkewed() = runTest {
        OttRepository.clearAccountCache()
        // Simulate box clock running ~2 hours behind Jio server time.
        val futureServerMs = System.currentTimeMillis() + 7_200_000L
        JioClock.learn(futureServerMs)
        try {
            var capturedBody = ""
            val transport = object : OttRepository.HttpTransport {
                override suspend fun get(url: String, headers: Map<String, String>) = OttRepository.HttpResponse(404, "")
                override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): OttRepository.HttpResponse {
                    capturedBody = formBody
                    return OttRepository.HttpResponse(200, """{"code":200,"result":"https://cdn.example.com/ok.mpd","isDrm":false}""")
                }
            }
            val item = OttCatalogItem("v1", "Movie", null, null, null, OttStreamType.VOD, "200", null, "c1", "s1")
            val res = OttRepository.resolvePlayback(fakeAuthCoordinator(), transport, item)
            assertTrue(res is OttResult.Success)

            val expectedSdf = java.text.SimpleDateFormat("yyyyMMdd'T'HHmm", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }
            val expectedPrefix = java.net.URLEncoder.encode(expectedSdf.format(java.util.Date(JioClock.nowMs())), "UTF-8")
            assertTrue("Expected begin near JioClock ($expectedPrefix) in $capturedBody", capturedBody.contains("begin=$expectedPrefix"))

            // JWT exp = raw System.currentTimeMillis()/1000 + 60 -> valid on raw clock, expired on +2h JioClock.
            val expSec = System.currentTimeMillis() / 1000L + 60L
            val header = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"HS256"}""".toByteArray())
            val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":$expSec}""".toByteArray())
            val jwt = "$header.$payload.sig"
            val extra = OttRepository.describeExtraPlaybackMetadata("""{"playbackToken":"$jwt"}""")
            assertTrue("Expected expired under JioClock: $extra", extra.contains("playbackTokenTimeStatus=expired"))
        } finally {
            JioClock.learn(System.currentTimeMillis())
        }
    }

    @Test
    fun ottAudioLanguages_parsesNormalizesDeduplicatesAndTracksOriginal() {
        // Structured array with duplicate normalized aliases + original marker
        val structured = mapOf(
            "audio_languages" to listOf(
                mapOf("name" to "hin", "isOriginal" to "true"),
                mapOf("code" to "en-IN", "label" to "English"),
                mapOf("name" to "Hindi"),
                "Tamil, tel",
            )
        )
        val parsed = OttRepository.parseOttAudioLanguages(structured, null, null)
        assertEquals(listOf("hi", "en", "ta", "te"), parsed.map { it.code })
        assertEquals(listOf("Hindi", "English", "Tamil", "Telugu"), parsed.map { it.label })
        assertTrue(parsed.first { it.code == "hi" }.isOriginal)
        assertEquals(2, parsed.first { it.code == "hi" }.trackCount)
        assertFalse(parsed.first { it.code == "en" }.isOriginal)

        // Single string + missing metadata
        val single = OttRepository.parseOttAudioLanguages(mapOf("language" to "eng (Original)"), null, null)
        assertEquals(1, single.size)
        assertEquals("en", single[0].code)
        assertTrue(single[0].isOriginal)
        assertTrue(OttRepository.parseOttAudioLanguages(emptyMap(), null, null).isEmpty())
    }

    @Test
    fun scopedHeadersAndRedirects_withholdCredentialsAndCookiesFromUnrelatedHosts() {
        val rawHeaders = mapOf(
            "User-Agent" to "plaYtv/7.1.8",
            "accesstoken" to "tok_syn_1",
            "ssotoken" to "sso_syn_2",
            "crmid" to "crm_syn_3",
            "nv-authorizations" to "nv_syn_4",
            "Cookie" to "__hdnea__=st=1~exp=9999999999~hmac=syn",
            "X-Custom" to "keep",
        )
        // Same non-Jio source host: Cookie allowed, Jio auth headers stripped; partner DRM header kept for license call.
        val sameHost = OttRepository.filterScopedRequestHeaders(
            targetUrl = "https://partner-cdn.example/seg1.m4s",
            headers = rawHeaders,
            sourceHost = "partner-cdn.example",
        )
        assertTrue(sameHost.containsKey("Cookie"))
        assertEquals("keep", sameHost["X-Custom"])
        assertFalse(sameHost.containsKey("accesstoken"))
        assertFalse(sameHost.containsKey("ssotoken"))
        assertEquals("nv_syn_4", sameHost["nv-authorizations"])

        // Unrelated third-party host: BOTH Cookie and all Jio auth headers stripped; partner license header preserved.
        val unrelated = OttRepository.filterScopedRequestHeaders(
            targetUrl = "https://other.example/key.bin",
            headers = rawHeaders,
            sourceHost = "partner-cdn.example",
        )
        assertFalse(unrelated.containsKey("Cookie"))
        assertFalse(unrelated.containsKey("accesstoken"))
        assertFalse(unrelated.containsKey("ssotoken"))
        assertFalse(unrelated.containsKey("crmid"))
        assertEquals("nv_syn_4", unrelated["nv-authorizations"])
        assertEquals("keep", unrelated["X-Custom"])

        // Trusted Jio host: allowed.
        assertTrue(OttRepository.shouldSendScopedHdnea("https://jiotvbpkmob.cdn.jio.com/a.m3u8", "partner-cdn.example"))
        assertFalse(OttRepository.shouldSendScopedHdnea("https://other.example/a.m3u8", "partner-cdn.example"))

        // Cross-host redirect to non-Jio host strips all sensitive headers.
        val afterRedirect = OttRepository.filterCrossHostRedirectHeaders(
            originalHost = "partner-cdn.example",
            hopUrl = "https://evil.example/redirected.ts",
            headers = rawHeaders,
        )
        assertFalse(afterRedirect.containsKey("Cookie"))
        assertFalse(afterRedirect.containsKey("accesstoken"))
        assertFalse(afterRedirect.containsKey("nv-authorizations"))
        assertEquals("keep", afterRedirect["X-Custom"])

        // Cross-host redirect to trusted Jio CDN preserves headers.
        val jioRedirect = OttRepository.filterCrossHostRedirectHeaders(
            originalHost = "jiotvbpkmob.cdn.jio.com",
            hopUrl = "https://jiotvmblive.cdn.jio.com/seg.ts",
            headers = rawHeaders,
        )
        assertTrue(jioRedirect.containsKey("Cookie"))
    }

    @Test
    fun netClient_crossHostRedirect_stripsSensitiveHeadersAndCookies_endToEnd() {
        val received = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()
        val targetServer = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val originServer = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val targetPort = targetServer.address.port
        val originPort = originServer.address.port

        fun capture(key: String, ex: com.sun.net.httpserver.HttpExchange) {
            received[key] = ex.requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.joinToString(",") }
        }

        targetServer.createContext("/target") { ex ->
            capture("target", ex)
            ex.requestBody.use { it.readBytes() }
            val body = "ok".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        originServer.createContext("/same") { ex ->
            capture("same", ex)
            val body = "same-ok".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        originServer.createContext("/redir-cross") { ex ->
            capture("redir-cross", ex)
            ex.responseHeaders.add("Location", "http://localhost:$targetPort/target")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        originServer.createContext("/redir-same") { ex ->
            capture("redir-same", ex)
            ex.responseHeaders.add("Location", "http://127.0.0.1:$originPort/same")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }

        targetServer.start()
        originServer.start()
        try {
            fun buildReq(url: String) = okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", "plaYtv/7.1.8")
                .header("Cookie", "__hdnea__=st=1~exp=9999999999~hmac=syn_cookie")
                .header("accesstoken", "tok_syn_1")
                .header("ssotoken", "sso_syn_2")
                .header("crmid", "crm_syn_3")
                .header("subscriberId", "sub_syn_4")
                .header("uniqueId", "uniq_syn_5")
                .header("deviceId", "dev_syn_6")
                .header("userId", "uid_syn_7")
                .header("nv-authorizations", "nv_syn_8")
                .header("X-Custom", "keep")
                .build()

            // 1. OTT client: same-origin request keeps headers intact.
            Net.ottClient.newCall(buildReq("http://127.0.0.1:$originPort/same")).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("same-ok", resp.body?.string())
            }
            val sameHdrs = received.getValue("same")
            assertEquals("__hdnea__=st=1~exp=9999999999~hmac=syn_cookie", sameHdrs["cookie"])
            assertEquals("tok_syn_1", sameHdrs["accesstoken"])
            assertEquals("keep", sameHdrs["x-custom"])

            // 2. OTT client: cross-host redirect (127.0.0.1 -> localhost) strips ALL sensitive credentials & cookies.
            received.clear()
            Net.ottClient.newCall(buildReq("http://127.0.0.1:$originPort/redir-cross")).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("ok", resp.body?.string())
            }
            val targetHdrs = received.getValue("target")
            for (forbidden in OttRepository.SCOPED_SENSITIVE_HEADERS) {
                assertFalse("Header $forbidden must be stripped on OTT cross-host redirect", targetHdrs.containsKey(forbidden))
            }
            assertEquals("keep", targetHdrs["x-custom"])

            // 3. OTT client: same-host redirect preserves Cookie and ordinary headers.
            received.clear()
            Net.ottClient.newCall(buildReq("http://127.0.0.1:$originPort/redir-same")).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("same-ok", resp.body?.string())
            }
            val afterSameRedir = received.getValue("same")
            assertEquals("__hdnea__=st=1~exp=9999999999~hmac=syn_cookie", afterSameRedir["cookie"])
            assertEquals("keep", afterSameRedir["x-custom"])

            // 4. Shared non-OTT client (upstream 0d03521 parity): no OTT interceptor attached, so
            //    ordinary headers/Cookie/Referer/Origin/User-Agent follow default OkHttp redirect behaviour.
            received.clear()
            val playlistReq = okhttp3.Request.Builder()
                .url("http://127.0.0.1:$originPort/redir-cross")
                .header("User-Agent", "CustomPlayer/1.0")
                .header("Referer", "https://playlist.example/")
                .header("Origin", "https://playlist.example")
                .header("Cookie", "session=user_playlist_cookie")
                .header("X-Upstream-Token", "syn_upstream_tok")
                .header("X-Custom", "playlist-ok")
                .build()
            Net.client.newCall(playlistReq).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("ok", resp.body?.string())
            }
            val plTarget = received.getValue("target")
            assertEquals("session=user_playlist_cookie", plTarget["cookie"])
            assertEquals("https://playlist.example/", plTarget["referer"])
            assertEquals("https://playlist.example", plTarget["origin"])
            assertEquals("CustomPlayer/1.0", plTarget["user-agent"])
            assertEquals("syn_upstream_tok", plTarget["x-upstream-token"])
            assertEquals("playlist-ok", plTarget["x-custom"])

            // 5. Ordinary non-sensitive request works across hosts on both clients.
            received.clear()
            val plain = okhttp3.Request.Builder()
                .url("http://127.0.0.1:$originPort/redir-cross")
                .header("X-Custom", "plain-ok")
                .build()
            Net.client.newCall(plain).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("ok", resp.body?.string())
            }
            assertEquals("plain-ok", received.getValue("target")["x-custom"])

            // 6. Widevine DRM license POST transport (OkHttpDataSource.Factory(Net.ottClient)):
            //    preserves partner nv-authorizations on authorized license host, strips on cross-host 307 redirect.
            originServer.createContext("/lic-ok") { ex ->
                capture("lic-ok", ex)
                ex.requestBody.use { it.readBytes() }
                val body = "lic-bytes".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            originServer.createContext("/lic-redir") { ex ->
                capture("lic-redir", ex)
                ex.requestBody.use { it.readBytes() }
                ex.responseHeaders.add("Location", "http://localhost:$targetPort/target")
                ex.sendResponseHeaders(307, -1)
                ex.close()
            }
            val mediaType = "application/octet-stream".toMediaType()
            fun buildLicPost(url: String) = okhttp3.Request.Builder()
                .url(url)
                .post(byteArrayOf(1, 2, 3, 4).toRequestBody(mediaType))
                .header("nv-authorizations", "nv_drm_syn")
                .header("Cookie", "__hdnea__=st=1~exp=9999999999~hmac=syn_lic")
                .header("accesstoken", "jio_tok_syn")
                .header("X-Custom", "drm-keep")
                .build()

            received.clear()
            Net.ottClient.newCall(buildLicPost("http://127.0.0.1:$originPort/lic-ok")).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("lic-bytes", resp.body?.string())
            }
            val licOkHdrs = received.getValue("lic-ok")
            assertEquals("nv_drm_syn", licOkHdrs["nv-authorizations"])
            assertEquals("__hdnea__=st=1~exp=9999999999~hmac=syn_lic", licOkHdrs["cookie"])
            assertEquals("drm-keep", licOkHdrs["x-custom"])

            received.clear()
            Net.ottClient.newCall(buildLicPost("http://127.0.0.1:$originPort/lic-redir")).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("ok", resp.body?.string())
            }
            val licTargetHdrs = received.getValue("target")
            for (forbidden in OttRepository.SCOPED_SENSITIVE_HEADERS) {
                assertFalse("DRM redirect must strip $forbidden", licTargetHdrs.containsKey(forbidden))
            }
            assertEquals("drm-keep", licTargetHdrs["x-custom"])
        } finally {
            originServer.stop(0)
            targetServer.stop(0)
        }
    }

    @Test
    fun phaseD_individualWaiterCancelled_repeated50Iterations_alwaysSingleHttpCall() = runTest {
        val coord = fakeAuthCoordinator()
        repeat(50) { iteration ->
            OttRepository.clearAccountCache()
            val calls = java.util.concurrent.atomic.AtomicInteger(0)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val transport = object : OttRepository.HttpTransport {
                override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                    calls.incrementAndGet()
                    started.complete(Unit)
                    release.await()
                    return OttRepository.HttpResponse(
                        200,
                        """{"data":[{"id":"m1","title":"Shared-$iteration","stream_type":"vod","content_id":"c1","sub_category_id":"s1"}]}"""
                    )
                }
            }
            val owner = async { OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L) }
            started.await()
            val cancelledWaiter = launch { OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L) }
            val activeWaiter = async { OttRepository.fetchCatalogPage(coord, transport, "200", 0, 15, emptyMap(), nowMs = 1_000L) }
            testScheduler.runCurrent()
            cancelledWaiter.cancelAndJoin()
            release.complete(Unit)
            assertTrue("iter=$iteration owner failed", owner.await() is OttResult.Success)
            assertTrue("iter=$iteration waiter failed", activeWaiter.await() is OttResult.Success)
            assertEquals("iter=$iteration expected 1 HTTP call", 1, calls.get())
        }
    }

    @Test
    fun extractAndRewriteOttHdnea_supportsBothSpellingsAndPreservesUnrelatedParams() {
        val dbl = "https://cdn.example/vod/master.mpd?quality=hd&__hdnea__=st=1~exp=1783000000~hmac=abc&foo=bar#frag"
        val single = "https://cdn.example/vod/master.m3u8?hdnea=st=2~exp=1783000100~hmac=def&lang=hi"
        val tokenless = "https://cdn.example/vod/master.m3u8?foo=bar&myhdnea=ignore"

        assertEquals("st=1~exp=1783000000~hmac=abc", OttRepository.extractOttHdneaToken(dbl))
        assertEquals(1783000000L, JioApiClient.extractTokenExpiryEpochSec(OttRepository.extractOttHdneaToken(dbl)))
        assertEquals("st=2~exp=1783000100~hmac=def", OttRepository.extractOttHdneaToken(single))
        assertEquals(1783000100L, JioApiClient.extractTokenExpiryEpochSec(OttRepository.extractOttHdneaToken(single)))
        assertEquals("", OttRepository.extractOttHdneaToken(tokenless))

        // Rewrite updates ONLY the token value, keeping spelling and trailing query/fragment intact.
        assertEquals(
            "https://cdn.example/vod/master.mpd?quality=hd&__hdnea__=st=3~exp=1783000999~hmac=new&foo=bar#frag",
            OttRepository.rewriteOttHdneaQueryParam(dbl, "st=3~exp=1783000999~hmac=new"),
        )
        assertEquals(
            "https://cdn.example/vod/master.m3u8?hdnea=st=4~exp=1783001234~hmac=new2&lang=hi",
            OttRepository.rewriteOttHdneaQueryParam(single, "st=4~exp=1783001234~hmac=new2"),
        )
        assertEquals(tokenless, OttRepository.rewriteOttHdneaQueryParam(tokenless, "st=5~exp=999~hmac=z"))
        assertEquals(dbl, OttRepository.rewriteOttHdneaQueryParam(dbl, ""))
    }

    @Test
    fun globalSearch_parsesMoviesAndShows_handlesBussinessType_dedupes_andFiltersNoise() {
        val services = listOf(
            OttProvider("ent-sony", "200200", "SonyLIV", null, matchNames = listOf("Sony LIV")),
            OttProvider("ent-lions", "200140", "LionsGate", null),
        )
        val raw = """
            {
              "code": 200,
              "data": {
                "channels": [{"channel_name": "Sony Ten 3"}],
                "movies": [
                  {
                    "contentId": "af93e2dee224531aa19e307ac377473e",
                    "clip_name": "Spider-Man 3",
                    "subtitle": "Action,Superhero | English | 2007",
                    "clip_thumbnail": "metadata/62a27937dbe4caa1a8d1e03b4b029bf0.jpg",
                    "clip_language": "English",
                    "is_svod": 1,
                    "provider": "SonyLIV",
                    "bussinessType": "svod",
                    "contentType": "Movie"
                  },
                  {
                    "contentId": "af93e2dee224531aa19e307ac377473e",
                    "clip_name": "Spider-Man 3 Duplicate",
                    "provider": "SonyLIV",
                    "bussinessType": "svod",
                    "contentType": "Movie"
                  },
                  {
                    "contentId": "unsubscribed-1",
                    "clip_name": "Spider-Man Unowned",
                    "provider": "UnknownProvider",
                    "bussinessType": "svod",
                    "contentType": "Movie"
                  },
                  {
                    "contentId": "noise-1",
                    "clip_name": "Master Z",
                    "provider": "LionsGate",
                    "bussinessType": "svod",
                    "contentType": "Movie"
                  }
                ],
                "shows": [
                  {
                    "contentId": "show-spider-1",
                    "showId": "show-spider-1",
                    "showname": "Spider-Man Animated",
                    "description": "Classic series",
                    "clip_thumbnail": "metadata/show.jpg",
                    "language": "English",
                    "duration": 1800,
                    "genres": ["Action", "Animation"],
                    "provider": "Sony LIV",
                    "businessType": "svod",
                    "contentType": "Show",
                    "showdate": "2024-01-01T00:00:00Z"
                  }
                ]
              }
            }
        """.trimIndent()

        // Punctuation-insensitive matching: "spiderman" matches "Spider-Man 3" & "Spider-Man Animated".
        val res = OttRepository.parseGlobalSearchResponse(raw, "spiderman", services)
        assertTrue(res is OttResult.Success)
        val items = (res as OttResult.Success).data
        assertEquals(2, items.size)

        val movie = items[0]
        assertEquals("af93e2dee224531aa19e307ac377473e", movie.contentId)
        assertEquals("af93e2dee224531aa19e307ac377473e", movie.channelId)
        assertEquals(OttStreamType.PROVIDER, movie.streamType)
        assertTrue(movie.isDirectlyPlayable)
        assertEquals("200200", movie.providerId)
        assertEquals("2007", movie.releaseYear)
        assertEquals(listOf("Action", "Superhero"), movie.genres)
        assertEquals("https://img.media.jio.com/metadata/62a27937dbe4caa1a8d1e03b4b029bf0.jpg?width=480&optimize=high", movie.imageUrl)

        val show = items[1]
        assertEquals("show-spider-1", show.contentId)
        assertEquals("show-spider-1", show.channelId)
        assertEquals(OttStreamType.PROVIDER, show.streamType)
        assertEquals("30 min", show.durationText)
        assertEquals("2024", show.releaseYear)
        assertEquals(listOf("Action", "Animation"), show.genres)
    }

    @Test
    fun globalSearch_encoding_emptyQuery_failureFallback_multiAccount_andCache() = runTest {
        assertEquals(
            "https://tv.media.jio.com/apis/v2.3/search/search?query=Spider-Man%203%20%26%20Friends",
            OttRepository.buildGlobalSearchUrl("  Spider-Man 3 & Friends  "),
        )
        val headers = OttRepository.buildGlobalSearchHeaders()
        assertEquals("web", headers["devicetype"])
        assertEquals("web", headers["os"])
        assertEquals("100", headers["m-rating"])
        assertEquals("tvYR7NSNn7rymo3F", headers["usergroup"])

        var calls = 0
        val main = listOf(OttProvider("ent-main", "200200", "SonyLIV", null))
        val secondaryLogin = OttLogin(
            id = "m9999999999",
            mobile = "9999999999",
            auth = JioApiClient.AuthData("sso", "tok", "crm", "uniq", "dev", "uid"),
            services = listOf(OttProvider("ent-sec", "SEC-LIONS", "LionsGate", null)),
        )
        val merged = OttLogins.merge(main, listOf(secondaryLogin)) + FreeOtt.providers

        // Empty query never calls transport.
        val emptyTransport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                return OttRepository.HttpResponse(200, "{}")
            }
        }
        val emptyRes = OttRepository.searchGlobalCatalog("   ", merged, emptyTransport)
        assertTrue(emptyRes is OttResult.Success && emptyRes.data.isEmpty())
        assertEquals(0, calls)

        // Remote failure propagates cleanly so UI falls back to local progressive search.
        val failTransport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse =
                OttRepository.HttpResponse(503, "")
        }
        val failRes = OttRepository.searchGlobalCatalog("Shelter", merged, failTransport)
        assertTrue(failRes is OttResult.Failure && failRes.error is OttError.UpstreamUnavailable)

        // Multi-account provider match + in-memory cache reuse.
        val okTransport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                return OttRepository.HttpResponse(
                    200,
                    """{"code":200,"data":{"movies":[{"contentId":"sh-1","clip_name":"Shelter","provider":"LionsGate","bussinessType":"svod","contentType":"Movie"}]}}""",
                )
            }
        }
        OttRepository.clearAccountCache()
        val first = OttRepository.searchGlobalCatalog("Shelter", merged, okTransport)
        val second = OttRepository.searchGlobalCatalog("Shelter", merged, okTransport)
        assertTrue(first is OttResult.Success && first.data.single().providerId == "SEC-LIONS")
        assertTrue(second is OttResult.Success && second.fromCache)
        assertEquals(1, calls)

        // Lazy metadata enrichment updates details without clobbering matched providerId/playback keys.
        val metaTransport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse =
                OttRepository.HttpResponse(
                    200,
                    """{"contentId":"sh-1","providerId":"200140","description":"Rich desc","year":"2026","totalDuration":6194,"maturityRating":"A","genres":["Action"],"banner":"metadata/b.jpg"}""",
                )
        }
        val enriched = OttRepository.enrichItemMetadata((first as OttResult.Success).data.single(), metaTransport)
        assertEquals("SEC-LIONS", enriched.providerId)
        assertEquals("sh-1", enriched.channelId)
        assertEquals("sh-1", enriched.contentId)
        assertEquals("Rich desc", enriched.description)
        assertEquals("2026", enriched.releaseYear)
        assertEquals("103 min", enriched.durationText)
        assertEquals("A", enriched.contentRating)
    }

    @Test
    fun globalSearch_isSvodFallback_crossSectionDedupe_andClearCache() = runTest {
        val services = listOf(OttProvider("ent-sony", "200200", "SonyLIV", null))
        val raw = """
            {
              "code": 200,
              "data": {
                "movies": [{"contentId":"dup-1","clip_name":"Hanuman Ansh","provider":"SonyLIV","is_svod":1,"contentType":"Movie"}],
                "shows":  [{"contentId":"dup-1","showname":"Hanuman Ansh","provider":"SonyLIV","bussinessType":"svod","contentType":"Show"}]
              }
            }
        """.trimIndent()
        val parsed = OttRepository.parseGlobalSearchResponse(raw, "Hanuman Ansh", services)
        assertTrue(parsed is OttResult.Success)
        val list = (parsed as OttResult.Success).data
        assertEquals(1, list.size)
        assertEquals(OttStreamType.PROVIDER, list[0].streamType)
        assertEquals("dup-1", list[0].channelId)

        var calls = 0
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                return OttRepository.HttpResponse(200, raw)
            }
        }
        OttRepository.clearAccountCache()
        assertTrue(OttRepository.searchGlobalCatalog("Hanuman Ansh", services, transport) is OttResult.Success)
        assertEquals(1, calls)
        OttRepository.clearAccountCache()
        assertTrue(OttRepository.searchGlobalCatalog("Hanuman Ansh", services, transport) is OttResult.Success)
        assertEquals(2, calls)
    }

    @Test
    fun searchSuggestions_parsesOttOnly_dedupes_ranksPrefixFirst_andEncodes() {
        assertEquals(
            "https://tv.media.jio.com/apis/v2.3/search/searchauto?query=Spider-Man%203",
            OttRepository.buildSearchAutoUrl("  Spider-Man 3  "),
        )
        val raw = """
            {
              "code": 200,
              "data": {
                "items": [
                  {"name": "Sony Pix HD", "type": "Channel Name", "channel_id": 762, "preference": 1},
                  {"name": "The Amazing Spider-Man 2", "type": "Feature Film", "channel_id": 151, "preference": 11},
                  {"name": "Amazing Spider-Man", "type": "Movie", "channel_id": 1, "is_svod": 1, "bussinessType": "svod"},
                  {"name": "Spider-Man 3", "type": "Movie", "channel_id": 1, "is_svod": 1, "bussinessType": "svod"},
                  {"name": "spider-man 3", "type": "Movie", "channel_id": 1, "is_svod": 1, "bussinessType": "svod"},
                  {"name": "Spider-Man: Across The Spider-Verse", "type": "Movie", "channel_id": 1, "is_svod": 1, "bussinessType": "svod"},
                  {"name": "Hanuma Highlights", "type": "Video", "channel_id": 1, "bussinessType": "avod"},
                  {"name": "   ", "type": "Movie", "channel_id": 1, "is_svod": 1},
                  {"name": "Spondon", "type": "Channel Name", "channel_id": 2435, "preference": 1}
                ]
              }
            }
        """.trimIndent()
        val res = OttRepository.parseSearchSuggestionsResponse(raw, "spiderman")
        assertTrue(res is OttResult.Success)
        val list = (res as OttResult.Success).data
        assertEquals(
            listOf(
                "Spider-Man 3",
                "Spider-Man: Across The Spider-Verse",
                "Amazing Spider-Man",
                "Hanuma Highlights",
            ),
            list,
        )

        val capped = OttRepository.parseSearchSuggestionsResponse(raw, "spiderman", maxSuggestions = 2)
        assertEquals(2, (capped as OttResult.Success).data.size)
        assertTrue(OttRepository.parseSearchSuggestionsResponse("{bad", "spider") is OttResult.Failure)
    }

    @Test
    fun searchSuggestions_caches_skipsShort_handlesFailures_andClearsWithAccount() = runTest {
        var calls = 0
        val okJson = """{"code":200,"data":{"items":[{"name":"Gullak","type":"Show","is_svod":1,"bussinessType":"svod"}]}}"""
        val okTransport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                assertEquals("web", headers["devicetype"])
                assertEquals("web", headers["os"])
                assertEquals("100", headers["m-rating"])
                assertEquals("tvYR7NSNn7rymo3F", headers["usergroup"])
                return OttRepository.HttpResponse(200, okJson)
            }
        }
        OttRepository.clearAccountCache()
        // Empty and 1-char queries never hit the network.
        assertTrue((OttRepository.searchSuggestions("", okTransport) as OttResult.Success).data.isEmpty())
        assertTrue((OttRepository.searchSuggestions("g", okTransport) as OttResult.Success).data.isEmpty())
        assertEquals(0, calls)

        val first = OttRepository.searchSuggestions("gull", okTransport)
        val second = OttRepository.searchSuggestions("GULL", okTransport)
        assertEquals(listOf("Gullak"), (first as OttResult.Success).data)
        assertFalse(first.fromCache)
        assertTrue((second as OttResult.Success).fromCache)
        assertEquals(1, calls)

        OttRepository.clearAccountCache()
        assertFalse((OttRepository.searchSuggestions("gull", okTransport) as OttResult.Success).fromCache)
        assertEquals(2, calls)

        // Network error, HTTP 503, and HTTP 429 propagate cleanly as Failure.
        val netFail = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse =
                throw java.io.IOException("offline")
        }
        assertTrue((OttRepository.searchSuggestions("scam", netFail) as OttResult.Failure).error is OttError.NetworkFailure)

        val serverFail = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse =
                OttRepository.HttpResponse(503, "")
        }
        assertTrue((OttRepository.searchSuggestions("scam", serverFail) as OttResult.Failure).error is OttError.UpstreamUnavailable)

        val rateFail = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse =
                OttRepository.HttpResponse(429, "", retryAfterSeconds = 5)
        }
        assertTrue((OttRepository.searchSuggestions("scam", rateFail) as OttResult.Failure).error is OttError.RateLimited)
    }

    @Test
    fun latestToken_rejectsOutOfOrderStaleResponses() {
        val token = OttRepository.LatestToken()
        val older = token.next()
        assertTrue(token.isLatest(older))
        val newer = token.next()
        assertFalse(token.isLatest(older))
        assertTrue(token.isLatest(newer))
    }

    @Test
    fun searchFlow_typingNeverSearchesGlobally_submitRunsOnce_andCancelsStaleSuggestions() = runTest {
        val services = listOf(OttProvider("ent-sony", "200200", "SonyLIV", null))
        var suggestCalls = 0
        var globalCalls = 0
        val pendingSuggest = CompletableDeferred<OttResult<List<String>>>()
        val olderGlobal = CompletableDeferred<OttResult<List<OttCatalogItem>>>()
        val newerGlobal = CompletableDeferred<OttResult<List<OttCatalogItem>>>()
        val flow = OttRepository.SearchFlow(
            fetchSuggestions = { q ->
                suggestCalls++
                if (q == "in-flight") pendingSuggest.await()
                else OttResult.Success(listOf("$q suggestion"))
            },
            fetchGlobal = { q, _ ->
                globalCalls++
                when (q) {
                    "old" -> olderGlobal.await()
                    "new" -> newerGlobal.await()
                    else -> OttResult.Success(emptyList())
                }
            },
        )

        // 1. Typing calls autocomplete only; global search is never invoked.
        val typed = flow.onTyping("spider")
        assertEquals(listOf("spider suggestion"), (typed as OttResult.Success).data)
        assertEquals(1, suggestCalls)
        assertEquals(0, globalCalls)

        // 2. Direct submission while autocomplete is still in flight runs global search once
        //    and invalidates the pending suggestion response so it cannot reopen suggestions.
        val inFlightTyping = launch {
            assertNull(flow.onTyping("in-flight"))
        }
        testScheduler.runCurrent()
        assertTrue(flow.onSubmit("Spider-Man 3", services) is OttResult.Success)
        assertEquals(1, globalCalls)
        pendingSuggest.complete(OttResult.Success(listOf("stale suggestion")))
        inFlightTyping.join()

        // 3. Repeated explicit submission of the same query executes exactly once per submit.
        assertTrue(flow.onSubmit("Spider-Man 3", services) is OttResult.Success)
        assertEquals(2, globalCalls)

        // 4. Out-of-order stale global search response is ignored while the latest wins.
        val oldItem = OttCatalogItem("old-1", "Old", null, null, null, OttStreamType.PROVIDER, "200200", channelId = "old-1", contentId = "old-1", subCategoryId = null)
        val newItem = OttCatalogItem("new-1", "New", null, null, null, OttStreamType.PROVIDER, "200200", channelId = "new-1", contentId = "new-1", subCategoryId = null)
        var oldResult: OttResult<List<OttCatalogItem>>? = OttResult.Success(emptyList())
        var newResult: OttResult<List<OttCatalogItem>>? = null
        val oldJob = launch { oldResult = flow.onSubmit("old", services) }
        testScheduler.runCurrent()
        val newJob = launch { newResult = flow.onSubmit("new", services) }
        testScheduler.runCurrent()
        newerGlobal.complete(OttResult.Success(listOf(newItem)))
        olderGlobal.complete(OttResult.Success(listOf(oldItem)))
        oldJob.join()
        newJob.join()
        assertNull(oldResult)
        assertEquals(listOf(newItem), (newResult as OttResult.Success).data)

        // 5. Editing after submission cancels the in-flight global search so late replies are dropped.
        val editedPending = CompletableDeferred<OttResult<List<OttCatalogItem>>>()
        val cancelFlow = OttRepository.SearchFlow(
            fetchSuggestions = { OttResult.Success(emptyList()) },
            fetchGlobal = { _, _ -> editedPending.await() },
        )
        var droppedAfterEdit: OttResult<List<OttCatalogItem>>? = OttResult.Success(emptyList())
        val submitJob = launch { droppedAfterEdit = cancelFlow.onSubmit("spider", services) }
        testScheduler.runCurrent()
        cancelFlow.cancelGlobal()
        editedPending.complete(OttResult.Success(listOf(newItem)))
        submitJob.join()
        assertNull(droppedAfterEdit)
    }

    @Test
    fun unicodeSearchNormalization_preservesIndicScripts_andLeavesProviderNormalizationAlone() {
        // Provider-name normalization stays ASCII-only.
        assertEquals("sonylivplus", OttRepository.normalizeProviderName("SonyLIV+"))
        assertEquals("", OttRepository.normalizeProviderName("हिंदी"))

        // Search normalization keeps Unicode letters, combining marks, and digits (NFC normalized).
        val decomposed = java.text.Normalizer.normalize("पुष्पा 2: The Rule!", java.text.Normalizer.Form.NFD)
        assertEquals("पुष्पा2therule", OttRepository.normalizeSearchText(decomposed))
        assertEquals("पुष्पा2therule", OttRepository.normalizeSearchText("पुष्पा 2 The Rule"))
        assertEquals("ஜெயிலர்", OttRepository.normalizeSearchText("ஜெயிலர்!"))
        assertEquals("పుష్ప2", OttRepository.normalizeSearchText("పుష్ప-2"))

        val services = listOf(OttProvider("ent-sony", "200200", "SonyLIV", null))
        val searchJson = """
            {
              "code": 200,
              "data": {
                "movies": [
                  {"contentId":"hi-1","clip_name":"पुष्पा 2: The Rule","provider":"SonyLIV","bussinessType":"svod","contentType":"Movie"},
                  {"contentId":"ta-1","clip_name":"ஜெயிலர் 2","provider":"SonyLIV","bussinessType":"svod","contentType":"Movie"},
                  {"contentId":"te-1","clip_name":"సలార్","provider":"SonyLIV","bussinessType":"svod","contentType":"Movie"}
                ]
              }
            }
        """.trimIndent()
        val hiRes = OttRepository.parseGlobalSearchResponse(searchJson, "पुष्पा 2", services) as OttResult.Success
        assertEquals(listOf("hi-1"), hiRes.data.map { it.contentId })
        val mixRes = OttRepository.parseGlobalSearchResponse(searchJson, "पुष्पा rule", services) as OttResult.Success
        assertEquals(listOf("hi-1"), mixRes.data.map { it.contentId })
        val taRes = OttRepository.parseGlobalSearchResponse(searchJson, "ஜெயிலர்", services) as OttResult.Success
        assertEquals(listOf("ta-1"), taRes.data.map { it.contentId })
        val teRes = OttRepository.parseGlobalSearchResponse(searchJson, "సలార్", services) as OttResult.Success
        assertEquals(listOf("te-1"), teRes.data.map { it.contentId })

        val autoJson = """
            {
              "code": 200,
              "data": {
                "items": [
                  {"name":"पुष्पा 2: The Rule","is_svod":1,"bussinessType":"svod"},
                  {"name":"జైలర్","is_svod":1,"bussinessType":"svod"},
                  {"name":"Sony Hindi","type":"Channel Name","channel_id":99}
                ]
              }
            }
        """.trimIndent()
        val autoRes = OttRepository.parseSearchSuggestionsResponse(autoJson, "पुष्पा") as OttResult.Success
        assertEquals(listOf("पुष्पा 2: The Rule", "జైలర్"), autoRes.data)
    }

    @Test
    fun searchCaches_doNotRepopulateAfterAccountChange() = runTest {
        val services = listOf(OttProvider("ent-sony", "200200", "SonyLIV", null))
        val searchStarted = CompletableDeferred<Unit>()
        val suggestStarted = CompletableDeferred<Unit>()
        val searchGate = CompletableDeferred<OttRepository.HttpResponse>()
        val suggestGate = CompletableDeferred<OttRepository.HttpResponse>()
        var searchCalls = 0
        var suggestCalls = 0
        val searchJson = """{"code":200,"data":{"movies":[{"contentId":"m1","clip_name":"Shelter","provider":"SonyLIV","bussinessType":"svod"}]}}"""
        val suggestJson = """{"code":200,"data":{"items":[{"name":"Shelter","is_svod":1,"bussinessType":"svod"}]}}"""
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                return if (url.contains("searchauto")) {
                    suggestCalls++
                    if (suggestCalls == 1) { suggestStarted.complete(Unit); suggestGate.await() }
                    else OttRepository.HttpResponse(200, suggestJson)
                } else {
                    searchCalls++
                    if (searchCalls == 1) { searchStarted.complete(Unit); searchGate.await() }
                    else OttRepository.HttpResponse(200, searchJson)
                }
            }
        }
        OttRepository.clearAccountCache()
        val staleSearch = async { OttRepository.searchGlobalCatalog("Shelter", services, transport) }
        val staleSuggest = async { OttRepository.searchSuggestions("Shelter", transport) }
        searchStarted.await()
        suggestStarted.await()

        // Account clears/switches while both requests are in flight.
        OttRepository.clearAccountCache()
        searchGate.complete(OttRepository.HttpResponse(200, searchJson))
        suggestGate.complete(OttRepository.HttpResponse(200, suggestJson))
        assertTrue((staleSearch.await() as OttResult.Failure).error is OttError.AuthExpired)
        assertTrue((staleSuggest.await() as OttResult.Failure).error is OttError.AuthExpired)

        // Neither cache was repopulated by the stale account's response.
        val nextSearch = OttRepository.searchGlobalCatalog("Shelter", services, transport) as OttResult.Success
        val nextSuggest = OttRepository.searchSuggestions("Shelter", transport) as OttResult.Success
        assertFalse(nextSearch.fromCache)
        assertFalse(nextSuggest.fromCache)
        assertEquals(2, searchCalls)
        assertEquals(2, suggestCalls)
    }

    @Test
    fun isOttSearchBusy_reachesTerminalStateForEmptyAndLoadingProviders() {
        // Still loading providers: busy.
        assertTrue(com.fenyx.jtv.ui.ott.isOttSearchBusy(true, true, false, false, false, false, false))
        // Providers loaded (or failed) with zero services: NOT busy (terminal state).
        assertFalse(com.fenyx.jtv.ui.ott.isOttSearchBusy(true, false, false, false, false, false, false))
        // Not submitted: NOT busy.
        assertFalse(com.fenyx.jtv.ui.ott.isOttSearchBusy(false, false, true, true, false, false, false))
        // Active remote request with services: busy until matched.
        assertTrue(com.fenyx.jtv.ui.ott.isOttSearchBusy(true, false, true, true, false, false, false))
        assertFalse(com.fenyx.jtv.ui.ott.isOttSearchBusy(true, false, true, false, false, false, true))
    }
}
