plugins {
    id("glide.android.application")
}

glideBase {
    enableDokka.set(false)
    enableKtfmt.set(false)
}

android {
    namespace = "com.bumptech.glide.samples.svg"

    defaultConfig {
        versionCode = 1
        versionName = "1.0"
    }
}

dependencies {
    implementation(project(":library"))
    annotationProcessor(project(":annotation:compiler"))
    implementation(libs.svg)
    implementation(libs.androidx.fragment)
}