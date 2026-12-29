pluginManagement {
    plugins { id("com.android.library") version "9.5.3" }
    repositories {
        google { content { includeGroupByRegex("com[.]android.*"); includeGroupByRegex("androidx.*"); includeGroupByRegex("com[.]google.*") } }
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google { content { includeGroupByRegex("com[.]android.*"); includeGroupByRegex("androidx.*"); includeGroupByRegex("com[.]google[.]android.*"); includeGroup("com.google.testing.platform") } }
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroup("com.github.xgouchet") } }
    }
}
rootProject.name = "Wearhyst"
include(":phone", ":watch")
listOf("FastWWF","pack","catalogue-api","toolkit-api","Awa","tuck-core").forEach {
    include(":$it")
    project(":$it").projectDir = file("tools/" + if(it=="tuck-core") "Tuck/core" else it)
}
if (providers.gradleProperty("includeAndroid").orNull=="true") {
    include(":tuck-android",":pack-android")
    project(":tuck-android").projectDir=file("tools/Tuck/android")
    project(":pack-android").projectDir=file("tools/pack/android")
}
include(":wireless")
project(":wireless").projectDir=file("tools/WearBox")

include(":wear-runtime")
project(":wear-runtime").projectDir = file("tools/WearRuntime")

include(":Verity")
project(":Verity").projectDir = file("tools/Verity")

include(":live-data")
project(":live-data").projectDir = file("tools/LiveData")
