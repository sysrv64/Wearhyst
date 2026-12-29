// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ErrorDiagnosticsTest {
    @Test
    fun classifiesAllCatalogueFailureReasons() {
        val cases = listOf(
            CatalogueFailure.NETWORK to R.string.catalog_network_error,
            CatalogueFailure.TIMEOUT to R.string.catalog_timeout_error,
            CatalogueFailure.HTTP_ERROR to R.string.catalog_http_error,
            CatalogueFailure.RATE_LIMIT to R.string.catalog_rate_limit_error,
            CatalogueFailure.NO_RELEASE to R.string.catalog_no_release_error,
            CatalogueFailure.INCOMPLETE_DOWNLOAD to R.string.catalog_incomplete_error,
            CatalogueFailure.STORAGE to R.string.catalog_storage_error,
            CatalogueFailure.DOWNGRADE_REFUSED to R.string.catalog_downgrade_error,
            CatalogueFailure.VERIFICATION to R.string.invalid_catalog,
        )
        for ((reason, expectedRes) in cases) {
            val detail = "Detail for $reason"
            val result = classifyFailure(R.string.invalid_catalog, CatalogueException(reason, detail))
            assertEquals("Wrong resource for $reason", expectedRes, result.titleRes)
            assertEquals(detail, result.detail)
        }
    }

    @Test
    fun unwrapsNestedCatalogueException() {
        val inner = CatalogueException(CatalogueFailure.RATE_LIMIT, "GitHub API HTTP 403 (rate limit)")
        val outer = RuntimeException("wrapper", inner)
        val result = classifyFailure(R.string.invalid_catalog, outer)
        assertEquals(R.string.catalog_rate_limit_error, result.titleRes)
        assertEquals("GitHub API HTTP 403 (rate limit)", result.detail)
    }

    @Test
    fun classifiesRawNetworkTimeoutAndStorageExceptions() {
        val dns = classifyFailure(R.string.invalid_catalog, UnknownHostException("api.github.com"))
        assertEquals(R.string.catalog_network_error, dns.titleRes)
        assertEquals("UnknownHostException: api.github.com", dns.detail)

        val timeout = classifyFailure(R.string.update_error, SocketTimeoutException("Read timed out"))
        assertEquals(R.string.catalog_timeout_error, timeout.titleRes)
        assertEquals("SocketTimeoutException: Read timed out", timeout.detail)

        val full = classifyFailure(R.string.invalid_catalog, IOException("write failed: ENOSPC (No space left on device)"))
        assertEquals(R.string.catalog_storage_error, full.titleRes)
        assertTrue(full.detail!!.contains("ENOSPC"))
    }

    @Test
    fun preservesNonCatalogueFallbackWhileExposingDetail() {
        val result = classifyFailure(R.string.build_error, IOException("Missing resource table"))
        assertEquals(R.string.build_error, result.titleRes)
        assertEquals("IOException: Missing resource table", result.detail)

        val push = classifyFailure(R.string.push_error, IllegalStateException("Watch disconnected"))
        assertEquals(R.string.push_error, push.titleRes)
        assertEquals("IllegalStateException: Watch disconnected", push.detail)
    }

    @Test
    fun sanitizesAndTruncatesDetail() {
        val messy = IOException("line1\n\tline2\r\n" + "x".repeat(300))
        val detail = formatErrorDetail(messy, maxLength = 60)
        assertNotNull(detail)
        assertFalse(detail!!.contains('\n'))
        assertFalse(detail.contains('\t'))
        assertFalse(detail.contains('\r'))
        assertTrue(detail.endsWith("…"))
        assertEquals(60, detail.length)

        val empty = formatErrorDetail(IllegalStateException())
        assertEquals("IllegalStateException", empty)
    }
}
