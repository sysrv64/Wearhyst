// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.content.SharedPreferences

/**
 * Independent saved choices; build output always uses the captured mode.
 * Economy has priority, but disabling it restores the saved smooth-motion choice.
 */
internal data class BuildMode(
    val smoothMotion: Boolean = false,
    val economyBuild: Boolean = false,
) {
    val effectiveSmoothMotion: Boolean
        get() = smoothMotion && !economyBuild

    fun persist(prefs: SharedPreferences) {
        prefs.edit()
            .putBoolean(SMOOTH_KEY, smoothMotion)
            .putBoolean(ECONOMY_KEY, economyBuild)
            .apply()
    }

    companion object {
        private const val SMOOTH_KEY = "smooth.motion"
        private const val ECONOMY_KEY = "build.economy"

        fun load(prefs: SharedPreferences): BuildMode {
            // Read both choices from a single preference snapshot. Legacy or
            // malformed values for one key never erase the other choice.
            val saved = runCatching { prefs.all }.getOrDefault(emptyMap())
            return BuildMode(
                smoothMotion = saved[SMOOTH_KEY] as? Boolean ?: false,
                economyBuild = saved[ECONOMY_KEY] as? Boolean ?: false,
            )
        }
    }
}
