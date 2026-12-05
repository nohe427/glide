plugins {
  id("glide.java.library")
  id("glide.api.compat")
  id("glide.dokka")
  id("glide.maven.publish")
}

glideApiCompat {
  enableMetalava.set(true)
}