plugins { id("com.android.library") }
android {
    namespace = "studio.sysrv.wearhyst.wireless"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation("org.bouncycastle:bcpkix-jdk18on:1.87")
    implementation("org.conscrypt:conscrypt-android:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
}
