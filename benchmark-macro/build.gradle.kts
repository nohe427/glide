plugins {
    id("com.android.test")
    id("glide.base")
    id("glide.quality.kotlin")
}

kotlin { jvmToolchain { languageVersion.set(JavaLanguageVersion.of(11)) } }

android {
    namespace = "com.bumptech.glide.benchmark.macro"
    compileSdk = libs.versions.compile.sdk.version.get().toInt()
    targetProjectPath = ":samples:gallery"
    providers.gradleProperty("benchmarkTargetProject").orNull?.let { targetProjectPath = it }
    experimentalProperties["android.experimental.self-instrumenting"] = true

    defaultConfig {
        minSdk = 29
        targetSdk = libs.versions.target.sdk.version.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        managedDevices {
            localDevices {
                create("pixel6Api34") {
                    device = "Pixel 6"
                    apiLevel = 34
                    systemImageSource = "aosp-atd"
                }
            }
        }
    }
}

androidComponents { beforeVariants(selector().all()) { it.enable = it.buildType == "benchmark" } }

dependencies {
    implementation(libs.androidx.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}
