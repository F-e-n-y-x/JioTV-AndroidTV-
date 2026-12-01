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
) {
    val isResolved: Boolean
        get() = !contentProviderId.isNullOrBlank()
}

@Immutable
data class OttDirectoryEntry(
    val providerId: String,
    val providerName: String,
    val displayName: String,
    val imageUrl: String?,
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
) {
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
)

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
    data class UnresolvedProvider(val providerIdentifier: String) : OttError()
    data class UnsupportedContent(val message: String) : OttError()
    data class RateLimited(val retryAfterSeconds: Int?, val message: String) : OttError()
    data class UpstreamUnavailable(val httpCode: Int, val message: String) : OttError()
    data class NetworkFailure(val message: String) : OttError()
    data class InvalidResponse(val message: String) : OttError()
}

sealed class OttResult<out T> {
    data class Success<T>(val data: T) : OttResult<T>()
    data class Failure(val error: OttError) : OttResult<Nothing>()
}
