// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import studio.sysrv.wearos.catalogue.BundleDescriptor
import studio.sysrv.wearos.catalogue.CatalogueEntry
import studio.sysrv.wearos.catalogue.PreviewDescriptor

fun main() {
    val caps = setOf(PHONE_LIVE_CAPABILITY, CALENDAR_WINDOW_CAPABILITY, WAYMARK_ROUTE_CAPABILITY)
    fun fixture(name: String, primary: String): ByteArray =
        """
        <WatchFace width="480" height="480"><Scene>
        <ComplicationSlot slotId="2" x="0" y="0" width="100" height="100"
            displayName="$name" supportedTypes="RANGED_VALUE EMPTY">
           <DefaultProviderPolicy primaryProvider="$primary" primaryProviderType="RANGED_VALUE"
               defaultSystemProvider="EMPTY" defaultSystemProviderType="EMPTY"/>
           <Complication type="RANGED_VALUE"/><Complication type="EMPTY"/>
        </ComplicationSlot></Scene></WatchFace>
    """
            .trimIndent()
            .toByteArray()

    val hash = "0".repeat(64)
    for ((label, provider, component) in
        listOf(
            Triple(
                "live_journey",
                WEARHYST_JOURNEY,
                "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.JourneyDataSource",
            ),
            Triple(
                "live_deadline",
                WEARHYST_DEADLINE,
                "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.DeadlineDataSource",
            ),
            Triple(
                "live_calendar_window",
                WEARHYST_CALENDAR_WINDOW,
                "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.CalendarWindowDataSource",
            ),
            Triple(
                "live_waymark_route",
                WEARHYST_WAYMARK_ROUTE,
                "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.WaymarkRouteDataSource",
            ),
        )) {
        val bytes = fixture(label, component)
        val spec = FaceCustomization.inspect(bytes)
        val d =
            Design(
                CatalogueEntry(
                    "example",
                    "Example",
                    "test.example",
                    1,
                    "1.0",
                    4,
                    36,
                    36,
                    hash,
                    hash,
                    emptyList(),
                    BundleDescriptor("bundle.zip", hash, 32L, 1, 32L),
                    PreviewDescriptor("preview.png", hash, 32L, 1, 1, "image/png"),
                ),
                false,
                spec.palette,
                spec.slots,
                spec.listPalettes,
            )
        check(d.providerChoices(2, 4) == listOf(AS_DESIGNED, "EMPTY"))
        check(d.providerChoices(2, 4, caps) == listOf(AS_DESIGNED, "EMPTY", provider))
        if (provider == WEARHYST_CALENDAR_WINDOW) {
            check(
                d.providerChoices(2, 4, setOf(PHONE_LIVE_CAPABILITY)) ==
                    listOf(AS_DESIGNED, "EMPTY")
            )
            check(
                d.providerChoices(2, 4, setOf(CALENDAR_WINDOW_CAPABILITY)) ==
                    listOf(AS_DESIGNED, "EMPTY")
            )
        }
        if (provider == WEARHYST_WAYMARK_ROUTE) {
            check(
                d.providerChoices(2, 4, caps - WAYMARK_ROUTE_CAPABILITY) ==
                    listOf(AS_DESIGNED, "EMPTY")
            )
            check(
                d.providerChoices(2, 4, caps - CALENDAR_WINDOW_CAPABILITY) ==
                    listOf(AS_DESIGNED, "EMPTY")
            )
            check(
                d.providerChoices(2, 4, caps - PHONE_LIVE_CAPABILITY) ==
                    listOf(AS_DESIGNED, "EMPTY")
            )
        }
        check(FaceCustomization.edit(bytes, d, Options(), 4) === bytes)
        check(
            runCatching {
                FaceCustomization.edit(bytes, d, Options(icons = mapOf(2 to provider)), 4)
            }
                .isFailure
        )
        check(
            runCatching {
                FaceCustomization.edit(
                    bytes,
                    d,
                    Options(icons = mapOf(2 to "WATCH_BATTERY")),
                    4,
                    caps,
                )
            }
                .isFailure
        )
        val off =
            FaceCustomization.edit(bytes, d, Options(icons = mapOf(2 to "EMPTY")), 4)
                .decodeToString()
        check("primaryProvider=" !in off)
        val on =
            FaceCustomization.edit(bytes, d, Options(icons = mapOf(2 to provider)), 4, caps)
                .decodeToString()
        check(
            "primaryProvider=\"$component\"" in on && "primaryProviderType=\"RANGED_VALUE\"" in on
        )
    }
    val general = SlotSpec(0, setOf("SHORT_TEXT", "EMPTY"), "EMPTY", "metric")
    check(WEARHYST_JOURNEY !in providers(general, 4, emptySet()))
    check(WEARHYST_JOURNEY in providers(general, 4, caps))
    check(providerType(WEARHYST_JOURNEY, general.types, 4, caps) == "SHORT_TEXT")
    val genericRange = SlotSpec(1, setOf("RANGED_VALUE", "EMPTY"), "EMPTY", "generic")
    check(WEARHYST_CALENDAR_WINDOW !in providers(genericRange, 4, caps))
    check(WEARHYST_WAYMARK_ROUTE !in providers(genericRange, 4, caps))
    println("Live provider Awa policy: PASS")
}
