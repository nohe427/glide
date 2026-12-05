plugins {
  id("glide.java.library")
  id("glide.api.compat")
}

glideApiCompat {
  enableMetalava.set(true)
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")