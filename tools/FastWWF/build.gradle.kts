plugins { kotlin("jvm"); `java-library` }
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
tasks.register<JavaExec>("selfTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.fastwwf.CoreTests")
}
tasks.check { dependsOn("selfTest") }
