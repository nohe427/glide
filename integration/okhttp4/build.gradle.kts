plugins {
    id("glide.android.library")
    id("glide.api.compat")
    id("glide.dokka")
    id("glide.maven.publish")
}

android {
    namespace = "com.bumptech.glide.integration.okhttp4"
}

dependencies {
    implementation(project(":library"))
    annotationProcessor(project(":annotation:compiler"))

    api(libs.okhttp4)
    api(libs.androidx.annotation)
}