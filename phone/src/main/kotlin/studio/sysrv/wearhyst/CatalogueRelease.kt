// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import java.net.URI

data class Release(val tag: String, val url: String, val size: Long, val rev: Long)

internal data class CatalogueReleaseAsset(val name: String, val downloadUrl: String, val bytes: Long)

/** GitHub release metadata selects a transport candidate only. Its bytes are
 * trusted by Library.stage only after signature, revision and digest checks. */
internal fun selectCatalogueRelease(
    repo: String,
    currentRevision: Long,
    tag: String,
    assets: List<CatalogueReleaseAsset>,
): Release? {
    require(Regex("[A-Za-z0-9-]+/[a-zA-Z0-9._-]+").matches(repo))
    require(currentRevision >= 0)
    require(tag.length in 1..128 && tag.none(Char::isISOControl))
    require(assets.size <= 1000)
    val releaseName = Regex("wearhyst-([1-9][0-9]{0,18})[.]whc")
    val releases = buildList {
        for (asset in assets) {
            val match = releaseName.matchEntire(asset.name) ?: continue
            val revision = match.groupValues[1].toLongOrNull() ?: continue
            if (revision <= currentRevision) continue
            val uri = URI(asset.downloadUrl)
            require(
                uri.scheme == "https" && uri.host == "github.com" &&
                    uri.port == -1 && uri.userInfo == null && uri.rawQuery == null &&
                    uri.rawFragment == null &&
                    uri.rawPath.startsWith("/$repo/releases/download/") &&
                    uri.rawPath.endsWith("/" + asset.name) &&
                    uri.path.split('/').none { it == "." || it == ".." || '\\' in it }
            ) { "Catalogue asset must use the configured repository's HTTPS release path" }
            require(asset.bytes in 128..201326592) { "Catalogue asset size out of range" }
            add(Release(tag, asset.downloadUrl, asset.bytes, revision))
        }
    }
    return releases.maxByOrNull { it.rev }
}
