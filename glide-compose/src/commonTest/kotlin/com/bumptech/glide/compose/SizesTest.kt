package com.bumptech.glide.compose

import androidx.compose.ui.unit.Constraints
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest

class SizesTest {
    @Test
    fun isValidGlideDimension_acceptsPositiveAndSizeOriginal() {
        assertTrue(1.isValidGlideDimension())
        assertTrue(512.isValidGlideDimension())
        assertTrue(CoreTarget.SIZE_ORIGINAL.isValidGlideDimension())
    }

    @Test
    fun isValidGlideDimension_rejectsZeroAndInvalidNegative() {
        assertFalse(0.isValidGlideDimension())
        assertFalse((-1).isValidGlideDimension())
        assertFalse((-100).isValidGlideDimension())
    }

    @Test
    fun glideSize_validatesDimensions() {
        val valid = GlideSize(120, 240)
        assertEquals(120, valid.width)
        assertEquals(240, valid.height)

        val original = GlideSize(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)
        assertEquals(CoreTarget.SIZE_ORIGINAL, original.width)
        assertEquals(CoreTarget.SIZE_ORIGINAL, original.height)

        assertFailsWith<IllegalArgumentException> { GlideSize(0, 100) }
        assertFailsWith<IllegalArgumentException> { GlideSize(100, 0) }
        assertFailsWith<IllegalArgumentException> { GlideSize(-1, 100) }
        assertFailsWith<IllegalArgumentException> { GlideSize(100, -1) }
    }

    @Test
    fun inferredGlideSize_boundedAndUnboundedConstraints() {
        assertEquals(
            GlideSize(320, 200),
            Constraints(maxWidth = 320, maxHeight = 200).inferredGlideSize(),
        )
        assertEquals(
            GlideSize(CoreTarget.SIZE_ORIGINAL, 200),
            Constraints(maxWidth = Constraints.Infinity, maxHeight = 200).inferredGlideSize(),
        )
        assertEquals(
            GlideSize(320, CoreTarget.SIZE_ORIGINAL),
            Constraints(maxWidth = 320, maxHeight = Constraints.Infinity).inferredGlideSize(),
        )
        assertEquals(
            GlideSize(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL),
            Constraints(maxWidth = Constraints.Infinity, maxHeight = Constraints.Infinity)
                .inferredGlideSize(),
        )
    }

    @Test
    fun inferredGlideSize_rejectsZeroWidthAndZeroHeightConstraintsWithoutCrashing() {
        assertNull(Constraints(maxWidth = 0, maxHeight = 100).inferredGlideSize())
        assertNull(Constraints(maxWidth = 100, maxHeight = 0).inferredGlideSize())
        assertNull(Constraints(maxWidth = 0, maxHeight = 0).inferredGlideSize())
        assertNull(Constraints(maxWidth = 0, maxHeight = Constraints.Infinity).inferredGlideSize())
        assertNull(Constraints(maxWidth = Constraints.Infinity, maxHeight = 0).inferredGlideSize())
    }

    @Test
    fun sizeObserver_suspendsUntilFirstSizeAndIgnoresSubsequentSizes() = runTest {
        val observer = SizeObserver()
        val deferred = async { observer.getSize() }
        assertFalse(deferred.isCompleted)

        observer.setSize(GlideSize(64, 96))
        observer.setSize(GlideSize(128, 192))

        assertEquals(GlideSize(64, 96), deferred.await())
    }

    @Test
    fun resolvableGlideSize_immediateAndAsync() = runTest {
        val immediate = ImmediateGlideSize(GlideSize(48, 48))
        assertEquals(GlideSize(48, 48), immediate.size)

        val asyncSize = AsyncGlideSize { GlideSize(72, 90) }
        assertEquals(GlideSize(72, 90), asyncSize.getSize())
    }

    @Test
    fun requestBuilderOverrideSize_onlyReturnsExplicitOverrides() {
        val core = GlideCore.builder().build()
        try {
            val manager = GlideRequestManager(core)
            val defaultBuilder = manager.load("model")
            assertNull(defaultBuilder.overrideSize())

            val squareOverride = defaultBuilder.override(128)
            assertEquals(GlideSize(128, 128), squareOverride.overrideSize())

            val rectOverride = defaultBuilder.override(200, 100)
            assertEquals(GlideSize(200, 100), rectOverride.overrideSize())

            val originalOverride =
                defaultBuilder.override(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)
            assertEquals(
                GlideSize(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL),
                originalOverride.overrideSize(),
            )

            val configOverride = defaultBuilder.requestConfig { override(300, 150) }
            assertEquals(GlideSize(300, 150), configOverride.overrideSize())
        } finally {
            core.shutdown()
        }
    }
}
