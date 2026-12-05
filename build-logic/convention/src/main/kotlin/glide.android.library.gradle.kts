import com.android.build.api.dsl.LibraryExtension
import com.bumptech.glide.buildlogic.convention.glideCatalogVersionInt
import org.gradle.api.JavaVersion

plugins {
  id("com.android.library")
  id("glide.base")
}

private val defaultCompileSdk = glideCatalogVersionInt("compile-sdk-version", 37)
private val defaultMinSdk = glideCatalogVersionInt("min-sdk-version", 23)

extensions.configure(LibraryExtension::class.java) {
  compileSdk = defaultCompileSdk

  defaultConfig {
    minSdk = defaultMinSdk
  }

  lint {
    warningsAsErrors = true
    quiet = true
    abortOnError = true
    disable +=
      setOf(
        "AndroidGradlePluginVersion",
        "GradleDependency",
        "ExpiredTargetSdkVersion",
        "SimilarGradleDependency",
      )
  }

  // We don't need a BuildConfig constants class.
  buildFeatures {
    buildConfig = false
  }

  // Signing isn't relevant to a library. Our signing is done via
  // a GPG key at upload time, there's no APK to sign.
  buildTypes {
    release {
      signingConfig = signingConfigs.getByName("debug")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
  }
}
