package com.fenyx.jtv.ui.ott

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.fenyx.jtv.R
import com.fenyx.jtv.data.OttError

internal data class OttErrorText(
    @StringRes val titleRes: Int,
    val titleArgs: List<Any> = emptyList(),
    @StringRes val subtitleRes: Int,
    val subtitleArgs: List<Any> = emptyList(),
)

internal fun ottErrorText(error: OttError): OttErrorText = when (error) {
    is OttError.AuthExpired -> OttErrorText(
        titleRes = R.string.ott_err_auth_expired,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.SubscriptionDenied -> OttErrorText(
        titleRes = R.string.ott_err_subscription_denied,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.UnresolvedProvider -> if (error.isAmbiguous) {
        OttErrorText(
            titleRes = R.string.ott_err_provider_ambiguous_title,
            titleArgs = listOf(error.providerIdentifier),
            subtitleRes = R.string.ott_err_provider_ambiguous_subtitle,
        )
    } else {
        OttErrorText(
            titleRes = R.string.ott_err_provider_unavailable_title,
            titleArgs = listOf(error.providerIdentifier),
            subtitleRes = R.string.ott_err_provider_unavailable_subtitle,
        )
    }
    is OttError.UnsupportedContent -> OttErrorText(
        titleRes = R.string.ott_err_unsupported_content,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.PartnerAppRequired -> OttErrorText(
        titleRes = R.string.ott_err_partner_app_title,
        subtitleRes = R.string.ott_err_partner_app_subtitle,
    )
    is OttError.ContentUnavailable -> OttErrorText(
        titleRes = R.string.ott_err_content_unavailable_title,
        subtitleRes = R.string.ott_err_content_unavailable_subtitle,
    )
    is OttError.RateLimited -> OttErrorText(
        titleRes = R.string.ott_err_rate_limited,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.UpstreamUnavailable -> OttErrorText(
        titleRes = R.string.ott_err_upstream_unavailable,
        titleArgs = listOf(error.httpCode),
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.NetworkFailure -> OttErrorText(
        titleRes = R.string.ott_err_network,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.InvalidResponse -> OttErrorText(
        titleRes = R.string.ott_err_invalid_response,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
}

@Composable
internal fun formatOttError(error: OttError): Pair<String, String> {
    val spec = ottErrorText(error)
    return stringResource(spec.titleRes, *spec.titleArgs.toTypedArray()) to
        stringResource(spec.subtitleRes, *spec.subtitleArgs.toTypedArray())
}

internal fun formatOttError(context: Context, error: OttError): Pair<String, String> {
    val spec = ottErrorText(error)
    return context.getString(spec.titleRes, *spec.titleArgs.toTypedArray()) to
        context.getString(spec.subtitleRes, *spec.subtitleArgs.toTypedArray())
}
