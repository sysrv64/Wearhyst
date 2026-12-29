// AGP 9+ built-in Kotlin; no duplicate kotlin("android") plugin.
plugins { id("com.android.library") }
android {
    namespace = "studio.sysrv.wearopt.android"
    compileSdk = 37
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    // Integrated FastWWF uses :tuck-core; standalone Tuck uses :core.
    api(project(if (rootProject.findProject(":tuck-core") != null) ":tuck-core" else ":core"))
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
