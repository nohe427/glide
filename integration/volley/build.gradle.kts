plugins {
    id("glide.android.library")
    id("glide.api.compat")
}

android {
    namespace = "com.bumptech.glide.integration.volley"

    useLibrary("org.apache.http.legacy")
}

dependencies {
    implementation(project(":library"))
    api(libs.volley)
    api(libs.androidx.annotation)

    annotationProcessor(project(":annotation:compiler"))

    testImplementation(project(":testutil"))
    testImplementation(libs.truth)
    testImplementation(libs.junit)
    testImplementation(libs.mockito.core)
    testImplementation(libs.robolectric)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.test.runner)
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")