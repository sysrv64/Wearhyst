// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import studio.sysrv.wearos.catalogue.BundleDescriptor
import studio.sysrv.wearos.catalogue.CatalogueEntry
import studio.sysrv.wearos.catalogue.PreviewDescriptor

/** Awa must never remove a palette/list option named by an authored native Flavor. */
fun main() {
    val xml =
        """
        <WatchFace width="480" height="480">
          <UserConfigurations>
            <ColorConfiguration id="accent" displayName="Accent" defaultValue="default">
              <ColorOption id="default" colors="#123456" displayName="Default"/>
              <ColorOption id="locked" colors="#223344" displayName="Locked"/>
              <ColorOption id="free" colors="#334455" displayName="Free"/>
            </ColorConfiguration>
            <ListConfiguration id="theme" displayName="Theme" defaultValue="default">
              <ListOption id="default" displayName="Default"/>
              <ListOption id="locked" displayName="Locked"/>
              <ListOption id="free" displayName="Free"/>
            </ListConfiguration>
            <Flavors defaultValue="initial">
              <Flavor id="initial" displayName="Initial">
                <Configuration id="accent" optionId="default"/>
                <Configuration id="theme" optionId="default"/>
              </Flavor>
              <Flavor id="alternate" displayName="Alternate">
                <Configuration id="accent" optionId="locked"/>
                <Configuration id="theme" optionId="locked"/>
              </Flavor>
            </Flavors>
          </UserConfigurations>
          <Scene>
            <PartDraw x="0" y="0" width="480" height="480">
              <Rectangle x="0" y="0" width="480" height="480"><Fill color="[CONFIGURATION.accent.0]"/></Rectangle>
            </PartDraw>
            <Condition><Expressions><Expression name="theme">[CONFIGURATION.theme] == "locked"</Expression></Expressions>
              <Compare expression="theme"><Group x="0" y="0" width="480" height="480"/></Compare>
            </Condition>
          </Scene>
        </WatchFace>
        """
            .trimIndent()
            .toByteArray()
    val spec = FaceCustomization.inspect(xml)
    val hash = "0".repeat(64)
    val face =
        Design(
            CatalogueEntry(
                "flavor",
                "Flavor",
                "test.flavor",
                1,
                "1.0",
                2,
                34,
                34,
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
    val palette = requireNotNull(face.palette)
    check(!palette.presets.single { it.id == "locked" }.removable)
    check(palette.presets.single { it.id == "free" }.removable)
    val theme = face.listPalettes.single { it.id == "theme" }
    check(!theme.presets.single { it.id == "locked" }.removable)
    check(theme.presets.single { it.id == "free" }.removable)
    val hostileColor = Options(removedPresets = setOf("locked"))
    val hostileList = Options(listRemovals = mapOf("theme" to setOf("locked")))
    for (hostile in listOf(hostileColor, hostileList)) {
        check(face.normalizedOptions(hostile, 2) == Options())
        check(runCatching { FaceCustomization.edit(xml, face, hostile, 2) }.isFailure)
    }
    val benign =
        Options(
            removedPresets = setOf("free"),
            listRemovals = mapOf("theme" to setOf("free")),
            presetColors = mapOf("locked" to listOf("#987654")),
        )
    val edited = FaceCustomization.edit(xml, face, benign, 2)
    val actual = FaceCustomization.inspect(edited)
    check(actual.palette!!.presets.map { it.id } == listOf("default", "locked"))
    check(actual.palette.presets.single { it.id == "locked" }.colors == listOf("#987654"))
    check(actual.listPalettes.single().presets.map { it.id } == listOf("default", "locked"))
    val rewritten = edited.decodeToString()
    check(rewritten.contains("id=\"accent\" optionId=\"locked\""))
    check(rewritten.contains("id=\"theme\" optionId=\"locked\""))
    check(FaceCustomization.edit(xml, face, Options(), 2) === xml)
    println("Awa native flavor option protection and benign editing passed")
}
