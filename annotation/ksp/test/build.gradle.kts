plugins {
    id("glide.android.library")
    id("glide.quality.kotlin")
}

glideBase {
    enableDokka.set(false)
    enableKtfmt.set(false)
}

android {
    namespace = "com.bumptech.glide.annotation.ksp.test"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(11))
    }
}

dependencies {
    implementation(libs.junit)
    implementation(project(":annotation:ksp"))
    implementation(libs.ksp.compiletesting)
    implementation(libs.truth)

    testImplementation(project(":annotation:ksp"))
    testImplementation(project(":annotation"))
    testImplementation(project(":library"))
    testImplementation(libs.findbugs.jsr305)
    testImplementation(libs.kotlin.test)
}
