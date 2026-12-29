// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.toolkit

fun main() {
    val candidates = listOf(Candidate(2, Fidelity.UNSUPPORTED), Candidate(3, Fidelity.EXACT),
        Candidate(4, Fidelity.EXACT), Candidate(5, Fidelity.EXACT))
    check((34..37).map { WatchProfile(it).maxWff } == listOf(2, 3, 4, 5))
    check(WatchProfile(33).maxWff == 0)
    check(WatchProfile(37, 3).maxWff == 3)
    check(ProfileSelector.select(WatchProfile(34), candidates) == null)
    check(ProfileSelector.select(WatchProfile(35), candidates)?.wff == 3)
    check(ProfileSelector.select(WatchProfile(37), candidates)?.wff == 5)
    check(ProfileSelector.select(WatchProfile(37), candidates, requestedWff = 4)?.wff == 4)
    check(ProfileSelector.select(WatchProfile(35), candidates, requestedWff = 4) == null)
    val degraded = listOf(Candidate(2, Fidelity.DEGRADED))
    check(ProfileSelector.select(WatchProfile(34), degraded) == null)
    check(ProfileSelector.select(WatchProfile(34), degraded, true)?.wff == 2)
    check(WatchProfile(35, pushApiAvailable = true).deployment == Deployment.USER_AUTHORIZED_INSTALL)
    check(WatchProfile(36, pushApiAvailable = true).deployment == Deployment.WATCH_FACE_PUSH)
    check(WatchProfile(37).deployment == Deployment.USER_AUTHORIZED_INSTALL)
    val prefix = """<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="studio.demo">
        <uses-sdk android:minSdkVersion="36" android:targetSdkVersion="36"/>
        <application android:hasCode="false">
        <property android:name="com.google.wear.watchface.format.version" android:value="4"/>
        </application></manifest>"""
    for (v in 2..5) {
        val output = ManifestProfiles.adapt(prefix.toByteArray(), v).decodeToString()
        check("studio.demo" in output)
        check("android:minSdkVersion=\"${v+32}\"" in output)
        check("android:targetSdkVersion=\"${v+32}\"" in output)
        check("android:value=\"$v\"" in output)
    }
    check(runCatching { ManifestProfiles.adapt(("<!DOCTYPE manifest [<!ENTITY a SYSTEM 'file:///tmp/no'>]>" + prefix).toByteArray(), 2) }.isFailure)
    check(runCatching { ManifestProfiles.adapt(prefix.replace("false","true").toByteArray(), 2) }.isFailure)
    println("Profile selection, strict fidelity, watch API routing, manifest adaptation, XXE rejection: PASS")
}
