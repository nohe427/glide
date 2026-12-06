package com.bumptech.glide.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

public class GlideCoreSmokeTest {
    @Test
    public fun markerReportsNonBlankPlatformName() {
        assertTrue(GlideCoreMarker.platformName().isNotBlank())
    }

    @Test
    public fun okioBufferAndFakeFileSystemRoundTrip() = runTest {
        val fileSystem = FakeFileSystem()
        val path = "/glide-core-smoke.txt".toPath()
        val payload = Buffer().writeUtf8("glide-core:${GlideCoreMarker.platformName()}")

        fileSystem.write(path) { writeAll(payload) }
        val readBack = fileSystem.read(path) { readUtf8() }

        assertEquals("glide-core:${GlideCoreMarker.platformName()}", readBack)
        fileSystem.checkNoOpenFiles()
    }
}
