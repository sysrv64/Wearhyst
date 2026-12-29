pluginManagement {
    plugins {
        kotlin("jvm") version "2.5.0"
        id("com.android.library") version "9.5.3"
    }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "tuck"
include(":core")
// Desktop CLI keeps its SDK-free build; Android module explicitly opt-in.
if (providers.gradleProperty("includeAndroid").orNull == "true") include(":android")
