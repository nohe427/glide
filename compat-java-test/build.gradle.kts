plugins {
    id("glide.android.library")
}

glideBase {
    enableDokka.set(false)
    enableKtfmt.set(false)
}

android {
    namespace = "com.bumptech.glide.compatjavatest"

    testOptions.unitTests.isIncludeAndroidResources = true
    testOptions.unitTests.all { testTask ->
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
