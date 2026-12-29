plugins {
    id("com.android.application")
}
android {
    namespace = "studio.sysrv.wearhyst"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "studio.sysrv.wearhyst"
        minSdk = 36
        targetSdk = 37
        versionCode = 111
        versionName = "1.1.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    val signingFile = System.getenv("WEARHYST_STORE")
    if (signingFile != null) {
        val config = signingConfigs.create("distribution") {
            storeFile = file(signingFile)
            storePassword = System.getenv("WEARHYST_PASSWORD")
            keyAlias = System.getenv("WEARHYST_KEY_ALIAS") ?: "wearhyst"
            keyPassword = System.getenv("WEARHYST_KEY_PASSWORD") ?: storePassword
        }
        buildTypes.getByName("release").signingConfig = config
    }
    packaging.resources.excludes += setOf("META-INF/DEPENDENCIES","META-INF/INDEX.LIST")
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation(project(":wear-runtime"))
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.wear.watchfacepush:watchfacepush:1.0.0")
}
