plugins {
    id("glide.android.library")
}

android {
    namespace = "com.bumptech.glide.integration.okhttp3"
}

dependencies {
    implementation(project(":library"))
    annotationProcessor(project(":annotation:compiler"))

    api(libs.okhttp3)
    api(libs.androidx.annotation)
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")