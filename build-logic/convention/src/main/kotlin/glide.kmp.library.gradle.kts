import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import com.bumptech.glide.buildlogic.convention.glideCatalogVersionInt
import org.gradle.api.plugins.ExtensionAware
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
  id("org.jetbrains.kotlin.multiplatform")
  id("com.android.kotlin.multiplatform.library")
  id("glide.base")
  id("glide.quality.kotlin")
}

private val defaultCompileSdk = glideCatalogVersionInt("compile-sdk-version", 37)
private val defaultMinSdk = glideCatalogVersionInt("min-sdk-version", 23)

kotlin {
  jvmToolchain(21)

  // Keep JDK 21 toolchain for compilation while aligning emitted JVM/Android bytecode to Java 11
  // so downstream KMP consumers targeting JvmTarget.JVM_11 can inline public functions cleanly.
  targets.withType(KotlinJvmTarget::class.java).configureEach {
    compilerOptions {
      jvmTarget.set(JvmTarget.JVM_11)
    }
  }

  @OptIn(ExperimentalAbiValidation::class)
  abiValidation()

  (this as ExtensionAware).extensions.configure(KotlinMultiplatformAndroidLibraryTarget::class.java) {
    compileSdk = defaultCompileSdk
    minSdk = defaultMinSdk
    compilerOptions {
      jvmTarget.set(JvmTarget.JVM_11)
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
  }
}

tasks.withType<KotlinJvmCompile>().configureEach {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_11)
  }
}

tasks.register("checkAbi") {
  group = "verification"
  description = "Checks Kotlin Multiplatform public ABI dumps via checkKotlinAbi."
  dependsOn("checkKotlinAbi")
}

plugins.withType<WasmNodeJsPlugin> {
  extensions.configure<WasmNodeJsEnvSpec> {
    downloadBaseUrl.set(null as String?)
  }
}

@OptIn(ExperimentalWasmDsl::class)
run {
  plugins.withType<BinaryenPlugin> {
    extensions.configure<BinaryenEnvSpec> {
      downloadBaseUrl.set(null as String?)
    }
  }
}
