plugins {
    id("com.android.library")
}

android {
    namespace = "com.bumptech.glide.compatjavatest"
    compileSdk = libs.versions.compile.sdk.version.get().toInt()

    defaultConfig {
        minSdk = libs.versions.min.sdk.version.get().toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    testOptions.unitTests.isIncludeAndroidResources = true
    testOptions.unitTests.all { testTask ->
        testTask.maxHeapSize = rootProject.extra.get("TEST_JVM_MEMORY_SIZE") as String
        testTask.maxParallelForks = if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") 1 else 2
    }
}

dependencies {
    implementation(project(":library"))
    implementation(libs.androidx.annotation)

    annotationProcessor(project(":annotation:compiler"))

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.test.runner)
}
