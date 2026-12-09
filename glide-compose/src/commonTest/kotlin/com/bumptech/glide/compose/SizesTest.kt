package com.bumptech.glide.compose

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest

class SizesTest {
    @Test
    fun isValidGlideDimension_acceptsPositiveAndSizeOriginal() {
        assertTrue(1.isValidGlideDimension())
        assertTrue(VALID_LARGE_DIMENSION.isValidGlideDimension())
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
    fun requestBuilderOverrideSize_onlyReturnsExplicitOverridesAndRejectsInvalidDimensions() {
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

            assertNull(defaultBuilder.override(0, 100).overrideSize())
            assertNull(defaultBuilder.override(-10, 100).overrideSize())
            assertNull(defaultBuilder.override(100, -1).overrideSize())
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun sizeObservingModifierElement_structuralEqualityAndHashCode() {
        val observerA = SizeObserver()
        val observerB = SizeObserver()

        val elementA1 = SizeObservingModifierElement(observerA)
        val elementA2 = SizeObservingModifierElement(observerA)
        val elementB = SizeObservingModifierElement(observerB)

        assertEquals(elementA1, elementA2)
        assertEquals(elementA1.hashCode(), elementA2.hashCode())
        assertNotEquals(elementA1, elementB)

        assertEquals(
            Modifier.sizeObservingModifier(observerA),
            Modifier.sizeObservingModifier(observerA),
        )
        assertNotEquals(
            Modifier.sizeObservingModifier(observerA),
            Modifier.sizeObservingModifier(observerB),
        )
    }

    @Test
    fun sizeObservingModifierNode_zeroInfinityAndLatchingTransitions() = runTest {
        val observer = SizeObserver()
        val deferred = async { observer.getSize() }
        val node = SizeObservingModifierElement(observer).create()
        val scope = FakeMeasureScope()

        val zeroWidthResult =
            with(node) {
                scope.measure(
                    FakeMeasurable(width = 0, height = 100),
                    Constraints(maxWidth = 0, maxHeight = 100),
                )
            }
        assertEquals(0, zeroWidthResult.width)
        assertEquals(100, zeroWidthResult.height)
        testScheduler.runCurrent()
        assertFalse(deferred.isCompleted)

        val zeroHeightResult =
            with(node) {
                scope.measure(
                    FakeMeasurable(width = 100, height = 0),
                    Constraints(maxWidth = 100, maxHeight = 0),
                )
            }
        assertEquals(100, zeroHeightResult.width)
        assertEquals(0, zeroHeightResult.height)
        testScheduler.runCurrent()
        assertFalse(deferred.isCompleted)

        val validResult =
            with(node) {
                scope.measure(
                    FakeMeasurable(width = 80, height = 60),
                    Constraints(maxWidth = 80, maxHeight = 60),
                )
            }
        assertEquals(80, validResult.width)
        assertEquals(60, validResult.height)
        assertEquals(GlideSize(80, 60), deferred.await())

        // Subsequent valid measurements do not overwrite the latched first valid size.
        with(node) {
            scope.measure(
                FakeMeasurable(width = 200, height = 150),
                Constraints(maxWidth = 200, maxHeight = 150),
            )
        }
        assertEquals(GlideSize(80, 60), observer.getSize())
    }

    @Test
    fun sizeObservingModifierNode_unboundedConstraintsMapToSizeOriginal() = runTest {
        val observer = SizeObserver()
        val node = SizeObservingModifierElement(observer).create()
        val scope = FakeMeasureScope()

        with(node) {
            scope.measure(
                FakeMeasurable(width = 50, height = 240),
                Constraints(maxWidth = Constraints.Infinity, maxHeight = 240),
            )
        }
        assertEquals(GlideSize(CoreTarget.SIZE_ORIGINAL, 240), observer.getSize())
    }

    @Test
    fun sizeObservingModifierElement_updateSwitchesObserver() = runTest {
        val firstObserver = SizeObserver()
        val secondObserver = SizeObserver()
        val firstDeferred = async { firstObserver.getSize() }
        val secondDeferred = async { secondObserver.getSize() }

        val node = SizeObservingModifierElement(firstObserver).create()
        val scope = FakeMeasureScope()

        // Measure zero-width first so firstObserver remains unresolved.
        with(node) {
            scope.measure(
                FakeMeasurable(width = 0, height = 50),
                Constraints(maxWidth = 0, maxHeight = 50),
            )
        }
        testScheduler.runCurrent()
        assertFalse(firstDeferred.isCompleted)

        SizeObservingModifierElement(secondObserver).update(node)

        with(node) {
            scope.measure(
                FakeMeasurable(width = 160, height = 90),
                Constraints(maxWidth = 160, maxHeight = 90),
            )
        }
        assertEquals(GlideSize(160, 90), secondDeferred.await())
        testScheduler.runCurrent()
        assertFalse(firstDeferred.isCompleted)
        firstDeferred.cancel()
    }

    @Test
    fun sizeObservingModifierElement_updateWithSameObserverPreservesLatchedSize() = runTest {
        val observer = SizeObserver()
        val node = SizeObservingModifierElement(observer).create()
        val scope = FakeMeasureScope()

        with(node) {
            scope.measure(
                FakeMeasurable(width = INITIAL_WIDTH, height = INITIAL_HEIGHT),
                Constraints(maxWidth = INITIAL_WIDTH, maxHeight = INITIAL_HEIGHT),
            )
        }
        assertEquals(GlideSize(INITIAL_WIDTH, INITIAL_HEIGHT), observer.getSize())

        SizeObservingModifierElement(observer).update(node)

        with(node) {
            scope.measure(
                FakeMeasurable(width = UPDATED_WIDTH, height = UPDATED_HEIGHT),
                Constraints(maxWidth = UPDATED_WIDTH, maxHeight = UPDATED_HEIGHT),
            )
        }
        assertEquals(observer, node.sizeObserver)
        assertEquals(GlideSize(INITIAL_WIDTH, INITIAL_HEIGHT), observer.getSize())
    }

    @Test
    fun sizeObservingModifierNode_intrinsicPassesDelegateWithoutLatchingSizeOriginal() = runTest {
        val observer = SizeObserver()
        val deferred = async { observer.getSize() }
        val node = SizeObservingModifierElement(observer).create()
        val scope = FakeMeasureScope()
        val measurable =
            FakeMeasurable(
                width = INITIAL_WIDTH,
                height = INITIAL_HEIGHT,
                minIntrinsicW = INTRINSIC_MIN_W,
                maxIntrinsicW = INTRINSIC_MAX_W,
                minIntrinsicH = INTRINSIC_MIN_H,
                maxIntrinsicH = INTRINSIC_MAX_H,
            )

        with(node) {
            assertEquals(INTRINSIC_MIN_W, scope.minIntrinsicWidth(measurable, INTRINSIC_QUERY_DIM))
            assertEquals(INTRINSIC_MAX_W, scope.maxIntrinsicWidth(measurable, INTRINSIC_QUERY_DIM))
            assertEquals(INTRINSIC_MIN_H, scope.minIntrinsicHeight(measurable, INTRINSIC_QUERY_DIM))
            assertEquals(INTRINSIC_MAX_H, scope.maxIntrinsicHeight(measurable, INTRINSIC_QUERY_DIM))
        }
        testScheduler.runCurrent()
        assertEquals(0, measurable.measureCalls)
        assertFalse(observer.isResolved)
        assertFalse(deferred.isCompleted)

        with(node) {
            scope.measure(measurable, Constraints(maxWidth = BOUNDED_W, maxHeight = BOUNDED_H))
        }
        assertEquals(1, measurable.measureCalls)
        assertTrue(observer.isResolved)
        assertEquals(GlideSize(BOUNDED_W, BOUNDED_H), deferred.await())
    }

    @Test
    fun sizeObservingModifierNode_observeConstraintsSkipsAlreadyResolvedObserver() = runTest {
        val observer = SizeObserver()
        val node = SizeObservingModifierElement(observer).create()
        observer.setSize(GlideSize(INITIAL_WIDTH, INITIAL_HEIGHT))
        assertTrue(observer.isResolved)

        node.observeConstraints(Constraints(maxWidth = UPDATED_WIDTH, maxHeight = UPDATED_HEIGHT))

        assertEquals(GlideSize(INITIAL_WIDTH, INITIAL_HEIGHT), observer.getSize())
    }

    private class FakeMeasureScope(
        override val density: Float = 1f,
        override val fontScale: Float = 1f,
        override val layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) : MeasureScope

    private class FakeMeasurable(
        private val width: Int,
        private val height: Int,
        private val minIntrinsicW: Int = width,
        private val maxIntrinsicW: Int = width,
        private val minIntrinsicH: Int = height,
        private val maxIntrinsicH: Int = height,
    ) : Measurable {
        override val parentData: Any? = null
        var measureCalls: Int = 0
            private set

        override fun minIntrinsicWidth(height: Int): Int = minIntrinsicW

        override fun maxIntrinsicWidth(height: Int): Int = maxIntrinsicW

        override fun minIntrinsicHeight(width: Int): Int = minIntrinsicH

        override fun maxIntrinsicHeight(width: Int): Int = maxIntrinsicH

        override fun measure(constraints: Constraints): Placeable {
            measureCalls++
            return FakePlaceable(
                width.coerceIn(constraints.minWidth, constraints.maxWidth),
                height.coerceIn(constraints.minHeight, constraints.maxHeight),
            )
        }
    }

    private class FakePlaceable(width: Int, height: Int) : Placeable() {
        init {
            measuredSize = IntSize(width, height)
        }

        override fun get(alignmentLine: AlignmentLine): Int = AlignmentLine.Unspecified

        override fun placeAt(
            position: IntOffset,
            zIndex: Float,
            layerBlock: (GraphicsLayerScope.() -> Unit)?,
        ) = Unit
    }

    private companion object {
        private const val VALID_LARGE_DIMENSION = 512
        private const val INITIAL_WIDTH = 80
        private const val INITIAL_HEIGHT = 60
        private const val UPDATED_WIDTH = 200
        private const val UPDATED_HEIGHT = 150
        private const val INTRINSIC_MIN_W = 41
        private const val INTRINSIC_MAX_W = 82
        private const val INTRINSIC_MIN_H = 23
        private const val INTRINSIC_MAX_H = 64
        private const val INTRINSIC_QUERY_DIM = 100
        private const val BOUNDED_W = 120
        private const val BOUNDED_H = 90
    }
}
