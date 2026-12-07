package com.bumptech.glide.compose.test

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidGlideComposeTestHarnessSelfTest : GlideComposeTestHarnessSelfTest()

private const val ANDROID_ROBOLECTRIC_SDK = 34
