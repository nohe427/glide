package com.bumptech.glide.buildlogic.convention

import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.process.CommandLineArgumentProvider

abstract class GlideBaseExtension {
  abstract val warningsAsErrors: Property<Boolean>
  abstract val enableKtfmt: Property<Boolean>
}

class GlideJavacWarningArgsProvider(
  @get:Input val warningsAsErrors: Property<Boolean>,
  @get:Input val disableErrorProne: Provider<Boolean>,
) : CommandLineArgumentProvider {
  override fun asArguments(): Iterable<String> {
    if (!warningsAsErrors.get()) {
      return emptyList()
    }
    val warnFlag = if (disableErrorProne.get()) "-nowarn" else "-Werror"
    return listOf(
      warnFlag,
      "-Xlint:all",
      "-Xlint:-options",
      "-Xlint:-processing",
      "-Xlint:-classfile",
      "-Xlint:-deprecation",
    )
  }
}

fun Project.glideTestJvmMemorySize(): Provider<String> =
  providers
    .environmentVariable("GITHUB_ACTIONS")
    .map { if (it == "true") "2048M" else "4096M" }
    .orElse("4096M")

/**
 * Resolves `-PDISABLE_ERROR_PRONE` consistently across Java compilation and ErrorProne wiring.
 *
 * Bare `-PDISABLE_ERROR_PRONE` evaluates to an empty string in Gradle, so blank values count as
 * enabled (`true`), while explicit `false`/`FALSE` keeps ErrorProne and `-Werror` active.
 */
internal fun Project.glideDisableErrorProne(): Provider<Boolean> =
  providers
    .gradleProperty("DISABLE_ERROR_PRONE")
    .map { it.isBlank() || it.trim().equals("true", ignoreCase = true) }
    .orElse(false)

internal fun Project.glideCatalogVersion(name: String, fallback: String): String {
  val catalog =
    extensions.findByType(VersionCatalogsExtension::class.java)?.find("libs")?.orElse(null)
  return catalog?.findVersion(name)?.orElse(null)?.requiredVersion ?: fallback
}

internal fun Project.glideCatalogVersionInt(name: String, fallback: Int): Int {
  val catalog =
    extensions.findByType(VersionCatalogsExtension::class.java)?.find("libs")?.orElse(null)
  return catalog?.findVersion(name)?.orElse(null)?.requiredVersion?.toIntOrNull() ?: fallback
}

internal fun Project.glideCatalogLibrary(name: String): Provider<MinimalExternalModuleDependency>? {
  val catalog =
    extensions.findByType(VersionCatalogsExtension::class.java)?.find("libs")?.orElse(null)
  return catalog?.findLibrary(name)?.orElse(null)
}
