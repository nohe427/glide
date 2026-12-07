plugins {
    id("glide.android.application")
}

glideBase {
    warningsAsErrors.set(false)
    enableKtfmt.set(false)
}

android {
    namespace = "com.bumptech.glide.samples.imgur"

    defaultConfig {
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
        }
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(project(":library"))
    annotationProcessor(project(":annotation:compiler"))

    implementation(libs.dagger.runtime)
    implementation(libs.dagger.android)
    annotationProcessor(libs.dagger.compiler)
    annotationProcessor(libs.dagger.android.processor)

    implementation(libs.okhttp3)
    implementation(libs.retrofit.runtime)
    implementation(libs.retrofit.gson)
    implementation(libs.retrofit.rxjava)

    implementation(libs.rx.android)
    implementation(libs.rx.java)

    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.cardview)
    implementation(libs.androidx.recyclerview)

    // Fixes a compilation warning related to dagger, see
    // https://github.com/google/guava/issues/2721.
    compileOnly(libs.errorprone.annotations)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
}