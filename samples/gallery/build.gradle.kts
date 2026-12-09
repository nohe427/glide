plugins {
    id("glide.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("glide.quality.kotlin")
}

glideBase {
    enableKtfmt.set(false)
}

kotlin {
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(11))
    }
}

android {
    namespace = "com.bumptech.glide.samples.gallery"

    defaultConfig {
        minSdk = 29
        // Override targetSdk locally to match compileSdk (>= 34) for Android 13+ granular media
        // and Android 14+ Selected Photos Access without altering shared libs.versions.toml.
        targetSdk = libs.versions.compile.sdk.version.get().toInt()
        versionCode = 1
        versionName = "1.0"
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
        create("benchmark") {
            initWith(getByName("release"))
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

tasks.withType<Test>().configureEach {
    if (name.contains("Benchmark")) {
        enabled = false
    }
}

dependencies {
    implementation(project(":library"))
    implementation(project(":integration:compose"))
    implementation(project(":integration:ktx"))

    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.core.ktx)
    implementation(libs.coroutines.core)
    implementation(libs.coroutines.android)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)

    ksp(project(":annotation:ksp"))

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.coroutines.test)
}