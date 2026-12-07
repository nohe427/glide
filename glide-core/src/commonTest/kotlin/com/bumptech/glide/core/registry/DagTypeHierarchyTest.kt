package com.bumptech.glide.core.registry

import com.bumptech.glide.core.gifdecoder.CoreGifHeader
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreSuspendResourceDecoder
import com.bumptech.glide.core.load.engine.CoreDataCacheKey
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.OkioDiskLruCache
import com.bumptech.glide.core.load.model.CoreGlideUrl
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.Sink
import okio.Source
import okio.buffer

public class DagTypeHierarchyTest {
    private interface Top

    private interface Left : Top

    private interface Right : Top

    private class Bottom : Left, Right

    private open class Level0

    private open class Level1 : Level0()

    private open class Level2 : Level1()

    private class Level3 : Level2()

    private class Unrelated

    @Test
    public fun reflexiveAndAnyUniversalSupertype() {
        val hierarchy = DagTypeHierarchy(seedBuiltins = false)

        assertTrue(hierarchy.isAssignableFrom(Level0::class, Level0::class))
        assertTrue(hierarchy.isAssignableFrom(Any::class, Level0::class))
        assertTrue(hierarchy.isAssignableFrom(Any::class, Unrelated::class))
        assertTrue(hierarchy.isAssignableFrom(Any::class, Any::class))
        assertFalse(hierarchy.isAssignableFrom(Level0::class, Any::class))
        assertFalse(hierarchy.isAssignableFrom(Level0::class, Unrelated::class))
    }

    @Test
    public fun directAndMultiHopTransitiveInheritance() {
        val hierarchy = DagTypeHierarchy(seedBuiltins = false)
        hierarchy.registerSubtype(Level1::class, Level0::class)
        hierarchy.registerSubtype(Level2::class, Level1::class)
        hierarchy.registerSubtype(Level3::class, Level2::class)

        assertTrue(hierarchy.isAssignableFrom(Level0::class, Level1::class))
        assertTrue(hierarchy.isAssignableFrom(Level0::class, Level2::class))
        assertTrue(hierarchy.isAssignableFrom(Level0::class, Level3::class))
        assertTrue(hierarchy.isAssignableFrom(Level1::class, Level3::class))
        assertTrue(hierarchy.isAssignableFrom(Level2::class, Level3::class))

        assertFalse(hierarchy.isAssignableFrom(Level3::class, Level0::class))
        assertFalse(hierarchy.isAssignableFrom(Level2::class, Level1::class))
        assertFalse(hierarchy.isAssignableFrom(Unrelated::class, Level3::class))
    }

    @Test
    public fun diamondInheritanceSupportedWithoutInfiniteLoop() {
        val hierarchy = DagTypeHierarchy(seedBuiltins = false)
        hierarchy.registerSubtype(Left::class, Top::class)
        hierarchy.registerSubtype(Right::class, Top::class)
        hierarchy.registerSubtype(Bottom::class, Left::class)
        hierarchy.registerSubtype(Bottom::class, Right::class)

        assertTrue(hierarchy.isAssignableFrom(Top::class, Bottom::class))
        assertTrue(hierarchy.isAssignableFrom(Left::class, Bottom::class))
        assertTrue(hierarchy.isAssignableFrom(Right::class, Bottom::class))
        assertFalse(hierarchy.isAssignableFrom(Left::class, Right::class))
        assertFalse(hierarchy.isAssignableFrom(Bottom::class, Top::class))
    }

    @Test
    public fun rejectsCyclesAtAllLengthsAndAnyAsSubtype() {
        val hierarchy = DagTypeHierarchy(seedBuiltins = false)
        hierarchy.registerSubtype(Level1::class, Level0::class)
        hierarchy.registerSubtype(Level2::class, Level1::class)

        // Self-cycle
        assertFailsWith<IllegalArgumentException> {
            hierarchy.registerSubtype(Level0::class, Level0::class)
        }
        // Any cannot be a subtype of another type
        assertFailsWith<IllegalArgumentException> {
            hierarchy.registerSubtype(Any::class, Level0::class)
        }
        // Direct 2-cycle
        assertFailsWith<IllegalArgumentException> {
            hierarchy.registerSubtype(Level0::class, Level1::class)
        }
        // Transitive 3-cycle
        assertFailsWith<IllegalArgumentException> {
            hierarchy.registerSubtype(Level0::class, Level2::class)
        }
        // Duplicate idempotent registration is permitted
        hierarchy.registerSubtype(Level1::class, Level0::class)
        hierarchy.registerSubtype(Level0::class, Any::class)
        assertTrue(hierarchy.isAssignableFrom(Level0::class, Level2::class))
    }

