import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Opt in to host-side Compose interaction tests. This source set never goes into the delivered APK.
val guiTests = providers.gradleProperty("guiTests").orNull == "true"
val parallelInstall = providers.gradleProperty("andcodeParallel").orNull == "true"
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

android {
    if (guiTests) {
        testOptions.unitTests.isIncludeAndroidResources = true
        sourceSets.getByName("test").kotlin.directories.add("src/guiTest/kotlin")
    }
    namespace = "dev.andcode.workbench"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = if (parallelInstall) "dev.andcode.workbench.parallel" else "dev.andcode.workbench"
        manifestPlaceholders["andcodeAppLabel"] = if (parallelInstall) "Suti-Code 并装版" else "Suti-Code"
        minSdk = 26
        targetSdk = 35
        versionCode = 109
        versionName = "1.6.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val path = keystoreProps.getProperty("storeFile")
            if (!path.isNullOrBlank()) {
                storeFile = rootProject.file(path)
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    // Keep the stable APK name/signing identity; production delivery does not expose debug hooks.
    buildTypes {
        getByName("debug") {
            isDebuggable = guiTests
            isJniDebuggable = false
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            isJniDebuggable = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += setOf("**/libandcode_proot.so", "**/libandcode_loader.so", "**/libtalloc.so", "**/libandroid-shmem.so")
        }
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/DEPENDENCIES")
    }
}

dependencies {
    if (guiTests) {
        testImplementation("org.robolectric:robolectric:4.14.1")
        testImplementation("androidx.compose.ui:ui-test-junit4:1.12.1")
        debugImplementation("androidx.compose.ui:ui-test-manifest:1.12.1")
    }
    implementation(project(":core"))
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3:1.5.0-rc01")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.sqlite:sqlite-framework:2.6.2")
    annotationProcessor("androidx.room:room-compiler:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    if (guiTests) debugImplementation("androidx.compose.ui:ui-tooling:1.12.1")
}

// One authoritative runner source for standalone use and APK-managed local execution.
val bundledRunner = tasks.register<Sync>("bundledRunner") {
    from(rootProject.file("tools/andcode-runner.py"))
    into(layout.buildDirectory.dir("generated/runnerAssets/runtime"))
}
android.sourceSets.getByName("main").assets.directories.add(layout.buildDirectory.dir("generated/runnerAssets").get().asFile.path)
tasks.named("preBuild").configure { dependsOn(bundledRunner) }
