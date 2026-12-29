// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test

class CatalogueReleaseTest {
    private val repo = "sysrv64/wearos-catalogue"
    private fun asset(rev: Long, bytes: Long = 1024): CatalogueReleaseAsset {
        val name = "wearhyst-$rev.whc"
        return CatalogueReleaseAsset(name, "https://github.com/$repo/releases/download/r$rev/$name", bytes)
    }

    @Test fun newerCatalogueDoesNotRequireNewAppAndOrderOfAssetsIsIrrelevant() {
        val latest = selectCatalogueRelease(repo, 11, "current", listOf(asset(12), asset(15), asset(11)))
        assertEquals(15L, latest?.rev)
        assertNull(selectCatalogueRelease(repo, 15, "current", listOf(asset(15), asset(14))))
        assertEquals(12L, selectCatalogueRelease(repo, 0, "current", listOf(asset(12)))?.rev)
    }

    @Test fun noUntrustedHostOrOversizedDownloadCandidateIsAccepted() {
        for (url in listOf(
            "http://github.com/$repo/releases/download/r12/wearhyst-12.whc",
            "https://github.com.example/$repo/releases/download/r12/wearhyst-12.whc",
            "https://github.com/other/repository/releases/download/r12/wearhyst-12.whc",
            "https://github.com/$repo/releases/download/r12/wearhyst-99.whc",
        )) assertThrows(IllegalArgumentException::class.java) {
            selectCatalogueRelease(repo, 11, "current", listOf(asset(12).copy(downloadUrl = url)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            selectCatalogueRelease(repo, 11, "current", listOf(asset(12, 201326593)))
        }
    }
}
