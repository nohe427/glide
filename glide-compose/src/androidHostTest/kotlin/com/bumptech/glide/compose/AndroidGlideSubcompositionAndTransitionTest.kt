package com.bumptech.glide.compose

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidGlideSubcompositionAndTransitionTest : GlideSubcompositionAndTransitionTest()

private const val ANDROID_ROBOLECTRIC_SDK = 34
