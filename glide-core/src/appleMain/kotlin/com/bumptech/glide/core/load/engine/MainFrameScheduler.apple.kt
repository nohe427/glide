package com.bumptech.glide.core.load.engine

import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

private object AppleMainFrameScheduler : MainFrameScheduler {
    override fun scheduleNextFrame(action: () -> Unit) {
        dispatch_async(dispatch_get_main_queue()) { action() }
    }
}

public actual fun createDefaultMainFrameScheduler(): MainFrameScheduler = AppleMainFrameScheduler
