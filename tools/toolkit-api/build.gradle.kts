plugins { kotlin("jvm"); `java-library` }
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    api(project(":FastWWF"))
    api(project(":pack"))
    api(project(":catalogue-api"))
    api(project(":tuck-core"))
}
tasks.register<JavaExec>("selfTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.wearos.toolkit.ProfileSelfTestKt")
}
tasks.check { dependsOn("selfTest") }
