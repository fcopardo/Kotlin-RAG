plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "rag.sample"
    compileSdk = 37 // the library compiles against 37 (OkHttp 5 under Ktor); targetSdk unchanged
    defaultConfig {
        applicationId = "rag.sample"
        // `-Pgate`: a second install (rag.sample.gate) for scripted first runs, leaving rag.sample's data alone.
        if (project.hasProperty("gate")) applicationIdSuffix = ".gate"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // ONNX Runtime and SQLite ship native code for four ABIs (~150 MB); phones need arm64 only.
        ndk { abiFilters += "arm64-v8a" }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug") // sample only
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        // Several library modules register services under the same META-INF/services names.
        resources.merges += "META-INF/services/**"
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("rag:android:0.1.0")
    // SentencePiece builds (snowflake-arctic-embed2, embeddinggemma): the tokenizer plugin (SPEC §20.1).
    implementation("rag:tokenizer-sentencepiece:0.1.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")

    // Compose (Phase 15 step 3): a second implementation of the screens, chosen at run time (UiChoice).
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    // Compose tests synchronize through Espresso; older Espresso calls InputManager.getInstance, gone in Android 17.
    androidTestImplementation("androidx.test.espresso:espresso-core:3.8.0-alpha03")

    // The sample's own tests (Phase 15): the screens' logic on the JVM, their views on a device.
    testImplementation(kotlin("test-junit"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation(kotlin("test-junit"))
}
