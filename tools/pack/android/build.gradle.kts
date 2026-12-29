plugins {
    id("com.android.library")
}

android {
    namespace = "studio.sysrv.fastwwf.pack.android"
    compileSdk = 37
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
}

dependencies {
    api(project(":pack"))
}

val nativeDirectory = layout.projectDirectory.dir("../native")
val jniOutput = layout.buildDirectory.dir("generated/fastwwf/jniLibs")
val assetOutput = layout.buildDirectory.dir("generated/fastwwf/assets")

val buildNativePack = tasks.register<Exec>("buildNativePack") {
    inputs.files(
        nativeDirectory.file("Cargo.toml"),
        nativeDirectory.file("Cargo.lock"),
        nativeDirectory.file("pack-fastwwf.patch"),
        nativeDirectory.file("prepare-pack.sh"),
        nativeDirectory.file("build-android.sh"),
        nativeDirectory.file("collect-notices.py"),
        nativeDirectory.dir("src")
    )
    inputs.property("abis", providers.environmentVariable("FASTWWF_ANDROID_ABIS").orElse("arm64-v8a,x86_64,armeabi-v7a"))
    outputs.dir(jniOutput)
    outputs.dir(assetOutput)
    commandLine(
        "bash", nativeDirectory.file("build-android.sh").asFile.absolutePath,
        jniOutput.get().asFile.absolutePath, assetOutput.get().asFile.absolutePath
    )
}
android.sourceSets.named("main") {
    jniLibs.srcDir(jniOutput)
    assets.srcDir(assetOutput)
}
tasks.named("preBuild").configure { dependsOn(buildNativePack) }
