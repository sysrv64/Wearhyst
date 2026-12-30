plugins { kotlin("jvm"); application }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(project(":Awa"))
    runtimeOnly("com.twelvemonkeys.imageio:imageio-webp:3.15.3")
}
application { mainClass.set("studio.sysrv.verity.MainKt") }

val hostTestNames = listOf("WffExpressionTest","SceneVerifierTest","PackageVerifierTest","VisualVerifierTest","ContractVerifierTest","ToolTrustTest","RegressionFixtureTest","SceneRendererTest","RenderDrawTest","RenderTextTest","RenderCliTest","TuckProofVerifierTest","FlavorSupportTest")
val hostTests = hostTestNames.map { testName ->
    tasks.register<JavaExec>("run" + testName) {
        dependsOn(tasks.testClasses)
        classpath = sourceSets.test.get().runtimeClasspath
        mainClass.set("studio.sysrv.verity." + testName)
        jvmArgs("-Djava.awt.headless=true")
        maxHeapSize = "2g"
    }
}
tasks.register("hostRegression") { dependsOn(hostTests) }
tasks.check { dependsOn(hostTests) }
