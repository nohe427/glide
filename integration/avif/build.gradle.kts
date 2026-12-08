plugins {
    id("glide.android.library")
    id("glide.api.compat")
    id("glide.dokka")
    id("glide.maven.publish")
}

android {
    namespace = "com.bumptech.glide.integration.avif"
}

dependencies {
    implementation(project(":library"))
    implementation(libs.avif)
    implementation(libs.androidx.annotation)

    annotationProcessor(project(":annotation:compiler"))

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.mockito.core)
    testImplementation(libs.robolectric)
}