    @Test
    public fun memoizationCacheInvalidatesWhenNewEdgeIsRegistered() {
        val hierarchy = DagTypeHierarchy(seedBuiltins = false)
        hierarchy.registerSubtype(Level2::class, Level1::class)

        // Populates memoized reachability cache for Level2 -> {Level1}
        assertTrue(hierarchy.isAssignableFrom(Level1::class, Level2::class))
        assertFalse(hierarchy.isAssignableFrom(Level0::class, Level2::class))

        // Register intermediate edge and confirm memoized cache is invalidated
        hierarchy.registerSubtype(Level1::class, Level0::class)
        assertTrue(hierarchy.isAssignableFrom(Level0::class, Level2::class))
    }

    @Test
    public fun builtInHierarchyIncludesStdlibOkioAndGlideTypes() {
        val hierarchy = DagTypeHierarchy(seedBuiltins = true)

        assertTrue(hierarchy.isAssignableFrom(CharSequence::class, String::class))
        assertTrue(hierarchy.isAssignableFrom(Number::class, Int::class))
        assertTrue(hierarchy.isAssignableFrom(Iterable::class, MutableList::class))
        assertTrue(hierarchy.isAssignableFrom(Source::class, BufferedSource::class))
        assertTrue(hierarchy.isAssignableFrom(Source::class, Buffer::class))
        assertTrue(hierarchy.isAssignableFrom(Sink::class, Buffer::class))
        assertTrue(hierarchy.isAssignableFrom(BufferedSink::class, Buffer::class))
        assertTrue(hierarchy.isAssignableFrom(CoreKey::class, CoreGlideUrl::class))
        assertTrue(hierarchy.isAssignableFrom(CoreKey::class, CoreOptions::class))
        assertTrue(hierarchy.isAssignableFrom(Any::class, CoreGifHeader::class))
        assertTrue(hierarchy.isAssignableFrom(Any::class, GifFrameBuffer::class))
        assertTrue(hierarchy.isAssignableFrom(Any::class, ByteArray::class))
        assertTrue(hierarchy.isAssignableFrom(CoreKey::class, CoreDataCacheKey::class))
        assertTrue(hierarchy.isAssignableFrom(CoreKey::class, CoreEngineKey::class))
        assertTrue(
            hierarchy.isAssignableFrom(
                CoreResourceDecoder::class,
                CoreSuspendResourceDecoder::class,
            )
        )
        assertTrue(
            hierarchy.isAssignableFrom(
                CoreDiskCache.Snapshot::class,
                OkioDiskLruCache.Snapshot::class,
            )
        )
    }

    @Test
    public fun builtInHierarchyIncludesOkioRealBufferedSourceAndSinkRuntimeClasses() {
        val hierarchy = DagTypeHierarchy(seedBuiltins = true)
        val realBufferedSource = (Buffer() as Source).buffer()
        val peekBufferedSource = (Buffer() as BufferedSource).peek()
        val realBufferedSink = (Buffer() as Sink).buffer()

        assertTrue(hierarchy.isAssignableFrom(BufferedSource::class, realBufferedSource::class))
        assertTrue(hierarchy.isAssignableFrom(Source::class, realBufferedSource::class))
        assertTrue(hierarchy.isAssignableFrom(BufferedSource::class, peekBufferedSource::class))
        assertTrue(hierarchy.isAssignableFrom(Source::class, peekBufferedSource::class))
        assertTrue(hierarchy.isAssignableFrom(BufferedSink::class, realBufferedSink::class))
        assertTrue(hierarchy.isAssignableFrom(Sink::class, realBufferedSink::class))

        assertFalse(hierarchy.isAssignableFrom(realBufferedSource::class, BufferedSource::class))
        assertFalse(hierarchy.isAssignableFrom(realBufferedSource::class, Buffer::class))
        assertFalse(hierarchy.isAssignableFrom(BufferedSink::class, realBufferedSource::class))
        assertFalse(hierarchy.isAssignableFrom(realBufferedSink::class, BufferedSink::class))
        assertFalse(hierarchy.isAssignableFrom(realBufferedSink::class, Buffer::class))
        assertFalse(hierarchy.isAssignableFrom(BufferedSource::class, realBufferedSink::class))
    }
}
