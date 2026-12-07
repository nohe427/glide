import org.gradle.api.initialization.resolve.RepositoriesMode

pluginManagement {
  includeBuild("build-logic")
  repositories {
    gradlePluginPortal()
    google()
    mavenCentral()
  }
}

plugins {
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
    exclusiveContent {
      forRepository {
        ivy("https://nodejs.org/dist/") {
          name = "Node Distributions at https://nodejs.org/dist"
          patternLayout { artifact("v[revision]/[artifact](-v[revision]-[classifier]).[ext]") }
          metadataSources { artifact() }
          content { includeModule("org.nodejs", "node") }
        }
      }
      filter { includeGroup("org.nodejs") }
    }
    exclusiveContent {
      forRepository {
        ivy("https://github.com/yarnpkg/yarn/releases/download/") {
          name = "Yarn Distributions at https://github.com/yarnpkg/yarn/releases/download"
          patternLayout { artifact("v[revision]/[artifact](-v[revision]).[ext]") }
          metadataSources { artifact() }
          content { includeModule("com.yarnpkg", "yarn") }
        }
      }
      filter { includeGroup("com.yarnpkg") }
    }
    exclusiveContent {
      forRepository {
        ivy("https://github.com/WebAssembly/binaryen/releases/download/") {
          name = "Binaryen Distributions at https://github.com/WebAssembly/binaryen/releases/download"
          patternLayout {
            artifact("version_[revision]/binaryen-version_[revision]-[classifier].[ext]")
          }
          metadataSources { artifact() }
          content { includeModule("com.github.webassembly", "binaryen") }
        }
      }
      filter { includeGroup("com.github.webassembly") }
    }
  }
}

rootProject.name = "glide-parent"

include(":glide-core")

include(":glide-ktor")

include(":glide-compose")

include(":glide-compose-resources")

include(":glide-parity-tests")

include(":library")

include(":library:test")

include(":instrumentation")

include(":annotation")

include(":annotation:compiler")

// include(":annotation:compiler:test")
include(":annotation:ksp")

include(":annotation:ksp:test")

include(":annotation:ksp:integrationtest")

include(":benchmark")

include(":benchmark-macro")

include(":benchmark-kmp")

include(":third_party:gif_decoder")

include(":third_party:disklrucache")

include(":samples:flickr")

include(":samples:giphy")

include(":samples:svg")

include(":samples:gallery")

include(":samples:contacturi")

include(":samples:imgur")

include(":samples:kmp-gallery:shared")

include(":samples:kmp-gallery:androidApp")

include(":samples:kmp-gallery:wasmJsApp")

include(":samples:kmp-svg:shared")

include(":samples:kmp-svg:androidApp")

include(":samples:kmp-giphy:shared")

include(":samples:kmp-giphy:androidApp")

include(":samples:kmp-flickr:shared")

include(":samples:kmp-flickr:androidApp")

include(":samples:kmp-equivalence-tests")

include(":integration")

include(":integration:avif")

include(":integration:compose")

include(":integration:concurrent")

include(":integration:cronet")

include(":integration:gifencoder")

include(":integration:ktx")

include(":integration:okhttp")

include(":integration:okhttp3")

include(":integration:okhttp4")

include(":integration:recyclerview")

include(":integration:sqljournaldiskcache")

include(":integration:volley")

include(":testutil")

include(":mocks")

include(":compat-java-test")
