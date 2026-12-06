package com.bumptech.glide.core

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js

@OptIn(ExperimentalWasmJsInterop::class)
private fun readRepoFixtureBufferJs(relativePath: String): JsAny =
    js(
        """{
            const fs = process.getBuiltinModule('node:fs');
            const path = process.getBuiltinModule('node:path');
            let dir = process.cwd();
            while (true) {
                const candidate = path.join(dir, relativePath);
                if (fs.existsSync(candidate)) {
                    return fs.readFileSync(candidate);
                }
                const parent = path.dirname(dir);
                if (parent === dir) {
                    throw new Error(
                        'Test fixture not found: ' + relativePath + ' (cwd=' + process.cwd() + ')'
                    );
                }
                dir = parent;
            }
        }"""
    )

@OptIn(ExperimentalWasmJsInterop::class)
private fun jsBufferLength(buf: JsAny): Int = js("buf.length")

@OptIn(ExperimentalWasmJsInterop::class)
private fun jsBufferGet(buf: JsAny, index: Int): Int = js("buf[index]")

@OptIn(ExperimentalWasmJsInterop::class)
internal actual fun loadRepoFixture(relativePath: String): ByteArray {
    val buffer = readRepoFixtureBufferJs(relativePath)
    val size = jsBufferLength(buffer)
    return ByteArray(size) { index -> jsBufferGet(buffer, index).toByte() }
}
