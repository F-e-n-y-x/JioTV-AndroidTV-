package com.fenyx.jtv.data

import androidx.compose.runtime.Immutable

enum class OttEntitlementStatus {
    CONFIRMED_ACTIVE,
    ACCOUNT_PLAN_DETECTED,
    TOKEN_INFERRED,
    PURCHASABLE_OR_LEGACY,
    UNKNOWN
}

@Immutable
data class OttProvider(
    val entitlementId: String,
    val contentProviderId: String?,
    val name: String,
    val imageUrl: String?,
    val matchNames: List<String> = emptyList(),
    val entitlementStatus: OttEntitlementStatus = OttEntitlementStatus.UNKNOWN,
    val explicitProviderId: String? = null,
    val isLiveTvMetadata: Boolean = false,
    val additionalContentProviderIds: List<String> = emptyList(),
    val candidateContentProviderIds: List<String> = emptyList(),
    val isAmbiguous: Boolean = false,
    /** Open to every JioTV account, no plan needed ([FreeOtt]). */
    val isFree: Boolean = false,
) {
    val isResolved: Boolean
        get() = !contentProviderId.isNullOrBlank()

    val primaryBrowsableId: String?
        get() = contentProviderId?.takeIf { it.isNotBlank() }
            ?: candidateContentProviderIds.firstOrNull { it.isNotBlank() }

    val isBrowsable: Boolean
        get() = primaryBrowsableId != null

    val allContentProviderIds: List<String>
        get() = (listOfNotNull(contentProviderId?.takeIf { it.isNotBlank() }) +
            additionalContentProviderIds.filter { it.isNotBlank() } +
            candidateContentProviderIds.filter { it.isNotBlank() }).distinct()
}

@Immutable
data class OttDirectoryEntry(
    val providerId: String,
    val providerName: String,
    val displayName: String,
    val imageUrl: String?,
    val isActive: Boolean? = null,
    val hasFilters: Boolean = false,
)

@Immutable
data class OttFilterValue(
    val key: String,
    val label: String,
)

@Immutable
data class OttFilterGroup(
    val filterName: String,
    val values: List<OttFilterValue>,
)

enum class OttStreamType(val wireValue: String) {
    PROVIDER("provider"),
    VOD("vod"),
    UNSUPPORTED("unsupported")
}

@Immutable
data class OttAudioLanguage(
    val code: String,
    val label: String,
    val isOriginal: Boolean = false,
    val trackCount: Int = 1,
)

@Immutable
data class OttCatalogItem(
    val id: String,
    val title: String,
    val subtitle: String?,
    val description: String?,
    val imageUrl: String?,
    val streamType: OttStreamType,
    val providerId: String,
    val channelId: String?,
    val contentId: String?,
    val subCategoryId: String?,
    val isSupported: Boolean = streamType != OttStreamType.UNSUPPORTED,
    val landscapeImageUrl: String? = null,
    val releaseYear: String? = null,
    val durationText: String? = null,
    val language: String? = null,
    val genres: List<String> = emptyList(),
    val contentRating: String? = null,
    val contentType: String? = null,
    val externalId: String? = null,
    val audioLanguages: List<OttAudioLanguage> = emptyList(),
    /** The service's own keywords; for sports the first one is the sport. */
    val tags: List<String> = emptyList(),
) {
    /** A clip (sports, news) rather than a film or a series, which come with a real poster. */
    val isClip: Boolean get() = contentType.equals("video", ignoreCase = true)

    val isDirectlyPlayable: Boolean
        get() = when (streamType) {
            OttStreamType.PROVIDER -> !channelId.isNullOrBlank()
            OttStreamType.VOD -> !contentId.isNullOrBlank() && !subCategoryId.isNullOrBlank()
            OttStreamType.UNSUPPORTED -> false
        }
}

@Immutable
data class OttPlaybackResult(
    val streamData: JioApiClient.StreamData,
    val isVod: Boolean,
    val formatLabel: String,
    val hasDrm: Boolean,
    val tokenExpiryEpochSec: Long = 0L,
    val drmScheme: String? = null,
    val streamUrlModified: Boolean = false,
    val licenseUrlModified: Boolean = false,
    val partnerAuthFields: List<String> = emptyList(),
)

sealed class OttPlaybackResolution {
    data class DirectMedia(val playback: OttPlaybackResult) : OttPlaybackResolution()
    data class PartnerDeepLink(
        val scheme: String?,
        val host: String?,
        val hasNativeDeepLink: Boolean,
        val message: String,
        val nativeDeepLinkUrl: String? = null,
        val deepLinkUrl: String? = null,
    ) : OttPlaybackResolution() {
        override fun toString(): String =
            "PartnerDeepLink(scheme=$scheme, host=$host, hasNativeDeepLink=$hasNativeDeepLink, " +
                "hasNativeUrl=${nativeDeepLinkUrl != null}, hasDeepUrl=${deepLinkUrl != null}, message=$message)"
    }
    data class EntitlementDenied(val message: String, val httpCode: Int) : OttPlaybackResolution()
    data class ContentUnavailable(val message: String, val httpCode: Int? = null) : OttPlaybackResolution()
    data class UnsupportedFormat(val message: String) : OttPlaybackResolution()
    data class UnknownSchema(val message: String, val schemaSummary: String) : OttPlaybackResolution()
    data class TransientFailure(
        val message: String,
        val httpCode: Int? = null,
        val retryAfterSeconds: Int? = null,
    ) : OttPlaybackResolution()
}

@Immutable
data class OttCatalogPage(
    val providerId: String,
    val page: Int,
    val limit: Int,
    val items: List<OttCatalogItem>,
    val unsupportedCount: Int,
    val hasMore: Boolean,
    val usedFallbackFilter: Boolean = false,
)

sealed class OttError {
    data class AuthExpired(val message: String) : OttError()
    data class SubscriptionDenied(val message: String, val httpCode: Int) : OttError()
    data class UnresolvedProvider(
        val providerIdentifier: String,
        val isAmbiguous: Boolean = false,
    ) : OttError()
    data class UnsupportedContent(
        val message: String,
        val isUnrecognizedResponse: Boolean = false,
    ) : OttError()
    data class PartnerAppRequired(
        val scheme: String?,
        val host: String?,
        val hasNativeDeepLink: Boolean,
        val message: String,
        val nativeDeepLinkUrl: String? = null,
        val deepLinkUrl: String? = null,
    ) : OttError() {
        override fun toString(): String =
            "PartnerAppRequired(scheme=$scheme, host=$host, hasNativeDeepLink=$hasNativeDeepLink, " +
                "hasNativeUrl=${nativeDeepLinkUrl != null}, hasDeepUrl=${deepLinkUrl != null}, message=$message)"
    }
    data class ContentUnavailable(
        val message: String,
        val httpCode: Int? = null,
    ) : OttError()
    data class RateLimited(val retryAfterSeconds: Int?, val message: String) : OttError()
    data class UpstreamUnavailable(val httpCode: Int, val message: String) : OttError()
    data class NetworkFailure(val message: String) : OttError()
    data class InvalidResponse(val message: String) : OttError()
}

sealed class OttResult<out T> {
    data class Success<T>(
        val data: T,
        val fromCache: Boolean = false,
        val isStaleFallback: Boolean = false,
    ) : OttResult<T>()
    data class Failure(val error: OttError) : OttResult<Nothing>()
}
