package com.bumptech.glide.samples.kmpgiphy.ui

import androidx.compose.ui.Modifier

/**
 * Applies platform-specific root semantics so Compose `testTag` values are exposed to platform UI
 * automation frameworks where supported (for example, `testTagsAsResourceId = true` on Android).
 */
internal expect fun Modifier.applyRootTestTagSemantics(): Modifier
