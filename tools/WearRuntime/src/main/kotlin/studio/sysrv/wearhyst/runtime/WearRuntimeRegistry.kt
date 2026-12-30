// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.runtime

import studio.sysrv.wearhyst.live.LiveWire

/** Fixed, reviewable capabilities of the companion APK; never supplied by catalogue content. */
object WearRuntimeRegistry {
    const val VERSION = 4
    const val CAPABILITY_ID = "local-countdown-v1"
    const val COMPONENT_CLASS = "studio.sysrv.wearhyst.runtime.CountdownDataSource"
    const val COMPONENT = "studio.sysrv.wearhyst/$COMPONENT_CLASS"

    enum class DataType {
        SHORT_TEXT,
        RANGED_VALUE,
    }

    data class Capability(val id: String, val component: String, val types: Set<DataType>)

    val capabilities: List<Capability> =
        listOf(
            Capability(CAPABILITY_ID, COMPONENT, DataType.entries.toSet()),
            Capability(LiveWire.CAPABILITY, LiveWire.JOURNEY_COMPONENT, DataType.entries.toSet()),
            Capability(LiveWire.CAPABILITY, LiveWire.DEADLINE_COMPONENT, DataType.entries.toSet()),
            Capability(
                LiveWire.WINDOW_CAPABILITY,
                LiveWire.WINDOW_COMPONENT,
                setOf(DataType.RANGED_VALUE),
            ),
            Capability(
                LiveWire.WAYMARK_CAPABILITY,
                LiveWire.WAYMARK_COMPONENT,
                setOf(DataType.RANGED_VALUE),
            ),
        )
}
