package com.bumptech.glide.compose.resources

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidDrawableResourceKeyAndFormatTest : DrawableResourceKeyAndFormatTest()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidDrawableResourceIntegrationTest : DrawableResourceIntegrationTest()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidDrawableResourceUiTest : BaseDrawableResourceUiIntegrationTest()

private const val ANDROID_ROBOLECTRIC_SDK = 35
