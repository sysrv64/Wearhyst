plugins { kotlin("jvm") }
java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    sourceSets.named("main") {
        kotlin.srcDir("../src/main/kotlin")
        kotlin.exclude("**/Main.kt") // Desktop-only ImageIO, filesystem and optional cwebp.
    }
}
