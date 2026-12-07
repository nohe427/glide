@file:OptIn(ExperimentalCoroutinesApi::class)

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withWasmDefaults
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest

class WasmPrependBucketBitmapBufferRegressionTest {
    @Test
    fun withWasmDefaultsPreservesUnrewoundBufferForPrependedDecoders() = runTest {
        assertPrependedBucketBitmapDecodersPreserveBuffer(GlideCore.Builder().withWasmDefaults())
    }
}
