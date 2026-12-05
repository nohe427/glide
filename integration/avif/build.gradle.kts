plugins {
    id("glide.android.library")
    id("glide.api.compat")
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

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")