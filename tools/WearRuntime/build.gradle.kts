plugins {
    id("com.android.library")
}

android {
    namespace = "studio.sysrv.wearhyst.runtime"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    defaultConfig { minSdk = 34 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    api(project(":live-data"))
    implementation("androidx.wear.watchface:watchface-complications-data-source:1.3.0")
    implementation("androidx.wear.protolayout:protolayout-expression:1.0.0")
}

dependencies { testImplementation("junit:junit:4.13.2") }
