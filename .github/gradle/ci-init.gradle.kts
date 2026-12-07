import java.net.URI
import org.gradle.api.artifacts.dsl.RepositoryHandler
import org.gradle.api.artifacts.repositories.MavenArtifactRepository

// CI-only Gradle init script to mitigate Maven Central (repo.maven.apache.org) HTTP 429 rate
// limits and transient network failures without modifying project settings.gradle.kts files.
val googleMavenCentralMirrorUrl = "https://maven-central.storage-download.googleapis.com/maven2"
val googleMavenCentralMirrorName = "GoogleMavenCentralMirror"
val mavenCentralUrls =
  setOf(
    "https://repo.maven.apache.org/maven2",
    "https://repo1.maven.org/maven2",
  )
val gradlePluginPortalUrl = "https://plugins.gradle.org/m2"

fun setDefaultSystemProperty(key: String, value: String) {
  if (System.getProperty(key).isNullOrBlank()) {
    System.setProperty(key, value)
  }
}

// Increase transient HTTP/repository retry resilience (defaults in Gradle 9.4.1 are 3 / 1000ms).
setDefaultSystemProperty("org.gradle.internal.repository.max.tentatives", "5")
setDefaultSystemProperty("org.gradle.internal.repository.initial.backoff", "1000")
setDefaultSystemProperty("org.gradle.internal.network.retry.max.attempts", "5")
setDefaultSystemProperty("org.gradle.internal.network.retry.initial.backOff", "1000")

fun URI.normalizedRepoUrl(): String = toString().trimEnd('/').lowercase()

fun RepositoryHandler.findRepoIndex(targetUrls: Set<String>): Int =
  indexOfFirst { repo ->
    repo is MavenArtifactRepository && repo.url.normalizedRepoUrl() in targetUrls
  }

fun RepositoryHandler.ensureGoogleMirrorBefore(
  anchorUrls: Set<String>,
  requireCentralRepo: Boolean,
) {
  val existingMirror =
    firstOrNull { repo ->
      repo is MavenArtifactRepository &&
        repo.url.normalizedRepoUrl() == googleMavenCentralMirrorUrl
    }

  // Remove any pre-seeded mirror before computing anchor indices so index math stays exact.
  if (existingMirror != null) {
    remove(existingMirror)
  }

  val hasCentral = findRepoIndex(mavenCentralUrls) >= 0
  if (requireCentralRepo && !hasCentral) {
    return
  }

  val anchorIdx = findRepoIndex(anchorUrls)
  if (anchorIdx < 0) {
    return
  }

  val mirrorRepo =
    existingMirror
      ?: maven {
        name = googleMavenCentralMirrorName
        url = uri(googleMavenCentralMirrorUrl)
      }.also { remove(it) }

  add(anchorIdx.coerceIn(0, size), mirrorRepo)
}

// Seed pluginManagement before settings scripts run so settings `plugins {}` blocks
// (such as foojay-resolver-convention) also resolve via the Google Maven Central mirror.
gradle.beforeSettings {
  pluginManagement.repositories.maven {
    name = googleMavenCentralMirrorName
    url = uri(googleMavenCentralMirrorUrl)
  }
}

// Re-position the mirror cleanly after settings evaluation (covers root and included builds
// such as build-logic under RepositoriesMode.FAIL_ON_PROJECT_REPOS), keeping mavenCentral()
// intact immediately afterward as fallback for newly published unmirrored artifacts.
gradle.settingsEvaluated {
  pluginManagement.repositories.ensureGoogleMirrorBefore(
    // Place mirror before Gradle Plugin Portal as well because plugins.gradle.org/m2 issues
    // HTTP 303 redirects to repo.maven.apache.org for mirrored Maven Central artifacts.
    anchorUrls = mavenCentralUrls + gradlePluginPortalUrl,
    requireCentralRepo = true,
  )
  dependencyResolutionManagement.repositories.ensureGoogleMirrorBefore(
    anchorUrls = mavenCentralUrls,
    requireCentralRepo = true,
  )
}
