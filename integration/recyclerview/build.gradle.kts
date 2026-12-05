plugins {
    id("glide.android.library")
    id("glide.api.compat")
}

android {
    namespace = "com.bumptech.glide.integration.recyclerview"
}


dependencies {
    implementation(project(":library"))
    compileOnly(libs.androidx.recyclerview)
    compileOnly(libs.androidx.fragment)
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")