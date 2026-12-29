// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.system.ErrnoException
import android.system.OsConstants
import kotlinx.coroutines.TimeoutCancellationException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal enum class CatalogueFailure {
    NETWORK,
    TIMEOUT,
    HTTP_ERROR,
    RATE_LIMIT,
    NO_RELEASE,
    INCOMPLETE_DOWNLOAD,
    STORAGE,
    DOWNGRADE_REFUSED,
    VERIFICATION,
}

internal class CatalogueException(
    val reason: CatalogueFailure,
    val detail: String,
    cause: Throwable? = null,
) : IOException(detail, cause)

internal data class UiError(
    val titleRes: Int,
    val detail: String? = null,
)

private fun causeChain(error: Throwable): List<Throwable> {
    val result = mutableListOf<Throwable>()
    var current: Throwable? = error
    val seen = java.util.IdentityHashMap<Throwable, Boolean>()
    while (current != null && seen.put(current, true) == null) {
        result += current
        current = current.cause
    }
    return result
}

internal fun isStorageFull(error: Throwable): Boolean =
    causeChain(error).any { cause ->
        if (cause is ErrnoException && (cause.errno == OsConstants.ENOSPC || cause.errno == OsConstants.EDQUOT)) {
            true
        } else {
            val msg = cause.message?.lowercase().orEmpty()
            "no space left" in msg || "enospc" in msg || "edquot" in msg || "disk full" in msg
        }
    }

internal fun formatErrorDetail(error: Throwable, maxLength: Int = 220): String? {
    val chain = causeChain(error)
    val catalogue = chain.firstOrNull { it is CatalogueException } as? CatalogueException
    val raw = if (catalogue != null && catalogue.detail.isNotBlank()) {
        catalogue.detail
    } else {
        val target = chain.lastOrNull { !it.message.isNullOrBlank() } ?: chain.first()
        val msg = target.message?.trim().orEmpty()
        if (msg.isNotEmpty()) "${target.javaClass.simpleName}: $msg" else target.javaClass.simpleName
    }
    val cleaned = raw
        .map { ch -> if (ch.isISOControl()) ' ' else ch }
        .joinToString("")
        .replace(Regex("\\s+"), " ")
        .trim()
    if (cleaned.isEmpty()) return null
    return if (cleaned.length <= maxLength) cleaned else cleaned.take(maxLength - 1).trimEnd() + "…"
}

internal fun classifyFailure(fallbackRes: Int, error: Throwable): UiError {
    val chain = causeChain(error)
    val catalogue = chain.firstOrNull { it is CatalogueException } as? CatalogueException
    if (catalogue != null) {
        val titleRes = when (catalogue.reason) {
            CatalogueFailure.NETWORK -> R.string.catalog_network_error
            CatalogueFailure.TIMEOUT -> R.string.catalog_timeout_error
            CatalogueFailure.HTTP_ERROR -> R.string.catalog_http_error
            CatalogueFailure.RATE_LIMIT -> R.string.catalog_rate_limit_error
            CatalogueFailure.NO_RELEASE -> R.string.catalog_no_release_error
            CatalogueFailure.INCOMPLETE_DOWNLOAD -> R.string.catalog_incomplete_error
            CatalogueFailure.STORAGE -> R.string.catalog_storage_error
            CatalogueFailure.DOWNGRADE_REFUSED -> R.string.catalog_downgrade_error
            CatalogueFailure.VERIFICATION -> R.string.invalid_catalog
        }
        return UiError(titleRes, formatErrorDetail(catalogue))
    }

    val titleRes = if (fallbackRes == R.string.invalid_catalog || fallbackRes == R.string.update_error) {
        when {
            chain.any { it is SocketTimeoutException || it is TimeoutCancellationException } ->
                R.string.catalog_timeout_error
            isStorageFull(error) ->
                R.string.catalog_storage_error
            chain.any {
                it is UnknownHostException ||
                    it is ConnectException ||
                    it is NoRouteToHostException ||
                    it is SSLException ||
                    it is SocketException
            } -> R.string.catalog_network_error
            else -> fallbackRes
        }
    } else {
        fallbackRes
    }
    return UiError(titleRes, formatErrorDetail(error))
}
