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
}