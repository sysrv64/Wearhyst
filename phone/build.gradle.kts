import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "studio.sysrv.wearhyst"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildFeatures { compose = true }
    androidResources { noCompress += "whc" }
    testOptions.unitTests.isIncludeAndroidResources = true
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "studio.sysrv.wearhyst"
        minSdk = 29
        targetSdk = 37
        versionCode = 116
        versionName = "1.2.2"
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
    packaging.resources.merges += setOf("META-INF/LICENSE.md","META-INF/NOTICE.md","META-INF/LICENSE","META-INF/NOTICE","META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    packaging.resources.excludes += setOf(
        "META-INF/DEPENDENCIES",
        "META-INF/INDEX.LIST",
    )
}
// The Android SDK implements only part of the standard Java XML APIs.
// Add the missing interfaces required by the XSD 1.1 engine without shipping
// duplicate platform JAXP/DOM/SAX classes. The input Maven archive is pinned.
val validatorXmlApis = configurations.create("validatorXmlApis") {
    isCanBeResolved = true
    isCanBeConsumed = false
    isTransitive = false
}
val validatorXmlCompatJar = tasks.register<org.gradle.jvm.tasks.Jar>("validatorXmlCompatJar") {
    val inputArchive = validatorXmlApis
    inputs.files(inputArchive)
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false
    includeEmptyDirs = false
    archiveBaseName.set("validator-xml-compat")
    destinationDirectory.set(layout.buildDirectory.dir("generated/validatorXmlCompat"))
    from(providers.provider {
        inputArchive.files.map { archive ->
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(archive.readBytes())
                .joinToString("") { "%02x".format(it) }
            check(digest == "a840968176645684bb01aed376e067ab39614885f9eee44abe35a5f20ebe7fad") {
                "Unexpected xml-apis archive digest: $digest"
            }
            zipTree(archive)
        }
    }) {
        include(
            "javax/xml/stream/**/*.class",
            "javax/xml/transform/stax/*.class",
            "org/w3c/dom/ElementTraversal.class",
            "org/w3c/dom/bootstrap/*.class",
            "org/w3c/dom/events/*.class",
            "org/w3c/dom/ranges/*.class",
            "org/w3c/dom/traversal/*.class",
            "org/w3c/dom/ls/LSLoadEvent.class",
            "org/w3c/dom/ls/LSProgressEvent.class",
            "org/w3c/dom/ls/LSSerializerFilter.class",
        )
    }
    from(rootProject.layout.projectDirectory.dir("Licenses/ValidatorXml")) {
        into("META-INF/wearhyst-validator-xml")
    }
}

dependencies {
    implementation(project(":live-data"))
    add(validatorXmlApis.name, "xml-apis:xml-apis:1.4.01")
    implementation(files(validatorXmlCompatJar))
    // Source-available Eclipse PsychoPath with Xerces's original XSD 1.1 ABI.
    implementation("org.opengis.cite.eclipse.webtools.sse:org.eclipse.wst.xml.xpath2.processor:1.1.5-738bb7b85d") {
        exclude(group = "org.opengis.cite.xerces")
    }
    // The old Rackspace POM supplied ICU; CITE marks it optional.
    implementation("com.ibm.icu:icu4j:4.6")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation(project(":Awa"))
    implementation(project(":wireless"))
    implementation("org.bouncycastle:bcpkix-jdk18on:1.87")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.wearable.watchface.validator:validator-push-android:1.1.0-alpha01") {
        exclude(group = "xml-apis")
        // Google Push 1.1.0-alpha01 POM resolves an incompatible XPath ABI.
        exclude(group = "com.rackspace.eclipse.webtools.sourceediting")
    }
}

// Runtime catalogue bytes are a generated, external signed data artifact, not source.
// Register the generated asset directory through the Android Components API so
// all consumers (including release lint model tasks) receive the producer dependency.
abstract class PrepareBundledCatalogue : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.InputFile
    abstract val scriptFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.Optional
    @get:org.gradle.api.tasks.InputFile
    abstract val catalogueFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.InputFile
    abstract val publicKeyFile: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputDirectory: org.gradle.api.file.DirectoryProperty

    @get:javax.inject.Inject
    abstract val executor: org.gradle.process.ExecOperations

    @org.gradle.api.tasks.TaskAction
    fun prepare() {
        val source = catalogueFile.orNull?.asFile
        executor.exec {
            if (source == null) {
                // An online-only manager still needs the pinned public key.
                // The staging script removes old generated files on this path.
                commandLine(
                    "python3",
                    scriptFile.get().asFile.absolutePath,
                    "--empty",
                    outputDirectory.get().asFile.absolutePath,
                )
            } else {
                commandLine(
                    "python3",
                    scriptFile.get().asFile.absolutePath,
                    source.absolutePath,
                    publicKeyFile.get().asFile.absolutePath,
                    outputDirectory.get().asFile.absolutePath,
                )
            }
        }
    }
}

val explicitCatalogueInput = providers.gradleProperty("wearhystCatalogueFile")
    .orElse(providers.environmentVariable("WEARHYST_CATALOGUE_FILE"))
val defaultCatalogueInput = rootProject.layout.projectDirectory.file("build/catalogue.whc")
val prepareBundledCatalogue = tasks.register<PrepareBundledCatalogue>("prepareBundledCatalogue") {
    group = "build setup"
    description = "Verify and stage an optional signed Wearhyst catalogue; see BUILD-CLEAN.md"
    scriptFile.set(rootProject.layout.projectDirectory.file("scripts/prepare-bundled-catalogue.py"))
    val explicit = explicitCatalogueInput.orNull
    if (explicit != null) {
        // Explicit missing/unreadable or invalid paths are errors, not a
        // reason to silently build an empty catalogue.
        catalogueFile.set(file(explicit))
    } else if (defaultCatalogueInput.asFile.exists()) {
        catalogueFile.set(defaultCatalogueInput)
    }
    publicKeyFile.set(layout.projectDirectory.file("src/main/res/raw/catalogue_key.der"))
    outputDirectory.set(layout.buildDirectory.dir("generated/wearhystCatalogue/assets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(prepareBundledCatalogue, PrepareBundledCatalogue::outputDirectory)
}
