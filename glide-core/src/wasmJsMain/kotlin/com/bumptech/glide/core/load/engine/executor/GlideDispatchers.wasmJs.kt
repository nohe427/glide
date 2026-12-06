package com.bumptech.glide.core.load.engine.executor

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal actual fun defaultIoDispatcher(): CoroutineDispatcher = Dispatchers.Default
