package com.bumptech.glide.core

import kotlin.test.Test
import kotlin.test.assertTrue

public class JvmCommonSmokeTest {
    @Test
    public fun jvmCommonHelperIsSharedAcrossAndroidAndJvm() {
        assertTrue(GlideCoreMarker.platformName().startsWith("jvmCommon:"))
    }
}
