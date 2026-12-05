plugins {
    id("glide.android.application")
}

glideBase {
    enableDokka.set(false)
    enableKtfmt.set(false)
}

android {
    namespace = "com.bumptech.glide.samples.contacturi"

    defaultConfig {
        versionCode = 1
        versionName = "1.0"
    }
}

dependencies {
    implementation(project(":library"))
    implementation(libs.androidx.appcompat)
    annotationProcessor(project(":annotation:compiler"))
}