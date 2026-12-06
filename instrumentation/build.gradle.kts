plugins {
    id("glide.android.application")
}

glideBase {
    enableKtfmt.set(false)
}

tasks.matching { it.name == "lint" }.configureEach {
    enabled = false
}

android {
    namespace = "com.bumptech.glide.instrumentation"

    defaultConfig {
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        multiDexEnabled = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildTypes {
        getByName("debug") {
            isDefault = true
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
        managedDevices {
            localDevices {
                create("pixel2Api26") {
                    device = "Pixel 2"
                    apiLevel = 26
                    systemImageSource = "aosp-atd"
                }
                create("pixel6Api34") {
                    device = "Pixel 6"
                    apiLevel = 34
                    systemImageSource = "aosp-atd"
                }
            }
            groups {
                create("ciNightly") {
                    targetDevices.add(localDevices.getByName("pixel2Api26"))
                    targetDevices.add(localDevices.getByName("pixel6Api34"))
                }
            }
        }
    }
}

dependencies {
    annotationProcessor(project(":annotation:compiler"))
    implementation(project(":library"))
    implementation(libs.androidx.multidex)
    implementation(libs.androidx.appcompat)

    androidTestImplementation(project(":library"))
    androidTestImplementation(project(":mocks"))
    androidTestImplementation(project(":testutil"))
    androidTestImplementation(libs.mockito.android)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.espresso.idling)
    androidTestImplementation(libs.androidx.espresso)
    androidTestImplementation(libs.truth)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.exifinterface)
    androidTestImplementation(libs.findbugs.jsr305)

    testImplementation(project(":testutil"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.test.runner)
}