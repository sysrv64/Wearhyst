// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.runtime

import android.content.Context
import java.time.Instant

/** App-private and bounded. A system instance ID belongs to a face+slot, never to a remote phone. */
internal class CountdownStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "wear_runtime_countdown_v1", Context.MODE_PRIVATE
    )

    fun load(instanceId: Int): Countdown? {
        if (instanceId < 0) return null
        return Countdown.decode(runCatching { prefs.getString(key(instanceId), null) }.getOrNull())
    }

    fun save(instanceId: Int, timer: Countdown): Boolean = synchronized(lock) {
        if (instanceId < 0) return@synchronized false
        val key = key(instanceId)
        val editor = prefs.edit()
        if (!prefs.contains(key) && prefs.all.size >= MAX_ENTRIES) {
            // Deactivation also occurs when changing faces, so never delete then. Only free
            // abandoned/expired records when the bounded store is full, never a live timer.
            val cutoff = Instant.now().minusSeconds(Countdown.MAX_DURATION_SECONDS)
            val old = prefs.all.entries.asSequence().filter { (k, v) ->
                k.startsWith("slot_") &&
                    (Countdown.decode(v as? String)?.end?.let { it < cutoff } ?: true)
            }.firstOrNull() ?: return@synchronized false
            editor.remove(old.key)
        }
        // A synchronous, tiny private write is performed off the UI thread by the activity.
        editor.putString(key, timer.encode()).commit()
    }

    private fun key(id: Int) = "slot_$id"

    companion object {
        private const val MAX_ENTRIES = 512
        private val lock = Any()
    }
}
