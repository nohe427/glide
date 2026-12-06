package com.bumptech.glide.core.load.engine

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js

@OptIn(ExperimentalWasmJsInterop::class)
private fun jsSetTimeout(action: () -> Unit): Unit = js("setTimeout(action, 0)")

private object WasmJsMainFrameScheduler : MainFrameScheduler {
    override fun scheduleNextFrame(action: () -> Unit) {
        jsSetTimeout(action)
    }
}

public actual fun createDefaultMainFrameScheduler(): MainFrameScheduler = WasmJsMainFrameScheduler
