plugins { kotlin("jvm"); `java-library` }
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies { api(project(":toolkit-api")) }
tasks.register<JavaExec>("matrix") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("MatrixKt")
    maxHeapSize="1400m"
}

tasks.register<JavaExec>("customizationTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.awa.CustomizationTestMainKt")
    maxHeapSize="1400m"
}

tasks.register<JavaExec>("smoothMotionTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.awa.SmoothMotionTestMainKt")
    maxHeapSize="1400m"
}

tasks.register<JavaExec>("paletteEditorTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.awa.PaletteEditorTestMainKt")
    maxHeapSize="1400m"
}
tasks.register<JavaExec>("nativeMotionOptimizerTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.awa.NativeMotionOptimizerTestMainKt")
    maxHeapSize="1400m"
}

val catalogueMetadataTest = tasks.register<JavaExec>("catalogueMetadataTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.awa.CatalogueMetadataTestMainKt")
}
tasks.check { dependsOn(catalogueMetadataTest) }

// Standalone Kotlin main programs perform assertions explicitly; no JUnit
// test classes are declared in this module. Gradle 9 must not treat the
// deliberately empty discovery as failure; JavaExec failures still fail check.
tasks.test { failOnNoDiscoveredTests.set(false) }
val economyMotionOptimizerTest = tasks.register<JavaExec>("economyMotionOptimizerTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.awa.EconomyMotionOptimizerTestMainKt")
}
tasks.check { dependsOn(economyMotionOptimizerTest) }

val liveProviderTest = tasks.register<JavaExec>("liveProviderTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.awa.LiveProviderTestMainKt")
}
tasks.check { dependsOn(liveProviderTest) }

val flavorCustomizationTest = tasks.register<JavaExec>("flavorCustomizationTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.awa.FlavorCustomizationTestMainKt")
}
tasks.check { dependsOn(flavorCustomizationTest) }
