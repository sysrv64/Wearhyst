plugins {
    kotlin("jvm") version "2.5.0"
    application
}
repositories { mavenCentral() }
kotlin { jvmToolchain(21) }
application { mainClass.set("studio.sysrv.wearopt.MainKt") }
tasks.jar {
    archiveFileName.set("tuck.jar")
    manifest.attributes["Main-Class"] = application.mainClass.get()
    manifest.attributes["Multi-Release"] = "true"
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from("../Licenses/Tuck/licenses") { into("META-INF/licenses") }
    from("../Licenses/TUCK-NOTICE.txt") { into("META-INF"); rename { "NOTICE.txt" } }
    from("../Licenses/Apache-2.0.txt") { into("META-INF"); rename { "LICENSE" } }
    from("../Licenses/Tuck/NOTICE.txt") { into("META-INF/licenses"); rename { "Tuck-original-NOTICE.txt" } }
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
}
tasks.register<JavaExec>("selfTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.wearopt.SelfTestKt")
}
tasks.check { dependsOn("selfTest") }

tasks.register<JavaExec>("portableSelfTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("studio.sysrv.wearopt.PortableSelfTestKt")
}
tasks.check { dependsOn("portableSelfTest") }
