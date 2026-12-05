plugins {
    id("glide.android.library")
    id("glide.api.compat")
    id("glide.dokka")
    id("glide.maven.publish")
}

android {
    namespace = "com.bumptech.glide.integration.recyclerview"
}


dependencies {
    implementation(project(":library"))
    compileOnly(libs.androidx.recyclerview)
    compileOnly(libs.androidx.fragment)
}