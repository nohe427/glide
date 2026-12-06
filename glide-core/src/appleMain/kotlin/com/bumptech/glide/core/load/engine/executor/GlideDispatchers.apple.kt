package com.bumptech.glide.core.load.engine.executor

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

internal actual fun defaultIoDispatcher(): CoroutineDispatcher = Dispatchers.IO
