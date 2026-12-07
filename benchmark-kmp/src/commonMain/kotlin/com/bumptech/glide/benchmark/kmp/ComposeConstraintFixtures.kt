package com.bumptech.glide.benchmark.kmp

import androidx.compose.ui.unit.Constraints

/**
 * Provides Compose [Constraints] test fixtures from `commonMain` so `jvmMain` benchmarks can
 * exercise `:glide-compose`'s `Constraints.inferredGlideSize()` without importing `androidx.*`
 * packages directly in `jvmMain`.
 */
internal object ComposeConstraintFixtures {
    fun bounded(maxWidth: Int, maxHeight: Int): Constraints =
        Constraints(maxWidth = maxWidth, maxHeight = maxHeight)

    fun unboundedWidth(maxHeight: Int): Constraints =
        Constraints(maxWidth = Constraints.Infinity, maxHeight = maxHeight)

    fun unboundedHeight(maxWidth: Int): Constraints =
        Constraints(maxWidth = maxWidth, maxHeight = Constraints.Infinity)

    fun unboundedBoth(): Constraints =
        Constraints(maxWidth = Constraints.Infinity, maxHeight = Constraints.Infinity)

    fun zeroWidth(maxHeight: Int): Constraints = Constraints(maxWidth = 0, maxHeight = maxHeight)

    fun zeroHeight(maxWidth: Int): Constraints = Constraints(maxWidth = maxWidth, maxHeight = 0)
}
